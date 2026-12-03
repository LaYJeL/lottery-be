package com.game.lottery.service.postback;

import com.game.lottery.config.NetworksProperties;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.enums.PostbackProcessingStatus;
import com.game.lottery.exception.DuplicateLedgerTransactionException;
import com.game.lottery.model.AdvertiserNetwork;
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
import com.game.lottery.service.postback.adapter.PostbackResponses;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class PostbackServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final String ALLOWED_IP = "18.199.243.90";
    private static final String QUERY = "uid=u&tx=t1&usd=1.00&hash=abc";

    @Mock
    private AdvertiserNetworkRepository networkRepository;
    @Mock
    private PostbackAdapterRegistry adapterRegistry;
    @Mock
    private PostbackAdapter adapter;
    @Mock
    private PostbackEventLogger eventLogger;
    @Mock
    private PostbackRawLogSampler sampler;
    @Mock
    private ConversionService conversionService;
    @Mock
    private PlatformTransactionManager transactionManager;
    @Mock
    private ObjectProvider<MeterRegistry> meterRegistryProvider;

    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final NetworksProperties networksProperties = new NetworksProperties();
    private final UUID eventId = UUID.randomUUID();
    private AdvertiserNetwork network;
    private PostbackService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        given(meterRegistryProvider.getIfAvailable(any(Supplier.class))).willReturn(meterRegistry);
        Map<String, String> secrets = new HashMap<>();
        secrets.put("bitlabs", "test-secret");
        networksProperties.setSecrets(secrets);
        network = AdvertiserNetwork.builder().id(UUID.randomUUID()).code("bitlabs").secretRef("bitlabs")
                .adapterType(NetworkAdapterType.BITLABS).allowedIps(new ArrayList<>(List.of(ALLOWED_IP)))
                .postbackMode(NetworkPostbackMode.ACTIVE).active(true).build();
        service = new PostbackService(networkRepository, adapterRegistry, new NetworkSecretResolver(networksProperties),
                eventLogger, sampler, conversionService, transactionManager, Clock.fixed(NOW, ZoneOffset.UTC),
                meterRegistryProvider);
        lenient().when(networkRepository.findByCode("bitlabs")).thenReturn(Optional.of(network));
        lenient().when(adapterRegistry.get(NetworkAdapterType.BITLABS)).thenReturn(adapter);
        lenient().when(adapter.supportsMethod("GET")).thenReturn(true);
        lenient().when(adapter.redactedQuery(any(), any())).thenReturn(QUERY);
        lenient().when(adapter.verifySignature(any(), any(), eq("test-secret"))).thenReturn(true);
        lenient().when(eventLogger.log(any())).thenReturn(eventId);
        lenient().when(sampler.tryAcquire(network.getId())).thenReturn(true);
        lenient().when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        lenient().when(adapter.toResponse(any())).thenAnswer(inv -> PostbackResponses.of(inv.getArgument(0)));
    }

    @Test
    void handle_shouldReturnUnknownNetworkWithoutRow_whenNetworkMissing() {
        given(networkRepository.findByCode("nope")).willReturn(Optional.empty());

        PostbackResult result = service.handle(request("nope", "GET", ALLOWED_IP));

        assertThat(result.outcome()).isEqualTo(PostbackOutcome.UNKNOWN_NETWORK);
        assertThat(result.adapter()).isNull();
        assertThat(result.toResponse().getStatusCode().value()).isEqualTo(404);
        assertThat(result.toResponse().getBody()).isEqualTo("NOT_FOUND");
        verifyNoInteractions(eventLogger, conversionService);
        assertThat(rejected("unknown_network")).isEqualTo(1);
    }

    @Test
    void handle_shouldRejectWithSampledRowOnly_whenNetworkDisabled() {
        network.setPostbackMode(NetworkPostbackMode.DISABLED);

        PostbackResult result = service.handle(request("bitlabs", "GET", ALLOWED_IP));

        assertThat(result.outcome()).isEqualTo(PostbackOutcome.REJECTED_DISABLED);
        PostbackEventLogger.Entry entry = loggedEntry();
        assertThat(entry.sampled()).isTrue();
        assertThat(entry.status()).isEqualTo(PostbackProcessingStatus.REJECTED_DISABLED);
        assertThat(entry.signatureValid()).isNull();
        verify(adapter, never()).verifySignature(any(), any(), anyString());
        verifyNoInteractions(conversionService);
    }

    @Test
    void handle_shouldWriteNoRow_whenSamplerBudgetExhausted() {
        network.setPostbackMode(NetworkPostbackMode.DISABLED);
        given(sampler.tryAcquire(network.getId())).willReturn(false);

        assertThat(service.handle(request("bitlabs", "GET", "1.2.3.4")).outcome())
                .isEqualTo(PostbackOutcome.REJECTED_DISABLED);
        verify(eventLogger, never()).log(any());
        assertThat(rejected("disabled")).isEqualTo(1);
    }

    @Test
    void handle_shouldReturnInvalid_whenMethodNotSupported() {
        assertThat(service.handle(request("bitlabs", "POST", ALLOWED_IP)).outcome())
                .isEqualTo(PostbackOutcome.INVALID_REQUEST);
        PostbackEventLogger.Entry entry = loggedEntry();
        assertThat(entry.sampled()).isFalse();
        assertThat(entry.status()).isEqualTo(PostbackProcessingStatus.INVALID_REQUEST);
    }

    @Test
    void handle_shouldReturnConfigError_whenSecretMissing() {
        networksProperties.getSecrets().put("bitlabs", " ");

        PostbackResult result = service.handle(request("bitlabs", "GET", ALLOWED_IP));

        assertThat(result.outcome()).isEqualTo(PostbackOutcome.CONFIG_ERROR);
        assertThat(result.toResponse().getStatusCode().value()).isEqualTo(500);
        verify(adapter, never()).verifySignature(any(), any(), anyString());
    }

    @Test
    void handle_shouldWriteSampledRow_whenIpRejectedAndSignatureInvalid() {
        given(adapter.verifySignature(any(), any(), eq("test-secret"))).willReturn(false);

        assertThat(service.handle(request("bitlabs", "GET", "127.0.0.1")).outcome())
                .isEqualTo(PostbackOutcome.REJECTED_IP);
        PostbackEventLogger.Entry entry = loggedEntry();
        assertThat(entry.sampled()).isTrue();
        assertThat(entry.ipAllowed()).isFalse();
        assertThat(entry.signatureValid()).isFalse();
        assertThat(meterRegistry.counter(PostbackService.VALID_SIGNATURE_BAD_IP_METRIC).count()).isZero();
    }

    @Test
    void handle_shouldWriteFullRowAndAlert_whenIpRejectedButSignatureValid() {
        assertThat(service.handle(request("bitlabs", "GET", "127.0.0.1")).outcome())
                .isEqualTo(PostbackOutcome.REJECTED_IP);
        PostbackEventLogger.Entry entry = loggedEntry();
        assertThat(entry.sampled()).isFalse();
        assertThat(entry.signatureValid()).isTrue();
        assertThat(entry.status()).isEqualTo(PostbackProcessingStatus.REJECTED_IP);
        assertThat(meterRegistry.counter(PostbackService.VALID_SIGNATURE_BAD_IP_METRIC).count()).isEqualTo(1);
        verifyNoInteractions(conversionService);
    }

    @Test
    void handle_shouldRejectSignatureWithFullRow_whenAllowlistedSource() {
        given(adapter.verifySignature(any(), any(), eq("test-secret"))).willReturn(false);

        PostbackResult result = service.handle(request("bitlabs", "GET", ALLOWED_IP));

        assertThat(result.outcome()).isEqualTo(PostbackOutcome.REJECTED_SIGNATURE);
        assertThat(result.toResponse().getStatusCode().value()).isEqualTo(403);
        assertThat(loggedEntry().sampled()).isFalse();
    }

    @Test
    void handle_shouldRejectSignatureWithSampledRow_whenNoAllowlist() {
        network.setAllowedIps(new ArrayList<>());
        given(adapter.verifySignature(any(), any(), eq("test-secret"))).willReturn(false);

        assertThat(service.handle(request("bitlabs", "GET", "5.6.7.8")).outcome())
                .isEqualTo(PostbackOutcome.REJECTED_SIGNATURE);
        assertThat(loggedEntry().sampled()).isTrue();
    }

    @Test
    void handle_shouldReturnInvalid_whenParseFails() {
        given(adapter.parse(any(), any())).willThrow(new InvalidPostbackException("missing tx"));

        assertThat(service.handle(request("bitlabs", "GET", ALLOWED_IP)).outcome())
                .isEqualTo(PostbackOutcome.INVALID_REQUEST);
        verify(eventLogger).updateStatus(eventId, PostbackProcessingStatus.INVALID_REQUEST, "missing tx", null, null);
        verifyNoInteractions(conversionService);
    }

    @Test
    void handle_shouldReturnIgnoredAndNeedsReview_whenParsedKindSaysSo() {
        ParsedPostback ignore = parsed(PostbackEventKind.IGNORE, "zero payout");
        given(adapter.parse(any(), any())).willReturn(ignore);
        assertThat(service.handle(request("bitlabs", "GET", ALLOWED_IP)).outcome())
                .isEqualTo(PostbackOutcome.IGNORED);
        verify(eventLogger).updateStatus(eventId, PostbackProcessingStatus.IGNORED, "zero payout", ignore, null);

        ParsedPostback review = parsed(PostbackEventKind.NEEDS_REVIEW, "negative amount without ref");
        given(adapter.parse(any(), any())).willReturn(review);
        PostbackResult result = service.handle(request("bitlabs", "GET", ALLOWED_IP));
        assertThat(result.outcome()).isEqualTo(PostbackOutcome.NEEDS_REVIEW);
        assertThat(result.toResponse().getStatusCode().value()).isEqualTo(200);
        assertThat(meterRegistry.counter(PostbackService.NEEDS_REVIEW_METRIC).count()).isEqualTo(1);
        verifyNoInteractions(conversionService);
    }

    @Test
    void handle_shouldApplyAndMarkProcessed_whenCreditValid() {
        ParsedPostback credit = parsed(PostbackEventKind.CREDIT, null);
        UUID conversionId = UUID.randomUUID();
        given(adapter.parse(any(), any())).willReturn(credit);
        given(conversionService.apply(network, credit, eventId, NOW))
                .willReturn(new ApplyResult(PostbackOutcome.APPLIED, conversionId, null));

        PostbackResult result = service.handle(request("bitlabs", "GET", ALLOWED_IP));

        assertThat(result.outcome()).isEqualTo(PostbackOutcome.APPLIED);
        assertThat(result.adapter()).isSameAs(adapter);
        PostbackEventLogger.Entry entry = loggedEntry();
        assertThat(entry.status()).isEqualTo(PostbackProcessingStatus.RECEIVED);
        assertThat(entry.sampled()).isFalse();
        assertThat(entry.signatureValid()).isTrue();
        assertThat(entry.ipAllowed()).isTrue();
        assertThat(entry.redactedQuery()).isEqualTo(QUERY);
        assertThat(entry.receivedAt()).isEqualTo(NOW);
        verify(eventLogger).markProcessed(eventId, PostbackProcessingStatus.APPLIED, null, credit, conversionId);
        verify(eventLogger, never()).updateStatus(any(), any(), any(), any(), any());
    }

    @Test
    void handle_shouldStillProcess_whenNetworkInactive() {
        network.setActive(false);
        ParsedPostback credit = parsed(PostbackEventKind.CREDIT, null);
        given(adapter.parse(any(), any())).willReturn(credit);
        given(conversionService.apply(network, credit, eventId, NOW))
                .willReturn(new ApplyResult(PostbackOutcome.APPLIED, UUID.randomUUID(), null));

        assertThat(service.handle(request("bitlabs", "GET", ALLOWED_IP)).outcome())
                .isEqualTo(PostbackOutcome.APPLIED);
    }

    @Test
    void handle_shouldMapUniqueViolationOnEventKeyToDuplicate() {
        assertApplyFailure(uniqueViolation("uk_conversion_events_key"), PostbackOutcome.DUPLICATE);
    }

    @Test
    void handle_shouldMapUniqueViolationOnConversionTxnToDuplicate() {
        assertApplyFailure(uniqueViolation("uk_conversions_network_txn"), PostbackOutcome.DUPLICATE);
    }

    @Test
    void handle_shouldMapLedgerIdempotencyCollisionTo500() {
        assertApplyFailure(uniqueViolation("uk_points_transactions_idem"), PostbackOutcome.INTERNAL_ERROR);
        assertThat(meterRegistry.counter(PostbackService.IDEMPOTENCY_COLLISION_METRIC).count()).isEqualTo(1);
    }

    @Test
    void handle_shouldMapDuplicateLedgerTransactionTo500() {
        assertApplyFailure(new DuplicateLedgerTransactionException("dup"), PostbackOutcome.INTERNAL_ERROR);
        assertThat(meterRegistry.counter(PostbackService.IDEMPOTENCY_COLLISION_METRIC).count()).isEqualTo(1);
    }

    @Test
    void handle_shouldMapCheckViolationTo500WithIntegrityMetric() {
        assertApplyFailure(new DataIntegrityViolationException("check", psql("23514",
                "ck_points_accounts_balance_sign")), PostbackOutcome.INTERNAL_ERROR);
        assertThat(meterRegistry.counter(PostbackService.INTEGRITY_ERROR_METRIC).count()).isEqualTo(1);
    }

    @Test
    void handle_shouldMapLockTimeoutTo500() {
        assertApplyFailure(new CannotAcquireLockException("timeout", psql("55P03", null)),
                PostbackOutcome.INTERNAL_ERROR);
        assertThat(meterRegistry.counter(PostbackService.INTEGRITY_ERROR_METRIC).count()).isZero();
    }

    @Test
    void handle_shouldReturnInternalError_whenUnexpectedFailure() {
        assertApplyFailure(new IllegalStateException("boom"), PostbackOutcome.INTERNAL_ERROR);
    }

    private void assertApplyFailure(RuntimeException failure, PostbackOutcome expected) {
        ParsedPostback credit = parsed(PostbackEventKind.CREDIT, null);
        given(adapter.parse(any(), any())).willReturn(credit);
        given(conversionService.apply(network, credit, eventId, NOW)).willThrow(failure);

        PostbackResult result = service.handle(request("bitlabs", "GET", ALLOWED_IP));

        assertThat(result.outcome()).isEqualTo(expected);
        verify(eventLogger).updateStatus(eq(eventId), eq(expected.toProcessingStatus()), anyString(), eq(credit),
                isNull());
        verify(eventLogger, never()).markProcessed(any(), any(), any(), any(), any());
    }

    private PostbackEventLogger.Entry loggedEntry() {
        ArgumentCaptor<PostbackEventLogger.Entry> captor = ArgumentCaptor.forClass(PostbackEventLogger.Entry.class);
        verify(eventLogger).log(captor.capture());
        return captor.getValue();
    }

    private double rejected(String reason) {
        return meterRegistry.counter(PostbackService.REJECTED_METRIC, "reason", reason).count();
    }

    private static ParsedPostback parsed(PostbackEventKind kind, String reason) {
        return new ParsedPostback(kind, kind + ":t1", kind == PostbackEventKind.CREDIT ? "t1" : null, "u", null,
                new BigDecimal("1.0000"), "USD", null, null, null, null, reason);
    }

    private static PostbackRequest request(String code, String method, String ip) {
        return new PostbackRequest(code, method, "http://localhost/api/public/postback/" + code + "?" + QUERY, QUERY,
                ip, "agent");
    }

    private static DataIntegrityViolationException uniqueViolation(String constraint) {
        return new DataIntegrityViolationException("unique", psql("23505", constraint));
    }

    private static PSQLException psql(String sqlState, String constraint) {
        String fields = "SERROR\0C" + sqlState + "\0Mfailure\0" + (constraint == null ? "" : "n" + constraint + "\0");
        return new PSQLException(new ServerErrorMessage(fields));
    }
}
