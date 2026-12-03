package com.game.lottery.mapper;

import com.game.lottery.dto.points.LedgerEntryDto;
import com.game.lottery.enums.PointsAccountType;
import com.game.lottery.model.PointsLedgerEntry;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;

/**
 * Maps ledger entries for the user API (spec 6.7): account type {@code USER_X → X}; DEBT entries are sign-mapped so
 * that a positive amount means the debt increased and {@code balanceAfter} is the positive amount owed.
 */
@Mapper(componentModel = "spring")
public interface LedgerEntryMapper {

    String USER_ACCOUNT_PREFIX = "USER_";

    @Mapping(target = "transactionId", source = "transaction.id")
    @Mapping(target = "transactionType", source = "transaction.type")
    @Mapping(target = "accountType", source = "account.type", qualifiedByName = "apiAccountType")
    @Mapping(target = "amount", source = "entry", qualifiedByName = "apiAmount")
    @Mapping(target = "balanceAfter", source = "entry", qualifiedByName = "apiBalanceAfter")
    @Mapping(target = "referenceType", source = "transaction.referenceType")
    @Mapping(target = "referenceId", source = "transaction.referenceId")
    @Mapping(target = "description", source = "transaction.description")
    LedgerEntryDto toDto(PointsLedgerEntry entry);

    @Named("apiAccountType")
    default String apiAccountType(PointsAccountType type) {
        if (type == null) {
            return null;
        }
        String name = type.name();
        return name.startsWith(USER_ACCOUNT_PREFIX) ? name.substring(USER_ACCOUNT_PREFIX.length()) : name;
    }

    @Named("apiAmount")
    default long apiAmount(PointsLedgerEntry entry) {
        return isDebt(entry) ? -entry.getAmount() : entry.getAmount();
    }

    @Named("apiBalanceAfter")
    default Long apiBalanceAfter(PointsLedgerEntry entry) {
        Long balanceAfter = entry.getBalanceAfter();
        if (balanceAfter == null) {
            return null;
        }
        return isDebt(entry) ? Math.abs(balanceAfter) : balanceAfter;
    }

    private static boolean isDebt(PointsLedgerEntry entry) {
        return entry.getAccount() != null && entry.getAccount().getType() == PointsAccountType.USER_DEBT;
    }
}
