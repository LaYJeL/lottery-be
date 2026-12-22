package com.game.lottery.service;

public interface SmsService {

    /**
     * Sends one SMS. Call it outside database transactions.
     *
     * @param phoneNumber E.164
     * @param requestId   idempotency key of this SMS: a provider call repeated with the same id sends nothing twice
     * @throws com.game.lottery.exception.SmsDeliveryException the provider did not accept the message
     */
    void sendSms(String phoneNumber, String message, String requestId);

    /** {@code false} when no provider can send (callers fail fast with 403 FEATURE_DISABLED, no side effects). */
    default boolean isEnabled() {
        return true;
    }
}
