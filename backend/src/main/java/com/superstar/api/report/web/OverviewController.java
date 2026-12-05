package com.superstar.api.report.web;

import com.superstar.api.report.service.OverviewService;
import com.superstar.api.report.dto.OverviewView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 总览页一个接口拿全部数据。前端从四次请求拼一份统计，既有竞态问题也多三次往返。
 */
@RestController
@RequestMapping("/api/overview")
public class OverviewController {

    // 总览页的汇总逻辑（跨任务表和账号表）都在它那儿。
    private final OverviewService overview;

    public OverviewController(OverviewService overview) {
        this.overview = overview;
    }

    @GetMapping
    public OverviewView get() {
        return overview.snapshot();
    }
}
