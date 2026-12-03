package com.game.lottery.service.postback;

import com.game.lottery.config.PostbackProperties;
import com.game.lottery.enums.PostbackProcessingStatus;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.PostbackEvent;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.repository.PostbackEventRepository;
import com.game.lottery.service.postback.adapter.ParsedPostback;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Writes the raw postback log ({@code postback_events}, spec 7.6 steps 7, 11, 13). Rows are written and updated in
 * their own transactions so they survive a rolled-back business transaction; the final status of an applied postback
 * is written inside the business transaction ({@link #markProcessed}).
 */
@Component
@RequiredArgsConstructor
public class PostbackEventLogger {

    static final int MAX_REMOTE_IP = 45;
    static final int MAX_METHOD = 8;
    static final int MAX_USER_AGENT = 512;
    static final int MAX_ERROR_MESSAGE = 1000;
    static final int MAX_RAW_QUERY = 2048;

    private final PostbackEventRepository repository;
    private final AdvertiserNetworkRepository networkRepository;
    private final PostbackProperties properties;
    private final Clock clock;

    /** One row to write; {@code redactedQuery} is truncated here according to {@code sampled}. */
    public record Entry(AdvertiserNetwork network, Instant receivedAt, String remoteIp, String httpMethod,
            String redactedQuery, boolean sampled, String userAgent, Boolean signatureValid, Boolean ipAllowed,
            PostbackProcessingStatus status, String errorMessage) {
    }

    /** Inserts a row in a new transaction (committed even if later steps fail) and returns its id. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public UUID log(Entry entry) {
        int cap = entry.sampled() ? properties.getRawLog().getSampledMaxChars()
                : properties.getRawLog().getFullMaxChars();
        boolean terminal = entry.status() != PostbackProcessingStatus.RECEIVED;
        PostbackEvent event = PostbackEvent.builder()
                .network(networkRepository.getReferenceById(entry.network().getId()))
                .receivedAt(entry.receivedAt())
                .remoteIp(truncate(entry.remoteIp() == null ? "" : entry.remoteIp(), MAX_REMOTE_IP))
                .httpMethod(truncate(entry.httpMethod(), MAX_METHOD))
                .rawQuery(truncate(entry.redactedQuery(), Math.min(cap, MAX_RAW_QUERY)))
                .sampled(entry.sampled())
                .userAgent(truncate(entry.userAgent(), MAX_USER_AGENT))
                .signatureValid(entry.signatureValid())
                .ipAllowed(entry.ipAllowed())
                .processingStatus(entry.status())
                .errorMessage(truncate(entry.errorMessage(), MAX_ERROR_MESSAGE))
                .processedAt(terminal ? Instant.now(clock) : null)
                .build();
        return repository.save(event).getId();
    }

    /** Final status of a postback that was not applied (business transaction rolled back or not run). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void updateStatus(UUID eventId, PostbackProcessingStatus status, String message, ParsedPostback parsed,
            UUID conversionId) {
        apply(eventId, status, message, parsed, conversionId);
    }

    /** Final status written inside the business transaction (spec 7.6 step 11). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void markProcessed(UUID eventId, PostbackProcessingStatus status, String message, ParsedPostback parsed,
            UUID conversionId) {
        apply(eventId, status, message, parsed, conversionId);
    }

    private void apply(UUID eventId, PostbackProcessingStatus status, String message, ParsedPostback parsed,
            UUID conversionId) {
        if (eventId == null) {
            return;
        }
        repository.findById(eventId).ifPresent(event -> {
            event.setProcessingStatus(status);
            event.setErrorMessage(truncate(message, MAX_ERROR_MESSAGE));
            if (parsed != null) {
                event.setEventKind(parsed.kind());
                event.setProviderEventKey(parsed.providerEventKey());
                event.setConversionRef(parsed.conversionRef());
            }
            event.setConversionId(conversionId);
            event.setProcessedAt(Instant.now(clock));
        });
    }

    static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
