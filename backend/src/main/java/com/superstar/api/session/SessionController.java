package com.superstar.api.session;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 页面的开/心跳/关。前端每 10 秒 ping 一次，关闭时用 sendBeacon 发 close。
 *
 * 没有登录鉴权，也不打算有：这个服务只监听 127.0.0.1（见 README 的启动说明）。
 */
@RestController
@RequestMapping("/api/session")
public class SessionController {

    /** 一次请求只带一个页面 id。 */
    public record SessionRequest(String sessionId) {
    }

    private final SessionRegistry sessions;

    public SessionController(SessionRegistry sessions) {
        this.sessions = sessions;
    }

    @PostMapping("/open")
    public Map<String, Object> open(@RequestBody SessionRequest request) {
        return apply(request, true, false);
    }

    @PostMapping("/ping")
    public Map<String, Object> ping(@RequestBody SessionRequest request) {
        return apply(request, false, false);
    }

    @PostMapping("/close")
    public Map<String, Object> close(@RequestBody SessionRequest request) {
        return apply(request, false, true);
    }

    private Map<String, Object> apply(SessionRequest request, boolean open, boolean close) {
        String id = request == null ? null : request.sessionId();
        if (id != null && !id.isBlank()) {
            if (close) {
                sessions.close(id);
            } else if (open) {
                sessions.open(id);
            } else {
                sessions.ping(id);
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("active", sessions.activeCount());
        return body;
    }
}
