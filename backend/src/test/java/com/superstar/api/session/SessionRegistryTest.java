package com.superstar.api.session;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SessionRegistryTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-14T10:00:00Z"));
    private final SessionRegistry registry = new SessionRegistry(clock);

    @Test
    void visibleSessionExpiresAfterTtlWithoutHeartbeat() {
        registry.open("tab", false);
        clock.advance(Duration.ofSeconds(29));
        assertEquals(0, registry.expireOlderThan(30, 86400));
        assertEquals(1, registry.activeCount());

        clock.advance(Duration.ofSeconds(2));
        assertEquals(1, registry.expireOlderThan(30, 86400));
        assertEquals(0, registry.activeCount());
    }

    @Test
    void hiddenSessionIsNotKilledByTimerThrottling() {
        registry.open("tab", false);
        clock.advance(Duration.ofSeconds(10));
        registry.hide("tab");

        // 后台标签页被节流到一分钟一次甚至冻结：模拟远超 30 秒没有任何心跳
        clock.advance(Duration.ofMinutes(30));
        assertEquals(0, registry.expireOlderThan(30, 86400));
        assertEquals(1, registry.activeCount());

        // 切回前台：前端立刻 open，恢复为可见会话
        registry.open("tab", false);
        clock.advance(Duration.ofSeconds(31));
        assertEquals(1, registry.expireOlderThan(30, 86400));
        assertEquals(0, registry.activeCount());
    }

    @Test
    void hiddenSessionStillExpiresAfterHiddenBackstop() {
        registry.open("tab", true);
        clock.advance(Duration.ofSeconds(86399));
        assertEquals(0, registry.expireOlderThan(30, 86400));
        clock.advance(Duration.ofSeconds(2));
        assertEquals(1, registry.expireOlderThan(30, 86400));
    }

    @Test
    void pingKeepsHiddenFlagWhenClientOmitsItAndRefreshesLastSeen() {
        registry.open("tab", true);
        clock.advance(Duration.ofMinutes(5));
        registry.ping("tab", null);
        clock.advance(Duration.ofMinutes(5));
        assertEquals(0, registry.expireOlderThan(30, 86400));
        assertEquals(1, registry.activeCount());

        // 显式上报可见后，重新按 30 秒短超时判定
        registry.ping("tab", false);
        clock.advance(Duration.ofSeconds(31));
        assertEquals(1, registry.expireOlderThan(30, 86400));
    }

    @Test
    void closeRemovesHiddenSessionImmediately() {
        registry.open("tab", true);
        registry.close("tab");
        assertEquals(0, registry.activeCount());
    }

    @Test
    void pingOfExpiredSessionRegistersItAgain() {
        registry.open("tab", false);
        clock.advance(Duration.ofSeconds(31));
        assertEquals(1, registry.expireOlderThan(30, 86400));
        registry.ping("tab", false);
        assertEquals(1, registry.activeCount());
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
