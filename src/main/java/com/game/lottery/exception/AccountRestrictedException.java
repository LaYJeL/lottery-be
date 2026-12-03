package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The account is not active. HTTP 403 ACCOUNT_RESTRICTED.
 */
public class AccountRestrictedException extends ApiException {

    public AccountRestrictedException(String message) {
        super(HttpStatus.FORBIDDEN, "ACCOUNT_RESTRICTED", message);
    }
}
