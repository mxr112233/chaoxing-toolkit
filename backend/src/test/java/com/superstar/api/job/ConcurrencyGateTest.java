package com.superstar.api.job;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConcurrencyGateTest {

    @Test
    void shrinkingWaitsForExistingTasksBeforeAdmittingMore() throws Exception {
        ConcurrencyGate gate = new ConcurrencyGate(2);
        gate.enter();
        gate.enter();
        gate.setLimit(1);

        CountDownLatch entered = new CountDownLatch(1);
        Thread waitingTask = new Thread(() -> {
            try {
                gate.enter();
                entered.countDown();
                gate.leave();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        waitingTask.start();

        try {
            assertFalse(entered.await(150, TimeUnit.MILLISECONDS));
            gate.leave();
            assertFalse(entered.await(150, TimeUnit.MILLISECONDS));
            gate.leave();
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            waitingTask.join(2000);
            assertFalse(waitingTask.isAlive());
        } finally {
            waitingTask.interrupt();
            waitingTask.join(2000);
        }
    }

    @Test
    void expandingAdmitsWaitingTasks() throws Exception {
        ConcurrencyGate gate = new ConcurrencyGate(1);
        gate.enter();
        CountDownLatch entered = new CountDownLatch(1);
        Thread waitingTask = new Thread(() -> {
            try {
                gate.enter();
                entered.countDown();
                gate.leave();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        waitingTask.start();

        try {
            assertFalse(entered.await(150, TimeUnit.MILLISECONDS));
            gate.setLimit(2);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            waitingTask.join(2000);
            assertFalse(waitingTask.isAlive());
        } finally {
            gate.leave();
            waitingTask.interrupt();
            waitingTask.join(2000);
        }
    }
}
