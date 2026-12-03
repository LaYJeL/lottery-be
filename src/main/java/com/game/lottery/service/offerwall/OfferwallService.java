package com.game.lottery.service.offerwall;

import com.game.lottery.config.OfferwallProperties;
import com.game.lottery.dto.offerwall.OfferwallProviderDto;
import com.game.lottery.dto.offerwall.OfferwallUrlResponse;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.exception.OfferwallUnavailableException;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Offerwall providers and per-user iframe URLs (spec 7.4, 9.2). A provider is available when it is enabled, has an
 * app token, and its network exists, is a BITLABS network and is {@code active} (exposure to users).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OfferwallService {

    public static final String PROVIDER_BITLABS = "bitlabs";
    private static final String UNAVAILABLE = "Offerwall is not available";

    private final OfferwallProperties offerwallProperties;
    private final AdvertiserNetworkRepository networkRepository;
    private final OfferwallIdentityService identityService;
    private final BitLabsOfferwallUrlBuilder bitLabsUrlBuilder;

    /** Enabled providers; empty when none is enabled. */
    @Transactional(readOnly = true)
    public List<OfferwallProviderDto> providers() {
        return availableBitLabsNetwork()
                .map(network -> List.of(new OfferwallProviderDto(PROVIDER_BITLABS, network.getName())))
                .orElse(List.of());
    }

    /** The iframe URL for {@code provider}; 404 {@code OFFERWALL_UNAVAILABLE} if unknown, disabled or unconfigured. */
    @Transactional
    public OfferwallUrlResponse url(UUID userId, String provider) {
        if (!PROVIDER_BITLABS.equals(provider)) {
            throw new OfferwallUnavailableException(UNAVAILABLE);
        }
        AdvertiserNetwork network = availableBitLabsNetwork()
                .orElseThrow(() -> new OfferwallUnavailableException(UNAVAILABLE));
        String externalUid = identityService.getOrCreate(userId, network.getId());
        String url = bitLabsUrlBuilder.build(externalUid, network);
        log.info("Offerwall URL issued userId={} provider={}", userId, provider);
        return new OfferwallUrlResponse(PROVIDER_BITLABS, url);
    }

    private Optional<AdvertiserNetwork> availableBitLabsNetwork() {
        if (!bitLabsUrlBuilder.isConfigured()) {
            return Optional.empty();
        }
        return networkRepository.findByCode(offerwallProperties.getBitlabs().getNetworkCode())
                .filter(network -> network.getAdapterType() == NetworkAdapterType.BITLABS)
                .filter(AdvertiserNetwork::isActive);
    }
}
