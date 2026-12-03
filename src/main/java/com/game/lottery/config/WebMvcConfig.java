package com.game.lottery.config;

import com.game.lottery.security.ratelimit.RateLimitInterceptor;
import com.game.lottery.security.ratelimit.RateLimiterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Registers the rate-limit interceptor for {@code /api/**} only when a {@link RateLimiterRegistry} bean exists
 * (spec 10.3): {@code @WebMvcTest} slices include this configurer but not the registry component.
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final ObjectProvider<RateLimiterRegistry> rateLimiterRegistry;

    public WebMvcConfig(ObjectProvider<RateLimiterRegistry> rateLimiterRegistry) {
        this.rateLimiterRegistry = rateLimiterRegistry;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        RateLimiterRegistry limiter = rateLimiterRegistry.getIfAvailable();
        if (limiter != null) {
            registry.addInterceptor(new RateLimitInterceptor(limiter)).addPathPatterns("/api/**");
        }
    }
}
