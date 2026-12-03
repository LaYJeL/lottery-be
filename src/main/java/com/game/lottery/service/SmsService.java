package com.game.lottery.service;

public interface SmsService {

    void sendSms(String phoneNumber, String message);

    /** {@code false} when no provider can send (callers fail fast with 403 FEATURE_DISABLED, no side effects). */
    default boolean isEnabled() {
        return true;
    }
}
