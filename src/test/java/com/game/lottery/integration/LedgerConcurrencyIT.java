package com.game.lottery.integration;

import com.game.lottery.dto.points.PointsBalanceDto;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Conversion;
import com.game.lottery.model.RedemptionOption;
import com.game.lottery.model.RedemptionRequest;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.repository.RedemptionOptionRepository;
import com.game.lottery.repository.RedemptionRequestRepository;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.ledger.ConversionLedgerOps;
import com.game.lottery.service.ledger.ConversionLedgerOps.ClawbackResult;
import com.game.lottery.service.ledger.PointsQueryService;
import com.game.lottery.service.ledger.RedemptionLedgerOps;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec 12.3: a user owes 300 points; a hold release (L2) and a redemption reject (L8) run concurrently. Both settle
 * debt from the <em>locked</em> balances, so the debt is settled exactly once whichever runs first
 * (lock-then-compute): final DEBT 0, AVAILABLE 700, integrity clean (asserted by the base class).
 */
class LedgerConcurrencyIT extends IntegrationTestBase {

    private static final long FIRST_REWARD = 400;
    private static final long REDEMPTION_COST = 300;
    private static final long SECOND_REWARD = 700;
    private static final long TIMEOUT_SECONDS = 20;

    @Autowired
    private UserProvisioningService userProvisioningService;
    @Autowired
    private AdvertiserNetworkRepository networkRepository;
    @Autowired
    private ConversionRepository conversionRepository;
    @Autowired
    private RedemptionOptionRepository optionRepository;
    @Autowired
    private RedemptionRequestRepository redemptionRepository;
    @Autowired
    private ConversionLedgerOps conversionLedgerOps;
    @Autowired
    private RedemptionLedgerOps redemptionLedgerOps;
    @Autowired
    private PointsQueryService pointsQueryService;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private TransactionTemplate tx;
    private ExecutorService executor;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        executor = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    @RepeatedTest(5)
    void releaseAndRedemptionReject_shouldSettleDebtOnce_whenRunConcurrently() throws Exception {
        UUID userId = newUser();
        UUID adminId = UUID.randomUUID();
        UUID redemptionId = createUserWithDebt(userId, adminId);
        UUID secondConversionId = createPendingConversion(userId, SECOND_REWARD);
        assertThat(pointsQueryService.getBalance(userId))
                .isEqualTo(new PointsBalanceDto(SECOND_REWARD, 0, REDEMPTION_COST, 300, 5000));

        CyclicBarrier start = new CyclicBarrier(2);
        Future<?> release = executor.submit(() -> {
            await(start);
            tx.executeWithoutResult(status -> {
                Conversion conversion = conversionRepository.findByIdForUpdate(secondConversionId).orElseThrow();
                conversionLedgerOps.postRelease(conversion, "Hold released", null);
                conversion.setStatus(ConversionStatus.APPROVED);
                conversion.setApprovedAt(clock.instant());
            });
        });
        Future<?> reject = executor.submit(() -> {
            await(start);
            tx.executeWithoutResult(status -> {
                RedemptionRequest redemption = redemptionRepository.findByIdForUpdate(redemptionId).orElseThrow();
                redemption.setSettleTxnId(redemptionLedgerOps.release(redemption, "Redemption rejected", adminId));
                redemption.setStatus(RedemptionStatus.REJECTED);
                redemption.setRejectionReason("concurrency IT");
                redemption.setDecidedBy(adminId);
                redemption.setDecidedAt(clock.instant());
            });
        });
        release.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        reject.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        PointsBalanceDto balance = pointsQueryService.getBalance(userId);
        assertThat(balance.debt()).isZero();
        assertThat(balance.available()).isEqualTo(SECOND_REWARD + REDEMPTION_COST - 300);
        assertThat(balance.reserved()).isZero();
        assertThat(balance.pending()).isZero();
    }

    /**
     * C1 (400) credited and released, a 300-point redemption reserved, then C1 clawed back: AVAILABLE 0, DEBT 300,
     * RESERVED 300. Returns the redemption id.
     */
    private UUID createUserWithDebt(UUID userId, UUID adminId) {
        UUID firstConversionId = createPendingConversion(userId, FIRST_REWARD);
        tx.executeWithoutResult(status -> {
            Conversion conversion = conversionRepository.findByIdForUpdate(firstConversionId).orElseThrow();
            conversionLedgerOps.postRelease(conversion, "Hold released", null);
            conversion.setStatus(ConversionStatus.APPROVED);
            conversion.setApprovedAt(clock.instant());
        });

        UUID redemptionId = tx.execute(status -> {
            RedemptionOption option = optionRepository.save(RedemptionOption.builder()
                    .code("LEDGER_IT_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase())
                    .title("Ledger IT voucher")
                    .pointsCost(REDEMPTION_COST)
                    .faceValue(new BigDecimal("0.25"))
                    .faceCurrency("USD")
                    .build());
            RedemptionRequest redemption = redemptionRepository.save(RedemptionRequest.builder()
                    .userId(userId)
                    .option(option)
                    .pointsCost(REDEMPTION_COST)
                    .faceValue(option.getFaceValue())
                    .faceCurrency(option.getFaceCurrency())
                    .status(RedemptionStatus.PENDING)
                    .build());
            redemption.setReserveTxnId(redemptionLedgerOps.reserve(redemption, "Redemption requested"));
            return redemption.getId();
        });

        tx.executeWithoutResult(status -> {
            Conversion conversion = conversionRepository.findByIdForUpdate(firstConversionId).orElseThrow();
            ClawbackResult clawback = conversionLedgerOps.postClawback(conversion, "Reversed by network", adminId);
            assertThat(clawback.clawbackPoints()).isEqualTo(FIRST_REWARD - REDEMPTION_COST);
            assertThat(clawback.debtPoints()).isEqualTo(300);
            conversion.setStatus(ConversionStatus.REVERSED);
            conversion.setReversedAt(clock.instant());
            conversion.setReversalReason("concurrency IT");
            conversion.setClawbackPoints(clawback.clawbackPoints());
            conversion.setDebtPoints(clawback.debtPoints());
        });
        return redemptionId;
    }

    private UUID createPendingConversion(UUID userId, long rewardPoints) {
        return tx.execute(status -> {
            AdvertiserNetwork network = networkRepository.findByCode("bitlabs").orElseThrow();
            Conversion conversion = conversionRepository.save(Conversion.builder()
                    .network(network)
                    .userId(userId)
                    .externalTxnId("ledger-it-" + UUID.randomUUID())
                    .payoutAmount(new BigDecimal("1.0000"))
                    .payoutCurrency("USD")
                    .marginApplied(new BigDecimal("0.3000"))
                    .rewardPoints(rewardPoints)
                    .status(ConversionStatus.PENDING)
                    .holdUntil(clock.instant().plus(Duration.ofDays(30)))
                    .build());
            conversionLedgerOps.postPendingCredit(conversion, "Offer reward", null);
            return conversion.getId();
        });
    }

    private UUID newUser() {
        UUID id = UUID.randomUUID();
        return userProvisioningService.ensureUserExists(Jwt.withTokenValue("token").header("alg", "none")
                .subject(id.toString()).claim("email", id + "@ledger-it.test").build());
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
