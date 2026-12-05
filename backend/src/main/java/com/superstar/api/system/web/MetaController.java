package com.superstar.api.system.web;

import com.superstar.api.config.AppProperties;
import com.superstar.api.system.dto.Meta;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 前端启动时先问一句"你是谁、要不要口令、数据放哪"。
 *
 * authRequired 现在恒为 false：PC 端本机自用不做鉴权（D18）。
 * 留着这个字段是为了 M3.5 手机走局域网时前端不用改判断逻辑（D17）。
 */
@RestController
@RequestMapping("/api/meta")
public class MetaController {

    // 启动配置。数据目录要在 /api/meta 里告诉前端。
    private final AppProperties properties;

    public MetaController(AppProperties properties) {
        this.properties = properties;
    }

    @GetMapping
    public Meta get() {
        return new Meta("超星小工具", "0.2.0-m2", properties.dataDirPath().toString(), false);
    }
}
