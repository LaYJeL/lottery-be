package com.game.lottery.service.offerwall;

import com.game.lottery.config.OfferwallProperties;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.exception.OfferwallUnavailableException;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.service.network.CpxResearchProtocol;
import com.game.lottery.service.network.NetworkSecretResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * CPX Research iframe URL:
 * {@code https://offers.cpx-research.com/index.php?app_id=...&ext_user_id=...&secure_hash=...}. The hash stops a user
 * from opening the survey wall as somebody else, so the provider is unavailable without the app secure hash.
 */
@Component
@Order(2)
@RequiredArgsConstructor
public class CpxResearchOfferwallUrlBuilder implements OfferwallUrlBuilder {

    static final String PROVIDER = "cpxresearch";

    private final OfferwallProperties offerwallProperties;
    private final NetworkSecretResolver secretResolver;

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public NetworkAdapterType adapterType() {
        return NetworkAdapterType.CPX_RESEARCH;
    }

    @Override
    public String networkCode() {
        return offerwallProperties.getCpxResearch().getNetworkCode();
    }

    @Override
    public boolean isConfigured() {
        OfferwallProperties.CpxResearch cpx = offerwallProperties.getCpxResearch();
        return cpx.isEnabled() && StringUtils.hasText(cpx.getAppId());
    }

    @Override
    public boolean supports(AdvertiserNetwork network) {
        return OfferwallUrlBuilder.super.supports(network) && secretResolver.isConfigured(network.getSecretRef());
    }

    @Override
    public String build(String externalUid, AdvertiserNetwork network) {
        if (!isConfigured()) {
            throw new OfferwallUnavailableException("Offerwall is not available");
        }
        String secret = secretResolver.resolve(network.getSecretRef())
                .orElseThrow(() -> new OfferwallUnavailableException("Offerwall is not available"));
        OfferwallProperties.CpxResearch cpx = offerwallProperties.getCpxResearch();
        String userId = CpxResearchProtocol.toUserId(externalUid);
        return UriComponentsBuilder.fromHttpUrl(cpx.getBaseUrl())
                .queryParam("app_id", cpx.getAppId().trim())
                .queryParam("ext_user_id", userId)
                .queryParam("secure_hash", CpxResearchProtocol.hash(userId, secret))
                .encode()
                .toUriString();
    }
}
