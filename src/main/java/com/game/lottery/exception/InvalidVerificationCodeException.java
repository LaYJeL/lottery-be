package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The verification code is wrong, expired, exhausted or was issued for another number. HTTP 400 VERIFICATION_CODE_INVALID.
 */
public class InvalidVerificationCodeException extends ApiException {

    public InvalidVerificationCodeException(String message) {
        super(HttpStatus.BAD_REQUEST, "VERIFICATION_CODE_INVALID", message);
    }
}
