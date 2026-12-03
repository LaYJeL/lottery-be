package com.game.lottery.security.ratelimit;

import com.game.lottery.config.RateLimitProperties;
import com.game.lottery.config.RateLimitProperties.KeyType;
import com.game.lottery.config.RateLimitProperties.Policy;
import com.game.lottery.exception.InternalInvariantException;
import com.game.lottery.exception.RateLimitExceededException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.time.Duration;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RateLimiterRegistryTest {

    private static final String IP = "203.0.113.7";

    private final RateLimitProperties properties = new RateLimitProperties();
    private final PostbackSourceAllowlist allowlist = mock(PostbackSourceAllowlist.class);
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private RateLimiterRegistry registry;

    @BeforeEach
    void setUp() {
        properties.getPolicies().put("otp-confirm", new Policy(3, Duration.ofHours(1), KeyType.USER, false));
        properties.getPolicies().put("postback", new Policy(2, Duration.ofMinutes(1), KeyType.IP, true));
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("meterRegistry", meterRegistry);
        ObjectProvider<MeterRegistry> provider = beans.getBeanProvider(MeterRegistry.class);
        registry = new RateLimiterRegistry(properties, allowlist, provider);
    }

    @Test
    void consume_shouldThrow429WithRetryAfter_whenBucketExhausted() {
        UUID user = UUID.randomUUID();
        IntStream.range(0, 3).forEach(i -> registry.consume("otp-confirm", user, IP));

        assertThatThrownBy(() -> registry.consume("otp-confirm", user, IP))
                .isInstanceOfSatisfying(RateLimitExceededException.class, ex -> {
                    assertThat(ex.getRetryAfterSeconds()).isBetween(1L, 1200L);
                    assertThat(ex.getErrorCode()).isEqualTo("RATE_LIMITED");
                });
        assertThat(meterRegistry.counter(RateLimiterRegistry.REJECTED_METRIC, "policy", "otp-confirm").count())
                .isEqualTo(1.0);
    }

    @Test
    void consume_shouldKeepIndependentBuckets_perUserAndPolicy() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        IntStream.range(0, 3).forEach(i -> registry.consume("otp-confirm", first, IP));

        assertThatCode(() -> registry.consume("otp-confirm", second, IP)).doesNotThrowAnyException();
        assertThatCode(() -> registry.consume("postback", first, IP)).doesNotThrowAnyException();
    }

    @Test
    void consume_shouldKeyByIp_whenUserPolicyCalledAnonymously() {
        IntStream.range(0, 3).forEach(i -> registry.consume("otp-confirm", null, IP));

        assertThatThrownBy(() -> registry.consume("otp-confirm", null, IP))
                .isInstanceOf(RateLimitExceededException.class);
        assertThatCode(() -> registry.consume("otp-confirm", null, "198.51.100.1")).doesNotThrowAnyException();
    }

    @Test
    void consume_shouldKeyByIp_whenIpPolicy() {
        registry.consume("postback", UUID.randomUUID(), IP);
        registry.consume("postback", UUID.randomUUID(), IP);

        assertThatThrownBy(() -> registry.consume("postback", UUID.randomUUID(), IP))
                .isInstanceOf(RateLimitExceededException.class);
    }

    @Test
    void consume_shouldSkipAllowlistedSources_whenPolicyAllowsIt() {
        when(allowlist.isAllowlisted(IP)).thenReturn(true);

        assertThatCode(() -> IntStream.range(0, 10).forEach(i -> registry.consume("postback", null, IP)))
                .doesNotThrowAnyException();
    }

    @Test
    void consume_shouldIgnoreAllowlist_whenPolicyDoesNotSkipIt() {
        UUID user = UUID.randomUUID();
        IntStream.range(0, 3).forEach(i -> registry.consume("otp-confirm", user, IP));

        assertThatThrownBy(() -> registry.consume("otp-confirm", user, IP))
                .isInstanceOf(RateLimitExceededException.class);
        verifyNoInteractions(allowlist);
    }

    @Test
    void consume_shouldDoNothing_whenDisabled() {
        properties.setEnabled(false);
        UUID user = UUID.randomUUID();

        assertThatCode(() -> IntStream.range(0, 10).forEach(i -> registry.consume("otp-confirm", user, IP)))
                .doesNotThrowAnyException();
        assertThatCode(() -> registry.consume("unknown", user, IP)).doesNotThrowAnyException();
    }

    @Test
    void consume_shouldFailFast_whenPolicyUnknown() {
        assertThatThrownBy(() -> registry.consume("typo", UUID.randomUUID(), IP))
                .isInstanceOf(InternalInvariantException.class);
    }
}
