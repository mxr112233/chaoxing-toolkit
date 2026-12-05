package com.superstar.api.system.dto;

/**
 * 系统目录选择框的结果（`POST /api/system/pick-directory`）。
 * 浏览器拿不到本地绝对路径（D20），所以这个选择框必须由**后端**弹出来，结果从这里回传。
 */
public record DirectoryPick(
        // 用户选中的绝对路径；点了取消或还没选时是 null。
        String path,
        // 用户点了取消。**不是错误**，前端不该弹红色提示。
        boolean cancelled,
        // 给用户看的一句话（"没有选择目录" / "系统选择框选择完成"）。
        String message
) {
}
