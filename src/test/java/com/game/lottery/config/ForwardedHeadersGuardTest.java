package com.game.lottery.config;

import org.apache.catalina.valves.RemoteIpValve;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.autoconfigure.web.ServerProperties.ForwardHeadersStrategy;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ForwardedHeadersGuardTest {

    private static final String EXPLICIT_PROXIES = "10\\.0\\.3\\.17|10\\.0\\.3\\.18";

    @Test
    void validate_shouldFail_whenNativeAndProxiesBlank() {
        assertThatThrownBy(() -> ForwardedHeadersGuard.validate(ForwardHeadersStrategy.NATIVE, "  "))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ForwardedHeadersGuard.validate(ForwardHeadersStrategy.NATIVE, null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void validate_shouldFail_whenNativeAndProxiesNeverMatching() {
        assertThatThrownBy(() -> ForwardedHeadersGuard.validate(ForwardHeadersStrategy.NATIVE, "^$"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void validate_shouldFail_whenNativeAndProxiesAreTomcatDefault() {
        String bootDefault = new ServerProperties().getTomcat().getRemoteip().getInternalProxies();
        String tomcatDefault = new RemoteIpValve().getInternalProxies();

        assertThatThrownBy(() -> ForwardedHeadersGuard.validate(ForwardHeadersStrategy.NATIVE, bootDefault))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ForwardedHeadersGuard.validate(ForwardHeadersStrategy.NATIVE, tomcatDefault))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void validate_shouldPass_whenNativeAndExplicitProxies() {
        assertThatCode(() -> ForwardedHeadersGuard.validate(ForwardHeadersStrategy.NATIVE, EXPLICIT_PROXIES))
                .doesNotThrowAnyException();
    }

    @Test
    void validate_shouldPass_whenStrategyNone() {
        assertThatCode(() -> ForwardedHeadersGuard.validate(ForwardHeadersStrategy.NONE, null))
                .doesNotThrowAnyException();
        assertThatCode(() -> ForwardedHeadersGuard.validate(ForwardHeadersStrategy.NONE, "^$"))
                .doesNotThrowAnyException();
    }

    @Test
    void validate_shouldFail_whenStrategyFramework() {
        assertThatThrownBy(() -> ForwardedHeadersGuard.validate(ForwardHeadersStrategy.FRAMEWORK, EXPLICIT_PROXIES))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void verify_shouldFail_whenEnvironmentIsNativeWithDefaultProxies() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("server.forward-headers-strategy", "native");

        assertThatThrownBy(() -> new ForwardedHeadersGuard(env).verify())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void verify_shouldPass_whenEnvironmentIsNativeWithExplicitProxies() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("server.forward-headers-strategy", "native")
                .withProperty("server.tomcat.remoteip.internal-proxies", EXPLICIT_PROXIES);

        assertThatCode(() -> new ForwardedHeadersGuard(env).verify()).doesNotThrowAnyException();
    }

    @Test
    void verify_shouldPass_whenEnvironmentHasNoForwardingConfig() {
        assertThatCode(() -> new ForwardedHeadersGuard(new MockEnvironment()).verify())
                .doesNotThrowAnyException();
    }

    @Test
    void verify_shouldFail_whenKubernetesDetectedAndStrategyUnset() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("spring.main.cloud-platform", "kubernetes");

        assertThatThrownBy(() -> new ForwardedHeadersGuard(env).verify())
                .isInstanceOf(IllegalStateException.class);
    }
}
