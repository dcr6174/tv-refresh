package com.chand.minimalhome.companion;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.LongSupplier;

/** Sliding-window limiter: at most {@code max} events per key within {@code windowMillis}. */
final class RateLimiter {
    private static final int MAX_KEYS = 256;
    private final int max;
    private final long windowMillis;
    private final LongSupplier clock;
    private final Map<String, ArrayDeque<Long>> events = new HashMap<>();

    RateLimiter(int max, long windowMillis, LongSupplier clock) {
        this.max = max;
        this.windowMillis = windowMillis;
        this.clock = clock;
    }

    /** Records an event and returns true, or returns false (recording nothing) when over the limit. */
    synchronized boolean tryAcquire(String key) {
        long now = clock.getAsLong();
        prune(now);
        ArrayDeque<Long> times = events.get(key);
        if (times == null) {
            if (events.size() >= MAX_KEYS) return false; // Fail closed under a flood of distinct keys.
            times = new ArrayDeque<>();
            events.put(key, times);
        }
        if (times.size() >= max) return false;
        times.addLast(now);
        return true;
    }

    /** Milliseconds until another event for this key would be allowed (0 if allowed now). */
    synchronized long retryAfterMillis(String key) {
        long now = clock.getAsLong();
        prune(now);
        ArrayDeque<Long> times = events.get(key);
        if (times == null || times.size() < max) return 0;
        return Math.max(0, times.peekFirst() + windowMillis - now);
    }

    private void prune(long now) {
        Iterator<Map.Entry<String, ArrayDeque<Long>>> it = events.entrySet().iterator();
        while (it.hasNext()) {
            ArrayDeque<Long> times = it.next().getValue();
            while (!times.isEmpty() && times.peekFirst() + windowMillis <= now) times.removeFirst();
            if (times.isEmpty()) it.remove();
        }
    }
}
