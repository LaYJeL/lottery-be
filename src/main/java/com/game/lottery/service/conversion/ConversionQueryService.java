package com.game.lottery.service.conversion;

import com.game.lottery.dto.admin.AdminConversionDto;
import com.game.lottery.dto.admin.PostbackEventDto;
import com.game.lottery.dto.points.ConversionDto;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.PostbackProcessingStatus;
import com.game.lottery.mapper.ConversionMapper;
import com.game.lottery.mapper.PostbackEventMapper;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.repository.PostbackEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Set;
import java.util.UUID;

/** Read side of conversions and the raw postback log (spec 9.2). Sorts must already be whitelisted. */
@Service
@RequiredArgsConstructor
public class ConversionQueryService {

    /** Sort whitelist of the user and admin conversion lists. */
    public static final Set<String> CONVERSION_SORT_WHITELIST = Set.of("createdAt");
    /** Sort whitelist of the admin postback list. */
    public static final Set<String> POSTBACK_SORT_WHITELIST = Set.of("receivedAt");
    private static final Sort DEFAULT_CONVERSION_SORT = Sort.by(Sort.Direction.DESC, "createdAt");
    private static final Sort DEFAULT_POSTBACK_SORT = Sort.by(Sort.Direction.DESC, "receivedAt");
    private static final Sort TIE_BREAKER = Sort.by(Sort.Direction.ASC, "id");

    private final ConversionRepository conversionRepository;
    private final PostbackEventRepository postbackEventRepository;
    private final ConversionMapper conversionMapper;
    private final PostbackEventMapper postbackEventMapper;

    /** The caller's conversions, default {@code createdAt,desc}. */
    @Transactional(readOnly = true)
    public Page<ConversionDto> getUserConversions(UUID userId, Pageable pageable) {
        return conversionRepository.findUserConversions(userId, withSort(pageable, DEFAULT_CONVERSION_SORT))
                .map(conversionMapper::toDto);
    }

    /** Admin list; {@code needsReview = true} ⇒ {@code status = UNDER_REVIEW OR review_required}. */
    @Transactional(readOnly = true)
    public Page<AdminConversionDto> searchForAdmin(ConversionStatus status, UUID userId, UUID networkId,
            boolean needsReview, Pageable pageable) {
        return conversionRepository.searchForAdmin(status, userId, networkId, needsReview,
                ConversionStatus.UNDER_REVIEW, withSort(pageable, DEFAULT_CONVERSION_SORT))
                .map(conversionMapper::toAdminDto);
    }

    /** Admin raw postback log, default {@code receivedAt,desc}. */
    @Transactional(readOnly = true)
    public Page<PostbackEventDto> searchPostbacks(PostbackProcessingStatus status, String networkCode,
            Pageable pageable) {
        String code = StringUtils.hasText(networkCode) ? networkCode.trim() : null;
        return postbackEventRepository.search(status, code, withSort(pageable, DEFAULT_POSTBACK_SORT))
                .map(postbackEventMapper::toDto);
    }

    private static Pageable withSort(Pageable pageable, Sort defaultSort) {
        Sort sort = pageable.getSort().isSorted() ? pageable.getSort() : defaultSort;
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort.and(TIE_BREAKER));
    }
}
