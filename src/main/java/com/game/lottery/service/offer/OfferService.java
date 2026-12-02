package com.game.lottery.service.offer;

import com.game.lottery.dto.offer.OfferDto;
import com.game.lottery.mapper.OfferMapper;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Offer;
import com.game.lottery.model.UserProfile;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.repository.OfferRepository;
import com.game.lottery.repository.UserProfileRepository;
import com.game.lottery.util.CountryCodes;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Offers visible to a user (spec 9.2): active offers of active networks, filtered by the profile country (a display
 * hint only; users can edit it). Fixed order {@code sort_order ASC, created_at DESC}; the client sort is ignored.
 */
@Service
@RequiredArgsConstructor
public class OfferService {

    private final OfferRepository offerRepository;
    private final AdvertiserNetworkRepository networkRepository;
    private final UserProfileRepository userProfileRepository;
    private final OfferMapper offerMapper;

    @Transactional(readOnly = true)
    public Page<OfferDto> listVisible(UUID userId, Pageable pageable) {
        String country = profileCountry(userId);
        Page<Offer> offers = offerRepository.findVisible(country,
                PageRequest.of(pageable.getPageNumber(), pageable.getPageSize()));
        // Batch-load the page's networks once instead of initializing each lazy association (no N+1)
        Set<UUID> networkIds = offers.getContent().stream().map(offer -> offer.getNetwork().getId())
                .collect(Collectors.toSet());
        Map<UUID, String> networkCodes = networkRepository.findAllById(networkIds).stream()
                .collect(Collectors.toMap(AdvertiserNetwork::getId, AdvertiserNetwork::getCode));
        return offers.map(offer -> offerMapper.toDto(offer, networkCodes.get(offer.getNetwork().getId())));
    }

    /** The user's profile country if it is an ISO alpha-2 code, else {@code null}. */
    String profileCountry(UUID userId) {
        return userProfileRepository.findById(userId).map(UserProfile::getCountry).map(CountryCodes::isoOrNull)
                .orElse(null);
    }
}
