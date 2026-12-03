package com.game.lottery.service;

import com.game.lottery.exception.FeatureDisabledException;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * Fails closed outside the {@code local} profile until a real SMS provider exists (spec 4.8, Q1):
 * {@code /verification/phone/send} answers 403 FEATURE_DISABLED. Real users are verified through the audited admin
 * override instead.
 */
@Service
@Profile("!local")
public class DisabledSmsService implements SmsService {

    @Override
    public void sendSms(String phoneNumber, String message) {
        throw new FeatureDisabledException("sms");
    }

    @Override
    public boolean isEnabled() {
        return false;
    }
}
