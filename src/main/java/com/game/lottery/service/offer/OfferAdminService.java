package com.game.lottery.service.offer;

import com.game.lottery.dto.admin.AdminOfferDto;
import com.game.lottery.dto.admin.CreateOfferRequest;
import com.game.lottery.dto.admin.UpdateOfferRequest;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.exception.CurrencyNotConfiguredException;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.NetworkNotFoundException;
import com.game.lottery.exception.NetworkNotSupportedException;
import com.game.lottery.exception.OfferAlreadyExistsException;
import com.game.lottery.exception.OfferNotFoundException;
import com.game.lottery.mapper.OfferMapper;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Offer;
import com.game.lottery.persistence.PgErrors;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.repository.OfferRepository;
import com.game.lottery.service.audit.AdminAuditService;
import com.game.lottery.service.ledger.RewardCalculator;
import com.game.lottery.util.CountryCodes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Admin CRUD of direct affiliate offers (spec 9.2). Offers exist only for GENERIC networks. The reward may not exceed
 * what the network's margin allows for the payout ({@code maxRewardPoints}). Every create/update is audited.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OfferAdminService {

    /** Sort properties of the admin list (spec 9.2). */
    public static final Set<String> SORT_WHITELIST = Set.of("createdAt", "sortOrder");
    static final String ENTITY_TYPE = "OFFER";
    static final int PAYOUT_SCALE = 4;
    static final int MAX_PAYOUT_INTEGER_DIGITS = 15;
    static final int MAX_EXTERNAL_ID_LENGTH = 128;
    static final int MAX_TITLE_LENGTH = 255;
    static final int MAX_IMAGE_URL_LENGTH = 500;
    static final int MAX_TRACKING_URL_LENGTH = 2048;
    static final int MAX_CONVERSIONS_PER_CLICK = 100;
    static final String HTTPS = "https://";
    private static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.DESC, "createdAt");
    private static final String CONSTRAINT_NETWORK_EXTERNAL = "uk_offers_network_external";

    private final OfferRepository offerRepository;
    private final AdvertiserNetworkRepository networkRepository;
    private final RewardCalculator rewardCalculator;
    private final OfferMapper offerMapper;
    private final AdminAuditService adminAuditService;

    /** Offers of one network (or all), sort already whitelisted; default {@code createdAt,desc}. */
    @Transactional(readOnly = true)
    public Page<AdminOfferDto> list(UUID networkId, Pageable pageable) {
        Sort sort = pageable.getSort().isSorted() ? pageable.getSort() : DEFAULT_SORT;
        Pageable effective = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                sort.and(Sort.by(Sort.Direction.ASC, "id")));
        Page<Offer> offers = networkId == null ? offerRepository.findAllWithNetwork(effective)
                : offerRepository.findByNetworkId(networkId, effective);
        return offers.map(offer -> offerMapper.toAdminDto(offer, maxRewardPointsOrZero(offer)));
    }

    @Transactional
    public AdminOfferDto create(CreateOfferRequest request) {
        AdvertiserNetwork network = networkRepository.findById(request.networkId())
                .orElseThrow(() -> new NetworkNotFoundException("Network not found: " + request.networkId()));
        if (network.getAdapterType() != NetworkAdapterType.GENERIC) {
            throw new NetworkNotSupportedException("Offers can only be created for GENERIC networks");
        }
        String externalId = request.externalId() == null ? "" : request.externalId().trim();
        if (externalId.isEmpty() || externalId.length() > MAX_EXTERNAL_ID_LENGTH) {
            throw new InvalidRequestException("externalId must be 1-" + MAX_EXTERNAL_ID_LENGTH + " characters");
        }
        Settings settings = validate(network, request.title(), request.description(), request.imageUrl(),
                request.trackingUrlTemplate(), request.payout(), request.rewardPoints(),
                request.maxConversionsPerClick(), request.maxConversionsPerUser(), request.countryCodes(),
                request.active(), request.sortOrder());
        if (offerRepository.existsByNetworkIdAndExternalId(network.getId(), externalId)) {
            throw new OfferAlreadyExistsException("An offer with externalId '" + externalId
                    + "' already exists for this network");
        }

        Offer offer = Offer.builder().network(network).externalId(externalId).build();
        settings.applyTo(offer);
        offer = saveAndFlush(offer);

        adminAuditService.record(AdminAuditAction.OFFER_CREATE, ENTITY_TYPE, offer.getId(), null,
                OfferAuditSnapshot.of(offer), null);
        log.info("Offer created offerId={} networkId={} rewardPoints={}", offer.getId(), network.getId(),
                offer.getRewardPoints());
        return offerMapper.toAdminDto(offer, settings.maxRewardPoints());
    }

    @Transactional
    public AdminOfferDto update(UUID id, UpdateOfferRequest request) {
        Offer offer = offerRepository.findWithNetworkById(id)
                .orElseThrow(() -> new OfferNotFoundException("Offer not found: " + id));
        Settings settings = validate(offer.getNetwork(), request.title(), request.description(), request.imageUrl(),
                request.trackingUrlTemplate(), request.payout(), request.rewardPoints(),
                request.maxConversionsPerClick(), request.maxConversionsPerUser(), request.countryCodes(),
                request.active(), request.sortOrder());

        OfferAuditSnapshot before = OfferAuditSnapshot.of(offer);
        settings.applyTo(offer);
        offer = saveAndFlush(offer);

        adminAuditService.record(AdminAuditAction.OFFER_UPDATE, ENTITY_TYPE, offer.getId(), before,
                OfferAuditSnapshot.of(offer), null);
        log.info("Offer updated offerId={} rewardPoints={} active={}", offer.getId(), offer.getRewardPoints(),
                offer.isActive());
        return offerMapper.toAdminDto(offer, settings.maxRewardPoints());
    }

    private Settings validate(AdvertiserNetwork network, String rawTitle, String rawDescription, String rawImageUrl,
            String rawTrackingUrl, BigDecimal rawPayout, Long rewardPoints, Integer rawMaxPerClick,
            Integer maxPerUser, List<String> rawCountryCodes, Boolean active, Integer sortOrder) {
        String title = rawTitle == null ? "" : rawTitle.trim();
        if (title.isEmpty() || title.length() > MAX_TITLE_LENGTH) {
            throw new InvalidRequestException("title must be 1-" + MAX_TITLE_LENGTH + " characters");
        }
        String description = StringUtils.hasText(rawDescription) ? rawDescription : null;
        String imageUrl = StringUtils.hasText(rawImageUrl) ? rawImageUrl.trim() : null;
        if (imageUrl != null && (!imageUrl.startsWith(HTTPS) || imageUrl.length() > MAX_IMAGE_URL_LENGTH)) {
            throw new InvalidRequestException("imageUrl must start with https:// and be at most "
                    + MAX_IMAGE_URL_LENGTH + " characters");
        }
        String trackingUrl = rawTrackingUrl == null ? "" : rawTrackingUrl.trim();
        if (!trackingUrl.startsWith(HTTPS) || !trackingUrl.contains(TrackingUrlBuilder.CLICK_ID_PLACEHOLDER)
                || trackingUrl.length() > MAX_TRACKING_URL_LENGTH) {
            throw new InvalidRequestException("trackingUrlTemplate must start with https://, contain {click_id} and"
                    + " be at most " + MAX_TRACKING_URL_LENGTH + " characters");
        }
        if (rawPayout == null) {
            throw new InvalidRequestException("payout is required");
        }
        BigDecimal payout = rawPayout.setScale(PAYOUT_SCALE, RoundingMode.HALF_UP);
        if (payout.signum() <= 0 || payout.precision() - payout.scale() > MAX_PAYOUT_INTEGER_DIGITS) {
            throw new InvalidRequestException("payout must be > 0 and fit DECIMAL(19,4)");
        }
        long maxRewardPoints;
        try {
            maxRewardPoints = rewardCalculator.rewardPoints(payout, network.getPayoutCurrency(),
                    network.getPlatformMargin());
        } catch (ArithmeticException ex) {
            // payout × points rate does not fit a long (only with a very large configured rate)
            throw new InvalidRequestException("payout is too large for the configured points rate of "
                    + network.getPayoutCurrency());
        }
        if (rewardPoints == null || rewardPoints < 1 || rewardPoints > maxRewardPoints) {
            throw new InvalidRequestException("rewardPoints must be between 1 and " + maxRewardPoints
                    + " (payout after the network margin)");
        }
        int maxPerClick = Objects.requireNonNullElse(rawMaxPerClick, 1);
        if (maxPerClick < 1 || maxPerClick > MAX_CONVERSIONS_PER_CLICK) {
            throw new InvalidRequestException("maxConversionsPerClick must be between 1 and "
                    + MAX_CONVERSIONS_PER_CLICK);
        }
        if (maxPerUser != null && maxPerUser < 1) {
            throw new InvalidRequestException("maxConversionsPerUser must be null (unlimited) or >= 1");
        }
        Set<String> countryCodes = new LinkedHashSet<>();
        if (rawCountryCodes != null) {
            for (String code : rawCountryCodes) {
                if (!CountryCodes.isIsoAlpha2(code)) {
                    throw new InvalidRequestException("countryCodes must be ISO-3166 alpha-2 codes: '" + code + "'");
                }
                countryCodes.add(code);
            }
        }
        return new Settings(title, description, imageUrl, trackingUrl, payout, rewardPoints, maxRewardPoints,
                maxPerClick, maxPerUser, List.copyOf(countryCodes), active == null || active,
                Objects.requireNonNullElse(sortOrder, 0));
    }

    /**
     * The list must not fail when a network's currency was removed from the config later, or its rate was raised so
     * far that the payout no longer converts to a long; 0 is shown instead.
     */
    private long maxRewardPointsOrZero(Offer offer) {
        try {
            return rewardCalculator.rewardPoints(offer.getPayout(), offer.getNetwork().getPayoutCurrency(),
                    offer.getNetwork().getPlatformMargin());
        } catch (CurrencyNotConfiguredException ex) {
            log.warn("No points rate for currency of offerId={}", offer.getId());
            return 0;
        } catch (ArithmeticException ex) {
            log.warn("Payout of offerId={} overflows the points rate", offer.getId());
            return 0;
        }
    }

    private Offer saveAndFlush(Offer offer) {
        try {
            return offerRepository.saveAndFlush(offer);
        } catch (DataIntegrityViolationException ex) {
            if (PgErrors.isUniqueViolation(ex, CONSTRAINT_NETWORK_EXTERNAL)) {
                throw new OfferAlreadyExistsException("An offer with externalId '" + offer.getExternalId()
                        + "' already exists for this network");
            }
            throw ex;
        }
    }

    private record Settings(String title, String description, String imageUrl, String trackingUrlTemplate,
            BigDecimal payout, long rewardPoints, long maxRewardPoints, int maxConversionsPerClick,
            Integer maxConversionsPerUser, List<String> countryCodes, boolean active, int sortOrder) {

        void applyTo(Offer offer) {
            offer.setTitle(title);
            offer.setDescription(description);
            offer.setImageUrl(imageUrl);
            offer.setTrackingUrlTemplate(trackingUrlTemplate);
            offer.setPayout(payout);
            offer.setRewardPoints(rewardPoints);
            offer.setMaxConversionsPerClick(maxConversionsPerClick);
            offer.setMaxConversionsPerUser(maxConversionsPerUser);
            offer.setCountryCodes(new ArrayList<>(countryCodes));
            offer.setActive(active);
            offer.setSortOrder(sortOrder);
        }
    }
}
