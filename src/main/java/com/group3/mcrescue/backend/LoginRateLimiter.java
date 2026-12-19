package com.group3.mcrescue.backend;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Minimal in-memory sliding-window failure limiter for auth endpoints.
 * Sufficient for the single-instance demo backend; swap for a shared store
 * if the backend is ever scaled horizontally.
 */
public class LoginRateLimiter {

    private final int maxAttempts;
    private final long windowMs;
    private final Map<String, Deque<Long>> failures = new ConcurrentHashMap<>();

    public LoginRateLimiter(int maxAttempts, long windowMs) {
        this.maxAttempts = maxAttempts;
        this.windowMs = windowMs;
    }

    public synchronized boolean tooManyAttempts(String key, long nowMs) {
        Deque<Long> hits = failures.get(key);
        if (hits == null) return false;
        prune(hits, nowMs);
        if (hits.isEmpty()) {
            failures.remove(key);
            return false;
        }
        return hits.size() >= maxAttempts;
    }

    public synchronized void recordFailure(String key, long nowMs) {
        Deque<Long> hits = failures.computeIfAbsent(key, k -> new ArrayDeque<>());
        prune(hits, nowMs);
        hits.addLast(nowMs);
    }

    public synchronized void clear(String key) {
        failures.remove(key);
    }

    private void prune(Deque<Long> hits, long nowMs) {
        while (!hits.isEmpty() && nowMs - hits.peekFirst() > windowMs) {
            hits.pollFirst();
        }
    }
}
