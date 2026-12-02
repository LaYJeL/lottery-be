package com.game.lottery.security.ratelimit;

import com.game.lottery.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Enforces {@link RateLimited} on controller methods (spec 10.3). Deliberately <b>not</b> a Spring bean:
 * {@code WebMvcConfig} registers it only when a {@link RateLimiterRegistry} exists, so {@code @WebMvcTest} slices
 * start without rate limiting. The exception thrown on a hit is rendered by {@code GlobalExceptionHandler}.
 */
public class RateLimitInterceptor implements HandlerInterceptor {

    private final RateLimiterRegistry registry;

    public RateLimitInterceptor(RateLimiterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod handlerMethod) {
            RateLimited limit = findAnnotation(handlerMethod);
            if (limit != null) {
                registry.consume(limit.value(), CurrentUser.get(), request.getRemoteAddr());
            }
        }
        return true;
    }

    private static RateLimited findAnnotation(HandlerMethod handlerMethod) {
        RateLimited onMethod = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getMethod(), RateLimited.class);
        if (onMethod != null) {
            return onMethod;
        }
        return AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getBeanType(), RateLimited.class);
    }
}
