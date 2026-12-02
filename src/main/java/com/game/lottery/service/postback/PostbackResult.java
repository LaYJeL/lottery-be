package com.game.lottery.service.postback;

import com.game.lottery.service.postback.adapter.PostbackAdapter;
import com.game.lottery.service.postback.adapter.PostbackOutcome;
import com.game.lottery.service.postback.adapter.PostbackResponses;
import org.springframework.http.ResponseEntity;

/**
 * Outcome of {@link PostbackService#handle} and the adapter that maps it to a response ({@code null} when the
 * network is unknown, so the default mapping of spec 7.7 applies).
 */
public record PostbackResult(PostbackOutcome outcome, PostbackAdapter adapter) {

    public ResponseEntity<String> toResponse() {
        return adapter == null ? PostbackResponses.of(outcome) : adapter.toResponse(outcome);
    }
}
