package com.superstar.api.job;

/** Limits tasks entering worker execution while allowing the configured limit to change at runtime. */
final class ConcurrencyGate {

    private int limit;
    private int active;

    ConcurrencyGate(int limit) {
        this.limit = limit;
    }

    synchronized void enter() throws InterruptedException {
        while (active >= limit) {
            wait();
        }
        active++;
    }

    synchronized void leave() {
        active--;
        notifyAll();
    }

    synchronized void setLimit(int limit) {
        this.limit = limit;
        notifyAll();
    }

    synchronized int limit() {
        return limit;
    }
}
