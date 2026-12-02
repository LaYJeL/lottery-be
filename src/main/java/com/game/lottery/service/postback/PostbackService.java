package com.game.lottery.service.postback;

import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.enums.PostbackProcessingStatus;
import com.game.lottery.exception.DuplicateLedgerTransactionException;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.persistence.PgErrors;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.service.conversion.ConversionService;
import com.game.lottery.service.conversion.ConversionService.ApplyResult;
import com.game.lottery.service.network.NetworkSecretResolver;
import com.game.lottery.service.postback.adapter.InvalidPostbackException;
import com.game.lottery.service.postback.adapter.ParsedPostback;
import com.game.lottery.service.postback.adapter.PostbackAdapter;
import com.game.lottery.service.postback.adapter.PostbackAdapterRegistry;
import com.game.lottery.service.postback.adapter.PostbackOutcome;
import com.game.lottery.service.postback.adapter.PostbackRequest;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The postback processing algorithm of spec 7.6. Not transactional itself: the raw log is written in its own
 * transactions ({@link PostbackEventLogger}) and the business effect in one apply transaction, so a rolled-back apply
 * still leaves a diagnostic row with the final outcome.
 */
@Slf4j
@Service
public class PostbackService {

    static final String REJECTED_METRIC = "postback.rejected";
    static final String VALID_SIGNATURE_BAD_IP_METRIC = "postback.valid_signature_bad_ip";
    static final String NEEDS_REVIEW_METRIC = "postback.needs_review";
    static final String IDEMPOTENCY_COLLISION_METRIC = "ledger.idempotency_collision";
    static final String INTEGRITY_ERROR_METRIC = "postback.integrity_error";
    static final String UK_CONVERSION_EVENTS_KEY = "uk_conversion_events_key";
    static final String UK_CONVERSIONS_NETWORK_TXN = "uk_conversions_network_txn";
    static final String UK_POINTS_TRANSACTIONS_IDEM = "uk_points_transactions_idem";
    private static final String MDC_NETWORK = "networkCode";
    private static final String MDC_EVENT = "postbackEventId";
    private static final String MDC_USER = "userId";
    private static final String MDC_CONVERSION = "conversionId";
    private static final String INTEGRITY_STATE_PREFIX = "23";

    private final AdvertiserNetworkRepository networkRepository;
    private final PostbackAdapterRegistry adapterRegistry;
    private final NetworkSecretResolver secretResolver;
    private final PostbackEventLogger eventLogger;
    private final PostbackRawLogSampler sampler;
    private final ConversionService conversionService;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public PostbackService(AdvertiserNetworkRepository networkRepository, PostbackAdapterRegistry adapterRegistry,
            NetworkSecretResolver secretResolver, PostbackEventLogger eventLogger, PostbackRawLogSampler sampler,
            ConversionService conversionService, PlatformTransactionManager transactionManager, Clock clock,
            ObjectProvider<MeterRegistry> meterRegistry) {
        this.networkRepository = networkRepository;
        this.adapterRegistry = adapterRegistry;
        this.secretResolver = secretResolver;
        this.eventLogger = eventLogger;
        this.sampler = sampler;
        this.conversionService = conversionService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.meterRegistry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
    }

    /** Handles one postback whose network code has already been validated (spec 7.1). Never throws. */
    public PostbackResult handle(PostbackRequest request) {
        MDC.put(MDC_NETWORK, request.networkCode());
        try {
            Optional<AdvertiserNetwork> found = networkRepository.findByCode(request.networkCode());
            if (found.isEmpty()) {
                reject("unknown_network");
                log.info("Postback for unknown network");
                return new PostbackResult(PostbackOutcome.UNKNOWN_NETWORK, null);
            }
            AdvertiserNetwork network = found.get();
            PostbackAdapter adapter = adapterRegistry.get(network.getAdapterType());
            return new PostbackResult(process(request, network, adapter), adapter);
        } catch (RuntimeException ex) {
            log.error("Postback processing failed", ex);
            return new PostbackResult(PostbackOutcome.INTERNAL_ERROR, null);
        } finally {
            MDC.remove(MDC_NETWORK);
            MDC.remove(MDC_EVENT);
            MDC.remove(MDC_USER);
            MDC.remove(MDC_CONVERSION);
        }
    }

