package com.game.lottery.service.ledger;

import com.game.lottery.config.RedemptionProperties;
import com.game.lottery.dto.points.LedgerEntryDto;
import com.game.lottery.dto.points.PointsBalanceDto;
import com.game.lottery.enums.PointsAccountType;
import com.game.lottery.mapper.LedgerEntryMapper;
import com.game.lottery.model.PointsAccount;
import com.game.lottery.repository.PointsAccountRepository;
import com.game.lottery.repository.PointsLedgerEntryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/** Read side of the points ledger for the user API (spec 6.7). No locks; missing accounts read as 0. */
@Service
@RequiredArgsConstructor
public class PointsQueryService {

    /** Sort properties the ledger endpoint accepts (spec 9.2). */
    public static final String LEDGER_SORT_PROPERTY = "createdAt";
    private static final Sort DEFAULT_LEDGER_SORT = Sort.by(Sort.Direction.DESC, LEDGER_SORT_PROPERTY);
    /** Stable order for entries of the same transaction (same timestamp). */
    private static final Sort TIE_BREAKER = Sort.by(Sort.Direction.ASC, "id");

    private final PointsAccountRepository pointsAccountRepository;
    private final PointsLedgerEntryRepository pointsLedgerEntryRepository;
    private final LedgerEntryMapper ledgerEntryMapper;
    private final RedemptionProperties redemptionProperties;

    @Transactional(readOnly = true)
    public PointsBalanceDto getBalance(UUID userId) {
        Map<PointsAccountType, Long> balances = new EnumMap<>(PointsAccountType.class);
        for (PointsAccount account : pointsAccountRepository.findByUserId(userId)) {
            balances.put(account.getType(), account.getBalance());
        }
        return new PointsBalanceDto(
                balances.getOrDefault(PointsAccountType.USER_PENDING, 0L),
                balances.getOrDefault(PointsAccountType.USER_AVAILABLE, 0L),
                balances.getOrDefault(PointsAccountType.USER_REDEEM_RESERVED, 0L),
                Math.abs(balances.getOrDefault(PointsAccountType.USER_DEBT, 0L)),
                redemptionProperties.getMinPoints());
    }

    /** Entries on the user's own accounts; the sort must already be whitelisted (default {@code createdAt,desc}). */
    @Transactional(readOnly = true)
    public Page<LedgerEntryDto> getLedger(UUID userId, Pageable pageable) {
        Sort sort = pageable.getSort().isSorted() ? pageable.getSort() : DEFAULT_LEDGER_SORT;
        Pageable effective = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort.and(TIE_BREAKER));
        return pointsLedgerEntryRepository.findUserEntries(userId, effective).map(ledgerEntryMapper::toDto);
    }
}
