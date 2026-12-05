package com.superstar.api.system.dto;

/**
 * 前端启动时问"你是谁、要不要口令、数据放哪"的返回体（`GET /api/meta`）。
 * 原来它是 MetaController 的嵌套 record，现在单独放——所有出入参都在各自功能包的 dto 下。
 */
public record Meta(
        // 产品名，给界面标题用。
        String name,
        // 版本号，形如 0.2.0-m2。前端底部显示，排查时也好对版本。
        String version,
        // 数据目录绝对路径（账号库、任务目录、密钥都在它下面）。只读。
        String dataDir,
        // 要不要口令。**现在恒为 false**（PC 端本机自用不做鉴权，D18）；
        // 留着这个字段是为了 M3.5 手机走局域网时前端不用改判断逻辑（D17）。
        boolean authRequired
) {
}
