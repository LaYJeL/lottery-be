package com.game.lottery.service.ledger;

import com.game.lottery.enums.LedgerReferenceType;
import com.game.lottery.enums.PointsTransactionType;
import com.game.lottery.exception.AccountRestrictedException;
import com.game.lottery.exception.DuplicateLedgerTransactionException;
import com.game.lottery.exception.InsufficientPointsException;
import com.game.lottery.exception.LedgerInvariantViolationException;
import com.game.lottery.service.ledger.PointsAccountService.UserAccounts;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LedgerServiceImplTest {

    private static final String KEY = "conv:test:c0:credit";

    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private PointsAccountService pointsAccountService;
    @Mock
    private ObjectProvider<MeterRegistry> meterRegistryProvider;

    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final UUID userId = UUID.randomUUID();
    private final UserAccounts ids = LedgerTestData.accounts();
    private final Map<UUID, Long> dbBalances = new LinkedHashMap<>();
    private LedgerServiceImpl ledgerService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        given(meterRegistryProvider.getIfAvailable(any(Supplier.class))).willReturn(meterRegistry);
        ledgerService = new LedgerServiceImpl(jdbcTemplate, pointsAccountService,
                Clock.fixed(Instant.parse("2026-12-02T20:00:00Z"), ZoneOffset.UTC), meterRegistryProvider);
        given(pointsAccountService.ensureUserAccounts(userId)).willReturn(ids);
        setDbBalances(1000, 500, 200, 0);
        stubLockQuery();
        given(jdbcTemplate.queryForList(LedgerServiceImpl.SELECT_IDEMPOTENCY_KEY, Integer.class, KEY))
                .willReturn(List.of());
        // UPDATE ... RETURNING balance: echo the new balance
        when(jdbcTemplate.queryForObject(eq(LedgerServiceImpl.UPDATE_BALANCE), eq(Long.class), any(), any()))
                .thenAnswer(invocation -> {
                    long delta = invocation.getArgument(2);
                    UUID id = invocation.getArgument(3);
                    return dbBalances.merge(id, delta, Long::sum);
                });
    }

    @Test
    void post_shouldPassLockedBalancesToBuilder() {
        AtomicReference<LockedBalances> seen = new AtomicReference<>();

        ledgerService.post(spec(), locked -> {
            seen.set(locked);
            return List.of(new LedgerLeg(SystemAccounts.ISSUANCE_ID, -10), new LedgerLeg(ids.pending(), 10));
        });

        // The values come from the FOR UPDATE query, debt as abs(USER_DEBT.balance)
        assertThat(seen.get()).isEqualTo(new LockedBalances(ids, 1000, 500, 200, 0));
    }

    @Test
    void post_shouldReportDebtAsPositive_whenDebtBalanceNegative() {
        setDbBalances(0, 0, 0, -300);
        AtomicReference<LockedBalances> seen = new AtomicReference<>();

        ledgerService.post(spec(), locked -> {
            seen.set(locked);
            return List.of();
        });

        assertThat(seen.get().debt()).isEqualTo(300);
    }

    @Test
    void post_shouldLockAllFourAccountsOrderedById() {
        ledgerService.post(spec(), locked -> List.of());

        assertThat(LedgerServiceImpl.LOCK_ACCOUNTS)
                .isEqualTo("SELECT id, type, balance FROM lottery.points_accounts WHERE user_id = ? ORDER BY id FOR UPDATE");
        verify(jdbcTemplate).query(eq(LedgerServiceImpl.LOCK_ACCOUNTS), any(RowCallbackHandler.class), eq(userId));
    }

    @Test
    void post_shouldWriteNothing_whenBuilderThrows() {
        assertThatThrownBy(() -> ledgerService.post(spec(), locked -> {
            throw new AccountRestrictedException("debt");
        })).isInstanceOf(AccountRestrictedException.class);

        verifyNothingWritten();
    }

    @Test
    void post_shouldReturnEmpty_whenBuilderReturnsNoLegs() {
        assertThat(ledgerService.post(spec(), locked -> List.of())).isEmpty();
        verifyNothingWritten();
    }

    @Test
    void post_shouldRejectSingleLeg() {
        assertThatThrownBy(() -> ledgerService.post(spec(), locked -> List.of(new LedgerLeg(ids.pending(), 10))))
                .isInstanceOf(LedgerInvariantViolationException.class);
        verifyNothingWritten();
    }

    @Test
    void post_shouldRejectUnbalancedLegs() {
        assertThatThrownBy(() -> ledgerService.post(spec(), locked -> List.of(
                new LedgerLeg(SystemAccounts.ISSUANCE_ID, -10), new LedgerLeg(ids.pending(), 11))))
                .isInstanceOf(LedgerInvariantViolationException.class);
        verifyNothingWritten();
    }

    @Test
    void post_shouldRejectLegOnAnotherUsersAccount() {
        UUID foreign = UUID.randomUUID();

        assertThatThrownBy(() -> ledgerService.post(spec(), locked -> List.of(
                new LedgerLeg(foreign, -10), new LedgerLeg(ids.pending(), 10))))
                .isInstanceOf(LedgerInvariantViolationException.class);
        verifyNothingWritten();
    }

    @Test
    void post_shouldMergeSameAccountLegsAndDropZeroLegs() {
        ledgerService.post(spec(), locked -> List.of(
                new LedgerLeg(SystemAccounts.ISSUANCE_ID, -10),
                new LedgerLeg(ids.pending(), 4),
                new LedgerLeg(ids.pending(), 6),
                new LedgerLeg(ids.available(), 0),
                new LedgerLeg(ids.reserved(), 5),
                new LedgerLeg(ids.reserved(), -5)));

        List<Object[]> entries = capturedEntries();
        assertThat(entries).hasSize(2);
        assertThat(entries).anySatisfy(e -> {
            assertThat(e[2]).isEqualTo(ids.pending());
            assertThat(e[3]).isEqualTo(10L);
        });
        assertThat(entries).anySatisfy(e -> assertThat(e[2]).isEqualTo(SystemAccounts.ISSUANCE_ID));
    }

    @Test
    void post_shouldThrowInsufficientPoints_whenAvailableWouldGoNegative() {
        assertThatThrownBy(() -> ledgerService.post(spec(), locked -> List.of(
                new LedgerLeg(ids.available(), -501), new LedgerLeg(ids.reserved(), 501))))
                .isInstanceOf(InsufficientPointsException.class);
        verifyNothingWritten();
    }

    @Test
    void post_shouldThrowInsufficientPoints_whenDebtWouldBecomePositive() {
        assertThatThrownBy(() -> ledgerService.post(spec(), locked -> List.of(
                new LedgerLeg(ids.debt(), 1), new LedgerLeg(ids.pending(), -1))))
                .isInstanceOf(InsufficientPointsException.class);
    }

    @Test
    void post_shouldTakeBalanceAfterFromReturning_andLeaveSystemLegsNull() {
        Optional<UUID> txn = ledgerService.post(spec(), locked -> List.of(
                new LedgerLeg(SystemAccounts.ISSUANCE_ID, -10), new LedgerLeg(ids.pending(), 10)));

        assertThat(txn).isPresent();
        verify(jdbcTemplate).update(eq(LedgerServiceImpl.INSERT_TRANSACTION), eq(txn.get()),
                eq(PointsTransactionType.CONVERSION_PENDING_CREDIT.name()), eq(LedgerReferenceType.CONVERSION.name()),
                any(), eq(KEY), eq("Offer title"), any(), isNull());
        List<Object[]> entries = capturedEntries();
        Object[] userEntry = entries.stream().filter(e -> ids.pending().equals(e[2])).findFirst().orElseThrow();
        Object[] systemEntry = entries.stream().filter(e -> SystemAccounts.ISSUANCE_ID.equals(e[2])).findFirst()
                .orElseThrow();
        assertThat(userEntry[1]).isEqualTo(txn.get());
        assertThat(userEntry[4]).isEqualTo(1010L);
        assertThat(systemEntry[4]).isNull();
        // System accounts are never updated
        verify(jdbcTemplate, never()).queryForObject(eq(LedgerServiceImpl.UPDATE_BALANCE), eq(Long.class), any(),
                eq(SystemAccounts.ISSUANCE_ID));
    }

    @Test
    void post_shouldThrowDuplicate_whenIdempotencyKeyAlreadyPosted() {
        given(jdbcTemplate.queryForList(LedgerServiceImpl.SELECT_IDEMPOTENCY_KEY, Integer.class, KEY))
                .willReturn(List.of(1));

        assertThatThrownBy(() -> ledgerService.post(spec(), locked -> List.of(
                new LedgerLeg(SystemAccounts.ISSUANCE_ID, -10), new LedgerLeg(ids.pending(), 10))))
                .isInstanceOf(DuplicateLedgerTransactionException.class);

        verifyNothingWritten();
        assertThat(meterRegistry.counter(LedgerServiceImpl.IDEMPOTENCY_COLLISION_METRIC).count()).isEqualTo(1.0);
    }

    @Test
    void post_shouldRefuse_whenDebtWouldCoexistWithAvailablePoints() {
        setDbBalances(700, 0, 0, -300);

        // A buggy release that ignores the debt-settlement rule
        assertThatThrownBy(() -> ledgerService.post(spec(), locked -> List.of(
                new LedgerLeg(ids.pending(), -700), new LedgerLeg(ids.available(), 700))))
                .isInstanceOf(LedgerInvariantViolationException.class);
    }

    private PostingSpec spec() {
        return new PostingSpec(userId, PointsTransactionType.CONVERSION_PENDING_CREDIT,
                LedgerReferenceType.CONVERSION, UUID.randomUUID(), KEY, "Offer title", null);
    }

    private void setDbBalances(long pending, long available, long reserved, long debtBalance) {
        dbBalances.clear();
        dbBalances.put(ids.pending(), pending);
        dbBalances.put(ids.available(), available);
        dbBalances.put(ids.reserved(), reserved);
        dbBalances.put(ids.debt(), debtBalance);
    }

    private void stubLockQuery() throws Exception {
        Map<UUID, String> types = Map.of(ids.pending(), "USER_PENDING", ids.available(), "USER_AVAILABLE",
                ids.reserved(), "USER_REDEEM_RESERVED", ids.debt(), "USER_DEBT");
        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            List<UUID> ordered = new ArrayList<>(types.keySet());
            ordered.sort(Comparator.naturalOrder());
            for (UUID id : ordered) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getObject("id", UUID.class)).thenReturn(id);
                when(rs.getString("type")).thenReturn(types.get(id));
                when(rs.getLong("balance")).thenReturn(dbBalances.get(id));
                handler.processRow(rs);
            }
            return null;
        }).when(jdbcTemplate).query(eq(LedgerServiceImpl.LOCK_ACCOUNTS), any(RowCallbackHandler.class), eq(userId));
    }

    private void verifyNothingWritten() {
        verify(jdbcTemplate, never()).queryForObject(eq(LedgerServiceImpl.UPDATE_BALANCE), eq(Long.class), any(),
                any());
        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
    }

    /** Args of every INSERT_ENTRY call: id, transactionId, accountId, amount, balanceAfter, createdAt. */
    private List<Object[]> capturedEntries() {
        ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
        verify(jdbcTemplate, org.mockito.Mockito.atLeastOnce()).update(eq(LedgerServiceImpl.INSERT_ENTRY),
                args.capture(), args.capture(), args.capture(), args.capture(), args.capture(), args.capture());
        List<Object> all = args.getAllValues();
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < all.size(); i += 6) {
            rows.add(all.subList(i, i + 6).toArray());
        }
        return rows;
    }
}
