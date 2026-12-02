package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * A feature is switched off by configuration (legacy money features, SMS outside the local profile).
 * HTTP 403 FEATURE_DISABLED, message {@code "Feature disabled: <name>"}.
 */
public class FeatureDisabledException extends ApiException {

    public FeatureDisabledException(String featureName) {
        super(HttpStatus.FORBIDDEN, "FEATURE_DISABLED", "Feature disabled: " + featureName);
    }
}
