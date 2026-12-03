package com.game.lottery.service.offer;

import com.game.lottery.config.ClicksProperties;
import com.game.lottery.dto.offer.OfferClickResponse;
import com.game.lottery.exception.OfferNotAvailableException;
import com.game.lottery.exception.OfferNotFoundException;
import com.game.lottery.model.Click;
import com.game.lottery.model.Offer;
import com.game.lottery.model.UserProfile;
import com.game.lottery.repository.ClickRepository;
import com.game.lottery.repository.OfferRepository;
import com.game.lottery.repository.UserProfileRepository;
import com.game.lottery.service.postback.HmacUtils;
import com.game.lottery.util.CountryCodes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Records a click on an offer and returns the tracking redirect URL (spec 9.2). Re-checks availability and country
 * eligibility; stores only a peppered HMAC of the IP.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClickService {

    static final int MAX_USER_AGENT_LENGTH = 512;
    private static final String NOT_AVAILABLE = "Offer is not available";

    private final OfferRepository offerRepository;
    private final ClickRepository clickRepository;
    private final UserProfileRepository userProfileRepository;
    private final TrackingUrlBuilder trackingUrlBuilder;
    private final ClicksProperties clicksProperties;
    private final Clock clock;
    private final AtomicBoolean pepperWarningLogged = new AtomicBoolean();

    @Transactional
    public OfferClickResponse createClick(UUID userId, UUID offerId, ClickRequestContext context) {
        Offer offer = offerRepository.findWithNetworkById(offerId)
                .orElseThrow(() -> new OfferNotFoundException("Offer not found: " + offerId));
        if (!offer.isActive() || !offer.getNetwork().isActive()) {
            throw new OfferNotAvailableException(NOT_AVAILABLE);
        }
        List<String> countries = offer.getCountryCodes();
        String profileCountry = userProfileRepository.findById(userId).map(UserProfile::getCountry)
                .map(CountryCodes::isoOrNull).orElse(null);
        if (!countries.isEmpty() && (profileCountry == null || !countries.contains(profileCountry))) {
            throw new OfferNotAvailableException(NOT_AVAILABLE);
        }
        String ipCountry = StringUtils.hasText(clicksProperties.getGeoCountryHeader())
                ? CountryCodes.isoOrNull(context.geoCountryHeader()) : null;
        if (ipCountry != null && !countries.isEmpty() && !countries.contains(ipCountry)) {
            log.info("geo mismatch userId={} offerId={} ipCountry={}", userId, offerId, ipCountry);
            throw new OfferNotAvailableException(NOT_AVAILABLE);
        }

        // clickId stays null here: Click#prePersist assigns UUID.randomUUID(), so save() persists without a SELECT
        Click click = clickRepository.save(Click.builder()
                .userId(userId)
                .offer(offer)
                .network(offer.getNetwork())
                .ipHash(ipHash(context.remoteIp()))
                .userAgent(truncate(context.userAgent()))
                .profileCountryCode(profileCountry)
                .ipCountryCode(ipCountry)
                .createdAt(Instant.now(clock))
                .build());
        String redirectUrl = trackingUrlBuilder.build(offer.getTrackingUrlTemplate(), click.getClickId());
        log.info("click created userId={} offerId={} clickId={}", userId, offerId, click.getClickId());
        return new OfferClickResponse(click.getClickId(), redirectUrl);
    }

    private String ipHash(String remoteIp) {
        String pepper = clicksProperties.getIpHashPepper();
        if (!StringUtils.hasText(pepper)) {
            if (pepperWarningLogged.compareAndSet(false, true)) {
                log.warn("app.clicks.ip-hash-pepper is not configured; click IP hashes are not stored");
            }
            return null;
        }
        if (remoteIp == null) {
            return null;
        }
        return HmacUtils.hmacHex(HmacUtils.HMAC_SHA256, pepper, remoteIp);
    }

    private static String truncate(String userAgent) {
        if (userAgent == null) {
            return null;
        }
        return userAgent.length() <= MAX_USER_AGENT_LENGTH ? userAgent : userAgent.substring(0, MAX_USER_AGENT_LENGTH);
    }
}
