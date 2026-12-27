package com.resolvehub.identity.security;

import org.springframework.stereotype.Component;
import java.time.Clock;
import java.util.*;

@Component
public class LoginLimiter {
    private final Clock clock;
    private final Map<String, Integer> counts = new HashMap<>();
    private long window;

    public LoginLimiter(Clock clock) { this.clock = clock; }

    public synchronized boolean allow(String remote, String email) {
        long minute = clock.instant().getEpochSecond() / 60;
        if (minute != window) {
            window = minute;
            counts.clear();
        }
        if (counts.size() >= 50000) return false;
        return counts.merge("ip:" + remote, 1, Integer::sum) <= 60
                && counts.merge("account:" + email, 1, Integer::sum) <= 10;
    }
}
