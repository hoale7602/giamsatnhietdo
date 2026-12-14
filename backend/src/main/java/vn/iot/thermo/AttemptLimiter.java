package vn.iot.thermo;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class AttemptLimiter {
    private record Window(long expiresAt, AtomicInteger count) {}
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    public boolean allow(String key) {
        long now = System.currentTimeMillis();
        Window window = windows.compute(key, (k, old) -> old == null || old.expiresAt < now ? new Window(now + 60_000, new AtomicInteger()) : old);
        return window.count.incrementAndGet() <= 20;
    }
    @Scheduled(fixedDelay = 60_000) public void clean() { windows.entrySet().removeIf(e -> e.getValue().expiresAt < System.currentTimeMillis()); }
}
