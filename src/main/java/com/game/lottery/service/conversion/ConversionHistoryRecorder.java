package com.game.lottery.service.conversion;

import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.Conversion;
import com.game.lottery.model.ConversionStatusHistory;
import com.game.lottery.repository.ConversionStatusHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Writes one {@code conversion_status_history} row per change of status, cycle or review flag, in the caller's
 * transaction (spec 5.5). The row snapshots the conversion's current status, review flag and cycle.
 */
@Component
@RequiredArgsConstructor
public class ConversionHistoryRecorder {

    static final int MAX_REASON = 255;

    private final ConversionStatusHistoryRepository repository;

    /** One history entry; {@code fromStatus = null} for a new conversion, {@code actorId = null} for the system. */
    public record Change(ConversionStatus fromStatus, String reason, UUID conversionEventId, UUID pointsTransactionId,
            UUID actorId) {
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ConversionStatusHistory record(Conversion conversion, Change change, Instant now) {
        String reason = change.reason();
        return repository.save(ConversionStatusHistory.builder()
                .conversionId(conversion.getId())
                .fromStatus(change.fromStatus())
                .toStatus(conversion.getStatus())
                .reviewRequired(conversion.isReviewRequired())
                .cycle(conversion.getCycle())
                .reason(reason == null || reason.length() <= MAX_REASON ? reason : reason.substring(0, MAX_REASON))
                .conversionEventId(change.conversionEventId())
                .pointsTransactionId(change.pointsTransactionId())
                .actorId(change.actorId())
                .createdAt(now)
                .build());
    }
}
