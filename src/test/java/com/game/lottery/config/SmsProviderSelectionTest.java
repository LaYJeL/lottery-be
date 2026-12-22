package com.game.lottery.config;

import com.game.lottery.service.DisabledSmsService;
import com.game.lottery.service.MockSmsService;
import com.game.lottery.service.SmsService;
import com.game.lottery.service.TurboSmsService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

/** Which {@link SmsService} runs for {@code app.sms.provider} and the {@code local} profile. */
class SmsProviderSelectionTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(SmsBeans.class);

    @Test
    void smsService_shouldBeDisabled_whenNoProviderOutsideLocalProfile() {
        runner.withPropertyValues("app.sms.provider=none").run(context -> {
            assertThat(context).hasSingleBean(SmsService.class).hasSingleBean(DisabledSmsService.class);
            assertThat(context.getBean(SmsService.class).isEnabled()).isFalse();
        });
    }

    @Test
    void smsService_shouldBeMock_whenNoProviderInLocalProfile() {
        runner.withPropertyValues("app.sms.provider=none", "spring.profiles.active=local")
                .run(context -> assertThat(context).hasSingleBean(SmsService.class)
                        .hasSingleBean(MockSmsService.class));
    }

    @Test
    void smsService_shouldBeTurboSms_whenSelectedInAnyProfile() {
        ApplicationContextRunner turbo = runner.withPropertyValues("app.sms.provider=turbosms",
                "app.sms.turbosms.token=t", "app.sms.turbosms.sender=LuckyPlay");
        turbo.run(context -> assertThat(context).hasSingleBean(SmsService.class)
                .hasSingleBean(TurboSmsService.class));
        turbo.withPropertyValues("spring.profiles.active=local").run(context -> assertThat(context)
                .hasSingleBean(SmsService.class).hasSingleBean(TurboSmsService.class));
    }

    @Test
    void context_shouldNotStart_whenProviderUnknownOrTokenMissing() {
        runner.withPropertyValues("app.sms.provider=twillio").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.sms.provider=turbosms").run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties
    @Import({ SmsProperties.class, DisabledSmsService.class, MockSmsService.class, TurboSmsService.class })
    static class SmsBeans {
    }
}
