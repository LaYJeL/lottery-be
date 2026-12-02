package com.game.lottery.security.ratelimit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Applies the named {@code app.rate-limit.policies} policy to a controller method (or all methods of a controller)
 * (spec 10.3). Enforced by {@link RateLimitInterceptor}; exceeding it answers 429 RATE_LIMITED with
 * {@code Retry-After}.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.METHOD, ElementType.TYPE })
public @interface RateLimited {

    /** Policy name, e.g. {@code "read"}, {@code "click"}, {@code "postback"}. */
    String value();
}
