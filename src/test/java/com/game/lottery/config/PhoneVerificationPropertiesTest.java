package com.game.lottery.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

class PhoneVerificationPropertiesTest {

    private static final String CALLING_CODES = "app.phone-verification.allowed-calling-codes=";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withUserConfiguration(TestConfig.class);

    @Test
    void allowedCallingCodes_shouldBind_whenCommaSeparatedDigits() {
        runner.withPropertyValues(CALLING_CODES + "380, 48").run(context -> assertThat(
                context.getBean(PhoneVerificationProperties.class).getAllowedCallingCodes())
                .containsExactly("380", "48"));
    }

    /** An empty entry would allow every country, a plus sign would allow none. */
    @ParameterizedTest
    @ValueSource(strings = { "380,", "380,,48", "+380", "", "0380" })
    void context_shouldNotStart_whenCallingCodeIsEmptyOrNotDigits(String codes) {
        runner.withPropertyValues(CALLING_CODES + codes).run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties
    @Import(PhoneVerificationProperties.class)
    static class TestConfig {
    }
}
