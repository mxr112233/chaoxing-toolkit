package com.superstar.api.account;

/**
 * 一份可用的凭证（账号 + 密码）。**密码就是库里存的那份明文**（D35）。
 *
 * 既然库里已经是明文，为什么还留这个类型？
 * 因为"谁能拿到密码"这件事应该在类型上看得见：想拿密码就得显式要 AccountCredentials，
 * 而 Account / AccountView 都不利于随手传阅。目前唯一的调用方是写 job-spec.json 的那一步。
 *
 * 仍然不要把它打印出来，也不要塞进任何返回给浏览器的结构里。
 */
public record AccountCredentials(String username, String password) {

    /** 给日志用的安全字符串：账号打码，密码永远不出现。 */
    public String masked() {
        if (username == null || username.length() < 7) {
            return "**";
        }
        return username.substring(0, 3) + "****" + username.substring(username.length() - 4);
    }
}
