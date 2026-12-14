package com.superstar.api.setting.web;

import com.superstar.api.setting.service.SettingsService;
import com.superstar.api.job.JobQueue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 设置页的读写。值统一是字符串，需要结构的（题库、通知）存一段 JSON 文本：
 * 后端不需要理解题组长什么样，只要原样交给 worker 写进 ini 就行。
 *
 * dataDir 只读：它由启动参数决定，改它必须重启进程，放在这里只能看。
 */
@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    // 设置的读写与逐项校验都在它那儿。
    private final SettingsService settings;
    private final JobQueue queue;

    public SettingsController(SettingsService settings, JobQueue queue) {
        this.settings = settings;
        this.queue = queue;
    }

    @GetMapping
    public Map<String, Object> get() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("values", settings.all());
        body.put("dataDir", settings.dataDir());
        // 生效时机写在返回里，前端直接展示，省得用户在"改了怎么没反应"上浪费时间
        body.put("notes", Map.of(
                "concurrency", "全局并发保存后立即生效，缩容不影响已运行任务",
                "logRetentionDays", "日志保留天数在下次启动时生效"));
        return body;
    }

    /** 一次可改多项。全部校验通过才落库，不会出现"改了一半"。 */
    @PutMapping
    public Map<String, Object> update(@RequestBody Map<String, String> values) {
        settings.update(values);
        queue.setGlobalConcurrency(settings.number("globalConcurrency", 4));
        return get();
    }
}
