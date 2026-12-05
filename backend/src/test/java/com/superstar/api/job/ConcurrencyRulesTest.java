package com.superstar.api.job;

import com.superstar.api.common.ApiException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * D19 那条"实测踩出来的硬约束"的回归测试。
 * 这些用例存在的意义是：将来有人觉得"8 并发开 2 倍速也没事吧"时，测试会先拦住他。
 */
class ConcurrencyRulesTest {

    @Test
    @DisplayName("8 并发 + 2 倍速必须被拒（实测会被平台清零进度）")
    void rejectsFastSpeedWithHighConcurrency() {
        ApiException error = assertThrows(ApiException.class, () -> ConcurrencyRules.validate(8, 2.0));
        assertEquals("SPEED_LOCKED_BY_CONCURRENCY", error.code());
    }

    @Test
    @DisplayName("7 并发 + 2 倍速也要拒（阈值是 >6，不是 >=8）")
    void rejectsFastSpeedAtSeven() {
        assertThrows(ApiException.class, () -> ConcurrencyRules.validate(7, 2.0));
    }

    @Test
    @DisplayName("6 并发 + 2 倍速是允许的（边界上不拦）")
    void allowsFastSpeedAtSix() {
        assertDoesNotThrow(() -> ConcurrencyRules.validate(6, 2.0));
    }

    @Test
    @DisplayName("8 并发 + 1.5 倍速是允许的（降速后可以跑满并发）")
    void allowsCappedSpeedAtEight() {
        assertDoesNotThrow(() -> ConcurrencyRules.validate(8, 1.5));
    }

    @Test
    @DisplayName("并发超出 1–8 一律拒")
    void rejectsConcurrencyOutOfRange() {
        assertEquals("CHAPTER_JOBS_OUT_OF_RANGE",
                assertThrows(ApiException.class, () -> ConcurrencyRules.validate(9, 1.0)).code());
        assertEquals("CHAPTER_JOBS_OUT_OF_RANGE",
                assertThrows(ApiException.class, () -> ConcurrencyRules.validate(0, 1.0)).code());
    }

    @Test
    @DisplayName("倍速只能是 (0, 2] 之间的值")
    void rejectsSpeedOutOfRange() {
        assertEquals("SPEED_OUT_OF_RANGE",
                assertThrows(ApiException.class, () -> ConcurrencyRules.validate(4, 2.5)).code());
        assertEquals("SPEED_OUT_OF_RANGE",
                assertThrows(ApiException.class, () -> ConcurrencyRules.validate(4, 0)).code());
    }

    @Test
    @DisplayName("高并发时给出的最高倍速是 1.5，否则 2")
    void reportsMaxSpeed() {
        assertEquals(1.5, ConcurrencyRules.maxSpeedFor(7));
        assertEquals(2.0, ConcurrencyRules.maxSpeedFor(6));
    }
}
