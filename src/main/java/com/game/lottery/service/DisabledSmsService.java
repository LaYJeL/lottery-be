package com.game.lottery.service;

import com.game.lottery.config.SmsProperties;
import com.game.lottery.exception.FeatureDisabledException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * Fails closed outside the {@code local} profile while no SMS provider is configured ({@code app.sms.provider}, spec
 * 4.8): {@code /verification/phone/send} answers 403 FEATURE_DISABLED. Users are then verified through the audited
 * admin override.
 */
@Service
@Profile("!local")
@ConditionalOnProperty(name = SmsProperties.PROVIDER, havingValue = SmsProperties.NONE, matchIfMissing = true)
public class DisabledSmsService implements SmsService {

    @Override
    public void sendSms(String phoneNumber, String message, String requestId) {
        throw new FeatureDisabledException("sms");
    }

    @Override
    public boolean isEnabled() {
        return false;
    }
}
