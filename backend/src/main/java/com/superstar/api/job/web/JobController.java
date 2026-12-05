package com.superstar.api.job.web;

import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.List;
import com.superstar.api.common.ApiException;
import com.superstar.api.job.JobStatus;
import com.superstar.api.job.dto.CreateJobRequest;
import com.superstar.api.job.dto.JobView;
import com.superstar.api.job.mapper.JobMapper;
import com.superstar.api.job.service.JobService;
import com.superstar.api.sse.JobEventHub;

/**
 * 任务相关接口，含实时事件流。
 *
 * 事件流这块有一处刻意的顺序：**先订阅、再回放**。
 * 反过来做的话，回放和订阅之间产生的事件会凭空消失；先订阅最坏只是收到一条重复的，
 * 前端按 seq 去一下重就行。
 */
@RestController
@RequestMapping("/api/jobs")
public class JobController {

    private static final Logger log = LoggerFactory.getLogger(JobController.class);

    /** 单个任务的历史事件最多回放这么多条。再多就该去翻文件了，浏览器也顶不住。 */
    private static final int REPLAY_LIMIT = 500;

    // 建任务、查任务、取消——业务规则都在它那儿。
    private final JobService jobs;
    // 这里只用它两件事：订阅事件前确认任务存在、把历史事件回放给新连上的页面。
    private final JobMapper jobMapper;
    // 事件中转站。把 worker 读出来的事件推给所有在看这个任务的页面。
    private final JobEventHub hub;

    public JobController(JobService jobs, JobMapper jobMapper, JobEventHub hub) {
        this.jobs = jobs;
        this.jobMapper = jobMapper;
        this.hub = hub;
    }

    /** 建任务。一个账号一条，返回新建的这批。 */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public List<JobView> create(@Valid @RequestBody CreateJobRequest request) {
        return jobs.create(request);
    }

    /** 任务列表，可按状态过滤。 */
    @GetMapping
    public List<JobView> list(@RequestParam(required = false) String status,
                              @RequestParam(defaultValue = "0") int limit) {
        return jobs.list(parseStatus(status), limit);
    }

    @GetMapping("/{id}")
    public JobView get(@PathVariable String id) {
        return jobs.get(id);
    }

    /** 取消：正在跑的杀进程，排队的直接划掉。 */
    @PostMapping("/{id}/cancel")
    public JobView cancel(@PathVariable String id) {
        return jobs.cancel(id);
    }

    /**
     * 实时事件流（SSE）。数据体是 text/plain 的一行 JSON，内容就是 worker 写的原文，
     * 前端拿到后自己 JSON.parse——后端不做二次加工，避免"日志被改写"这类扯不清的问题。
     *
     * 先回放历史再转实时：用户刷新页面时不该看到一个空白的日志框。
     */
    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable String id) {
        if (jobMapper.findById(id).isEmpty()) {
            throw ApiException.notFound("JOB_NOT_FOUND", "找不到任务 " + id);
        }
        SseEmitter emitter = hub.subscribe(id);

        // 先发一帧注释把响应头冲出去。不给这一步的话，一个刚建好、还没产生事件的任务
        // 会让浏览器卡在"连接中"——因为服务端一个字节都没写过，HTTP 响应头还没发出去。
        try {
            emitter.send(SseEmitter.event().comment("connected"));
        } catch (Exception e) {
            log.debug("发首帧注释失败（连接已断）：{}", e.getMessage());
            return emitter;
        }

        List<String> history = jobMapper.findEventRaw(id, REPLAY_LIMIT);
        for (String raw : history) {
            try {
                emitter.send(SseEmitter.event().data(raw));
            } catch (Exception e) {
                log.debug("回放历史事件时连接断了（正常）：{}", e.getMessage());
                return emitter;
            }
        }
        return emitter;
    }

    /** 状态参数允许小写，前端写 'running' 比 'RUNNING' 顺手。非法值当成"不过滤"。 */
    private JobStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return JobStatus.valueOf(status.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("INVALID_STATUS", "不认识的任务状态：" + status);
        }
    }
}