    private PostbackOutcome process(PostbackRequest request, AdvertiserNetwork network, PostbackAdapter adapter) {
        Instant receivedAt = Instant.now(clock);
        String redacted = adapter.redactedQuery(request, network);
        boolean allowlistConfigured = !network.getAllowedIps().isEmpty();
        boolean ipAllowed = IpAllowlist.isAllowed(network.getAllowedIps(), request.remoteIp());
        RowContext row = new RowContext(network, receivedAt, request, redacted, ipAllowed);

        // 3. kill switch: sampled row only, regardless of the source
        if (network.getPostbackMode() == NetworkPostbackMode.DISABLED) {
            row.sampled(PostbackOutcome.REJECTED_DISABLED, null, "postbacks disabled");
            reject("disabled");
            log.info("Postback rejected: network disabled");
            return PostbackOutcome.REJECTED_DISABLED;
        }
        // 4. method
        if (!adapter.supportsMethod(request.httpMethod())) {
            row.byRule(PostbackOutcome.INVALID_REQUEST, false, allowlistConfigured, "method not supported");
            reject("method");
            log.info("Postback rejected: method {} not supported", request.httpMethod());
            return PostbackOutcome.INVALID_REQUEST;
        }
        // 6. secret + signature (computed even when the IP is not allowed)
        Optional<String> secret = secretResolver.resolve(network.getSecretRef());
        if (secret.isEmpty()) {
            row.byRule(PostbackOutcome.CONFIG_ERROR, false, allowlistConfigured, "secret not configured");
            reject("config_error");
            log.error("Postback rejected: no secret configured for networkId={}", network.getId());
            return PostbackOutcome.CONFIG_ERROR;
        }
        boolean signatureValid = adapter.verifySignature(request, network, secret.get());

        // 7 + 8. IP decision
        if (!ipAllowed) {
            row.byRule(PostbackOutcome.REJECTED_IP, signatureValid, allowlistConfigured, "source IP not allowed");
            reject("ip");
            if (signatureValid) {
                meterRegistry.counter(VALID_SIGNATURE_BAD_IP_METRIC).increment();
                log.error("valid signature from non-allowlisted IP {}", request.remoteIp());
            } else {
                log.info("Postback rejected: source IP not allowed");
            }
            return PostbackOutcome.REJECTED_IP;
        }
        // 9. signature decision
        if (!signatureValid) {
            row.byRule(PostbackOutcome.REJECTED_SIGNATURE, false, allowlistConfigured, "invalid signature");
            reject("signature");
            log.warn("Postback rejected: invalid signature");
            return PostbackOutcome.REJECTED_SIGNATURE;
        }

        UUID eventId = eventLogger.log(row.entry(PostbackProcessingStatus.RECEIVED, false, true, null));
        MDC.put(MDC_EVENT, eventId.toString());
        log.info("Postback received method={}", request.httpMethod());

        // 10. parse
        ParsedPostback parsed;
        try {
            parsed = adapter.parse(request, network);
        } catch (InvalidPostbackException ex) {
            eventLogger.updateStatus(eventId, PostbackProcessingStatus.INVALID_REQUEST, ex.getMessage(), null, null);
            log.info("Postback invalid: {}", ex.getMessage());
            return PostbackOutcome.INVALID_REQUEST;
        } catch (RuntimeException ex) {
            log.error("Postback parsing failed", ex);
            eventLogger.updateStatus(eventId, PostbackProcessingStatus.INTERNAL_ERROR, describe(ex), null, null);
            return PostbackOutcome.INTERNAL_ERROR;
        }
        if (parsed.kind() == PostbackEventKind.IGNORE) {
            eventLogger.updateStatus(eventId, PostbackProcessingStatus.IGNORED, parsed.reason(), parsed, null);
            log.info("Postback ignored: {}", parsed.reason());
            return PostbackOutcome.IGNORED;
        }
        if (parsed.kind() == PostbackEventKind.NEEDS_REVIEW) {
            eventLogger.updateStatus(eventId, PostbackProcessingStatus.NEEDS_REVIEW, parsed.reason(), parsed, null);
            meterRegistry.counter(NEEDS_REVIEW_METRIC).increment();
            log.error("Postback needs manual review: {} key={}", parsed.reason(), parsed.providerEventKey());
            return PostbackOutcome.NEEDS_REVIEW;
        }

        // 11. apply
        try {
            ApplyResult result = transactionTemplate.execute(status -> {
                ApplyResult applied = conversionService.apply(network, parsed, eventId, Instant.now(clock));
                eventLogger.markProcessed(eventId, applied.outcome().toProcessingStatus(), applied.message(), parsed,
                        applied.conversionId());
                return applied;
            });
            log.info("Postback processed outcome={} kind={}", result.outcome(), parsed.kind());
            return result.outcome();
        } catch (RuntimeException ex) {
            // 12 + 13. map the failure; the row gets its final status in a new transaction
            PostbackOutcome outcome = mapException(ex);
            eventLogger.updateStatus(eventId, outcome.toProcessingStatus(), describe(ex), parsed, null);
            return outcome;
        }
    }

