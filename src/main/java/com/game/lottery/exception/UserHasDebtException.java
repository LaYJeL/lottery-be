package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The user owes points after a reversal and cannot proceed. HTTP 409 USER_HAS_DEBT.
 */
public class UserHasDebtException extends ApiException {

    public UserHasDebtException(String message) {
        super(HttpStatus.CONFLICT, "USER_HAS_DEBT", message);
    }
}
