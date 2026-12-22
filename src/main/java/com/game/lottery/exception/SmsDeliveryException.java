package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The SMS provider did not accept a message or could not be reached. HTTP 502 SMS_DELIVERY_FAILED (not 503: the
 * frontend shows its maintenance page for that status). Messages must not contain the phone number or the text.
 */
public class SmsDeliveryException extends ApiException {

    public SmsDeliveryException(String message) {
        super(HttpStatus.BAD_GATEWAY, "SMS_DELIVERY_FAILED", message);
    }

    public SmsDeliveryException(String message, Throwable cause) {
        super(HttpStatus.BAD_GATEWAY, "SMS_DELIVERY_FAILED", message, cause);
    }
}
