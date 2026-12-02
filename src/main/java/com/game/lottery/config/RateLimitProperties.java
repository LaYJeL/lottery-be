package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * In-memory, per-instance rate limits ({@code app.rate-limit}, spec 10.3). Policy names are referenced by
 * {@code @RateLimited("<policy>")}.
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.rate-limit")
public class RateLimitProperties {

    private boolean enabled = true;
    private Map<String, Policy> policies = new LinkedHashMap<>();

    public enum KeyType {
        /** The authenticated user id (falls back to the client IP for anonymous requests). */
        USER,
        /** The client IP ({@code request.getRemoteAddr()}; trustworthy only with the proxy setup of 4.3). */
        IP
    }

    /**
     * @param capacity                bucket size (requests per {@code refillPeriod})
     * @param refillPeriod            period in which {@code capacity} tokens are refilled (greedy)
     * @param key                     what the bucket is keyed by
     * @param skipAllowlistedSources  requests from any network's allowlisted IP bypass the bucket (postback)
     */
    public record Policy(long capacity, Duration refillPeriod, KeyType key, boolean skipAllowlistedSources) {
    }
}
