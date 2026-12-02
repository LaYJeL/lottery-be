package com.game.lottery.util;

import com.game.lottery.exception.InvalidParameterException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.Set;

/**
 * Validates client-supplied sort properties against a per-endpoint whitelist (spec 9.1). JPQL {@code @Query} methods
 * would otherwise fail with a 500, and native queries would put the raw property into SQL.
 */
public final class SortWhitelist {

    private SortWhitelist() {
    }

    /** Throws {@link InvalidParameterException} (400 INVALID_PARAMETER) for any property not in {@code allowed}. */
    public static void validate(Pageable pageable, Set<String> allowed) {
        if (pageable == null || pageable.getSort().isUnsorted()) {
            return;
        }
        for (Sort.Order order : pageable.getSort()) {
            if (!allowed.contains(order.getProperty())) {
                throw new InvalidParameterException("Sorting by '" + order.getProperty() + "' is not supported");
            }
        }
    }
}
