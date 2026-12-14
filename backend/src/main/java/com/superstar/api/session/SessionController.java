package com.superstar.api.session;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 页面的开/心跳/后台/关。
 *
 * 前端每 10 秒 ping 一次，visibilitychange 时发 hide/open，关闭时用 sendBeacon 发 close。
 * 后台标签页的定时器会被浏览器节流甚至冻结，所以隐藏状态必须单独上报：
 * 后端据此把隐藏会话从短超时里豁免出去，否则后台挂一会儿后端就把自己关了。
 *
 * 没有登录鉴权，也不打算有：这个服务只监听 127.0.0.1（见 README 的启动说明）。
 */
@RestController
@RequestMapping("/api/session")
public class SessionController {

    /** 一次请求只带一个页面 id；hidden 缺省表示旧客户端没带，由 SessionRegistry 沿用上次状态。 */
    public record SessionRequest(String sessionId, Boolean hidden) {
    }

    private final SessionRegistry sessions;

    public SessionController(SessionRegistry sessions) {
        this.sessions = sessions;
    }

    /** 页面打开或切回前台。 */
    @PostMapping("/open")
    public Map<String, Object> open(@RequestBody SessionRequest request) {
        String id = idOf(request);
        if (id != null) {
            sessions.open(id, request != null && Boolean.TRUE.equals(request.hidden()));
        }
        return status();
    }

    /** 定时心跳；页面当前是可见还是隐藏一并带上。 */
    @PostMapping("/ping")
    public Map<String, Object> ping(@RequestBody SessionRequest request) {
        String id = idOf(request);
        if (id != null) {
            sessions.ping(id, request == null ? null : request.hidden());
        }
        return status();
    }

    /** 页面切到后台（或最小化）。 */
    @PostMapping("/hide")
    public Map<String, Object> hide(@RequestBody SessionRequest request) {
        String id = idOf(request);
        if (id != null) {
            sessions.hide(id);
        }
        return status();
    }

    /** 页面关闭。 */
    @PostMapping("/close")
    public Map<String, Object> close(@RequestBody SessionRequest request) {
        String id = idOf(request);
        if (id != null) {
            sessions.close(id);
        }
        return status();
    }

    private static String idOf(SessionRequest request) {
        String id = request == null ? null : request.sessionId();
        return id == null || id.isBlank() ? null : id;
    }

    private Map<String, Object> status() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("active", sessions.activeCount());
        return body;
    }
}