    /** Exception → outcome of spec 7.6 step 12 (by SQLState and constraint name, never by exception type alone). */
    PostbackOutcome mapException(RuntimeException ex) {
        if (PgErrors.isUniqueViolation(ex, UK_CONVERSION_EVENTS_KEY)
                || PgErrors.isUniqueViolation(ex, UK_CONVERSIONS_NETWORK_TXN)) {
            log.info("Postback duplicate detected by constraint");
            return PostbackOutcome.DUPLICATE;
        }
        if (PgErrors.isUniqueViolation(ex, UK_POINTS_TRANSACTIONS_IDEM)
                || causedBy(ex, DuplicateLedgerTransactionException.class)) {
            meterRegistry.counter(IDEMPOTENCY_COLLISION_METRIC).increment();
            log.error("Ledger idempotency collision: ledger and conversion state diverged", ex);
            return PostbackOutcome.INTERNAL_ERROR;
        }
        if (causedBy(ex, PessimisticLockingFailureException.class)
                || causedBy(ex, ObjectOptimisticLockingFailureException.class)
                || PgErrors.sqlState(ex).filter(PgErrors.LOCK_NOT_AVAILABLE::equals).isPresent()) {
            log.warn("Postback lock conflict, provider will retry: {}", ex.toString());
            return PostbackOutcome.INTERNAL_ERROR;
        }
        if (causedBy(ex, DataIntegrityViolationException.class)
                || PgErrors.sqlState(ex).filter(state -> state.startsWith(INTEGRITY_STATE_PREFIX)).isPresent()) {
            meterRegistry.counter(INTEGRITY_ERROR_METRIC).increment();
            log.error("Postback integrity error", ex);
            return PostbackOutcome.INTERNAL_ERROR;
        }
        log.error("Postback apply failed", ex);
        return PostbackOutcome.INTERNAL_ERROR;
    }

    private void reject(String reason) {
        meterRegistry.counter(REJECTED_METRIC, "reason", reason).increment();
    }

    private static boolean causedBy(Throwable ex, Class<? extends Throwable> type) {
        Throwable current = ex;
        while (current != null) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return false;
    }

    private static String describe(Throwable ex) {
        String message = ex.getMessage();
        return ex.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    /** Writes rows for outcomes decided before parsing, following the full/sampled rule of step 7. */
    private final class RowContext {

        private final AdvertiserNetwork network;
        private final Instant receivedAt;
        private final PostbackRequest request;
        private final String redactedQuery;
        private final boolean ipAllowed;

        RowContext(AdvertiserNetwork network, Instant receivedAt, PostbackRequest request, String redactedQuery,
                boolean ipAllowed) {
            this.network = network;
            this.receivedAt = receivedAt;
            this.request = request;
            this.redactedQuery = redactedQuery;
            this.ipAllowed = ipAllowed;
        }

        /** Full row iff {@code signatureValid || (ipAllowed && allowlist configured)}, else sampled (budget). */
        void byRule(PostbackOutcome outcome, boolean signatureValid, boolean allowlistConfigured, String message) {
            boolean full = signatureValid || (ipAllowed && allowlistConfigured);
            Boolean storedSignature = outcome == PostbackOutcome.REJECTED_IP
                    || outcome == PostbackOutcome.REJECTED_SIGNATURE ? signatureValid : null;
            if (full) {
                eventLogger.log(entry(outcome.toProcessingStatus(), false, storedSignature, message));
            } else {
                sampled(outcome, storedSignature, message);
            }
        }

        void sampled(PostbackOutcome outcome, Boolean signatureValid, String message) {
            if (sampler.tryAcquire(network.getId())) {
                eventLogger.log(entry(outcome.toProcessingStatus(), true, signatureValid, message));
            }
        }

        PostbackEventLogger.Entry entry(PostbackProcessingStatus status, boolean sampled, Boolean signatureValid,
                String message) {
            return new PostbackEventLogger.Entry(network, receivedAt, request.remoteIp(), request.httpMethod(),
                    redactedQuery, sampled, request.userAgent(), signatureValid, ipAllowed, status, message);
        }
    }
}
