package com.game.lottery.service.postback;

import com.game.lottery.config.PostbackProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-network, per-minute in-memory budget for sampled raw-log rows of rejected traffic (spec 7.6 step 7), so a flood
 * of unauthenticated requests cannot fill the table. Per instance only.
 */
@Component
@RequiredArgsConstructor
public class PostbackRawLogSampler {

    private static final long SECONDS_PER_MINUTE = 60;

    private final PostbackProperties properties;
    private final Clock clock;
    private final Map<UUID, Window> windows = new ConcurrentHashMap<>();

    /** {@code true} when another sampled row may be written for {@code networkId} in the current minute. */
    public boolean tryAcquire(UUID networkId) {
        long minute = Instant.now(clock).getEpochSecond() / SECONDS_PER_MINUTE;
        int limit = properties.getRawLog().getSampledPerMinute();
        Window window = windows.compute(networkId, (id, current) -> current == null || current.minute() != minute
                ? new Window(minute, 1) : new Window(minute, current.count() + 1));
        return window.count() <= limit;
    }

    private record Window(long minute, int count) {
    }
}
