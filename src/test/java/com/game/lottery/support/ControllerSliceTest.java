package com.game.lottery.support;

import com.game.lottery.config.CorsConfig;
import com.game.lottery.config.SecurityConfig;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AliasFor;
import org.springframework.test.context.TestPropertySource;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Shared {@code @WebMvcTest} slice with the real security configuration (method security, admin URL rule, CORS) and
 * rate limiting disabled. Tests still declare their own {@code @MockBean}s (at least {@code UserProvisioningService},
 * required by {@link SecurityConfig}) and authenticate with
 * {@code SecurityMockMvcRequestPostProcessors.jwt()}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@WebMvcTest
@Import({ SecurityConfig.class, CorsConfig.class })
@TestPropertySource(properties = "app.rate-limit.enabled=false")
public @interface ControllerSliceTest {

    /** Controllers to include in the slice (alias for {@link WebMvcTest#controllers()}). */
    @AliasFor(annotation = WebMvcTest.class, attribute = "controllers")
    Class<?>[] value() default {};

    /** Controllers to include in the slice (alias for {@link WebMvcTest#controllers()}). */
    @AliasFor(annotation = WebMvcTest.class, attribute = "controllers")
    Class<?>[] controllers() default {};
}
