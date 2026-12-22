package com.game.lottery.service.offerwall;

import com.game.lottery.dto.offerwall.OfferwallProviderDto;
import com.game.lottery.dto.offerwall.OfferwallUrlResponse;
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
 * Offerwall providers and per-user iframe URLs (spec 7.4, 9.2). A provider is available when it is enabled and
 * configured, and its network exists, has the provider's adapter type and is {@code active} (exposure to users).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OfferwallService {

    private static final String UNAVAILABLE = "Offerwall is not available";

    private final AdvertiserNetworkRepository networkRepository;
    private final OfferwallIdentityService identityService;
    private final List<OfferwallUrlBuilder> urlBuilders;

    /** Available providers in display order; empty when none is available. */
    @Transactional(readOnly = true)
    public List<OfferwallProviderDto> providers() {
        return urlBuilders.stream()
                .flatMap(builder -> availableNetwork(builder).stream()
                        .map(network -> new OfferwallProviderDto(builder.provider(), network.getName())))
                .toList();
    }

    /** The iframe URL for {@code provider}; 404 {@code OFFERWALL_UNAVAILABLE} if unknown, disabled or unconfigured. */
    @Transactional
    public OfferwallUrlResponse url(UUID userId, String provider) {
        OfferwallUrlBuilder builder = urlBuilders.stream()
                .filter(candidate -> candidate.provider().equals(provider))
                .findFirst()
                .orElseThrow(() -> new OfferwallUnavailableException(UNAVAILABLE));
        AdvertiserNetwork network = availableNetwork(builder)
                .orElseThrow(() -> new OfferwallUnavailableException(UNAVAILABLE));
        String externalUid = identityService.getOrCreate(userId, network.getId());
        String url = builder.build(externalUid, network);
        log.info("Offerwall URL issued userId={} provider={}", userId, builder.provider());
        return new OfferwallUrlResponse(builder.provider(), url);
    }

    private Optional<AdvertiserNetwork> availableNetwork(OfferwallUrlBuilder builder) {
        if (!builder.isConfigured()) {
            return Optional.empty();
        }
        return networkRepository.findByCode(builder.networkCode())
                .filter(builder::supports)
                .filter(AdvertiserNetwork::isActive);
    }
}
