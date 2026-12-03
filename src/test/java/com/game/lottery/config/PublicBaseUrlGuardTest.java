package com.game.lottery.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PublicBaseUrlGuardTest {

    private final NetworksProperties networksProperties = new NetworksProperties();
    private final OfferwallProperties offerwallProperties = new OfferwallProperties();
    private final MockEnvironment environment = new MockEnvironment();
    private PublicBaseUrlGuard guard;

    @BeforeEach
    void setUp() {
        networksProperties.setSecrets(Map.of("bitlabs", "s3cret"));
        guard = new PublicBaseUrlGuard(networksProperties, offerwallProperties, environment);
    }

    @Test
    void problem_shouldReportLocalDefault_whenBitlabsSecretConfiguredOutsideLocalProfile() {
        networksProperties.setPublicBaseUrl("http://localhost:8088");

        assertThat(guard.problem()).hasValue("is not an https URL");
    }

    @Test
    void problem_shouldReportLoopbackHost_whenHttpsLocalhost() {
        networksProperties.setPublicBaseUrl("https://127.0.0.1");

        assertThat(guard.problem()).hasValue("points to a local host");
    }

    @Test
    void problem_shouldReportInvalidUrl_whenUnparseable() {
        networksProperties.setPublicBaseUrl("https://exa mple.com");

        assertThat(guard.problem()).hasValue("is not a valid URL");
    }

    @Test
    void problem_shouldBeEmpty_whenPublicHttpsUrl() {
        networksProperties.setPublicBaseUrl("https://api.example.com");

        assertThat(guard.problem()).isEmpty();
    }

    @Test
    void problem_shouldBeEmpty_whenLocalProfileActive() {
        networksProperties.setPublicBaseUrl("http://localhost:8088");
        environment.setActiveProfiles("local");

        assertThat(guard.problem()).isEmpty();
    }

    @Test
    void problem_shouldBeEmpty_whenBitlabsNotInUse() {
        networksProperties.setSecrets(Map.of());
        networksProperties.setPublicBaseUrl("http://localhost:8088");

        assertThat(guard.problem()).isEmpty();
    }

    @Test
    void problem_shouldCheck_whenOnlyOfferwallEnabled() {
        networksProperties.setSecrets(Map.of());
        offerwallProperties.getBitlabs().setEnabled(true);
        networksProperties.setPublicBaseUrl("http://api.example.com");

        assertThat(guard.problem()).hasValue("is not an https URL");
    }
}
