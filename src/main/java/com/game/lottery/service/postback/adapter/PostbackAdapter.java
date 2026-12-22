package com.game.lottery.service.postback.adapter;

import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.model.AdvertiserNetwork;
import org.springframework.http.ResponseEntity;

/**
 * Provider-specific part of postback handling (spec 7.2).
 */
public interface PostbackAdapter {

    NetworkAdapterType type();

    /** BITLABS, CPX_RESEARCH: GET only; GENERIC: GET, POST. */
    boolean supportsMethod(String httpMethod);

    /** Constant-time comparison only ({@code MessageDigest.isEqual} on byte arrays). Never log the secret. */
    boolean verifySignature(PostbackRequest request, AdvertiserNetwork network, String secret);

    /** Query string to persist/log: secret-bearing params replaced by {@code ***}. */
    String redactedQuery(PostbackRequest request, AdvertiserNetwork network);

    /** Parses ONLY the signed part of the URL. Throws {@link InvalidPostbackException}(reason). */
    ParsedPostback parse(PostbackRequest request, AdvertiserNetwork network);

    /** Maps the outcome to what the provider expects (status code + plain-text body); default table of 7.7. */
    default ResponseEntity<String> toResponse(PostbackOutcome outcome) {
        return PostbackResponses.of(outcome);
    }
}
