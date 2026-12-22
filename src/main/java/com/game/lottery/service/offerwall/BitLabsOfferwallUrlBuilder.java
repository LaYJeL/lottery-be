package com.game.lottery.service.offerwall;

import com.game.lottery.config.OfferwallProperties;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.exception.OfferwallUnavailableException;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.service.network.NetworkSecretResolver;
import com.game.lottery.service.postback.HmacUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * BitLabs iframe URL (spec 7.4): {@code https://web.bitlabs.ai/?uid={externalUid}&token={appToken}&theme=...}
 * [{@code &display_mode=...}]. Never sends the user id, user name or e-mail.
 * <p>
 * TODO(bitlabs): the iframe {@code hash} scheme is not documented; with {@code iframe-hash-enabled=true} the hash is
 * the hex HMAC-SHA1 of the URL without it, keyed with the network's secret (default off, spec 7.4).
 */
@Slf4j
@Component
@Order(1)
@RequiredArgsConstructor
public class BitLabsOfferwallUrlBuilder implements OfferwallUrlBuilder {

    static final String PROVIDER = "bitlabs";

    private final OfferwallProperties offerwallProperties;
    private final NetworkSecretResolver secretResolver;

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public NetworkAdapterType adapterType() {
        return NetworkAdapterType.BITLABS;
    }

    @Override
    public String networkCode() {
        return offerwallProperties.getBitlabs().getNetworkCode();
    }

    /** {@code true} when the provider is enabled and an app token is configured. */
    @Override
    public boolean isConfigured() {
        OfferwallProperties.Bitlabs bitlabs = offerwallProperties.getBitlabs();
        return bitlabs.isEnabled() && StringUtils.hasText(bitlabs.getAppToken());
    }

    @Override
    public String build(String externalUid, AdvertiserNetwork network) {
        OfferwallProperties.Bitlabs bitlabs = offerwallProperties.getBitlabs();
        if (!isConfigured()) {
            throw new OfferwallUnavailableException("Offerwall is not available");
        }
        UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(bitlabs.getBaseUrl())
                .queryParam("uid", externalUid)
                .queryParam("token", bitlabs.getAppToken().trim());
        if (StringUtils.hasText(bitlabs.getTheme())) {
            builder.queryParam("theme", bitlabs.getTheme().trim());
        }
        if (StringUtils.hasText(bitlabs.getDisplayMode())) {
            builder.queryParam("display_mode", bitlabs.getDisplayMode().trim());
        }
        String url = builder.encode().toUriString();
        if (!bitlabs.isIframeHashEnabled()) {
            return url;
        }
        String secret = secretResolver.resolve(network.getSecretRef()).orElseThrow(() -> {
            log.error("BitLabs iframe hash enabled but no secret configured for networkId={}", network.getId());
            return new OfferwallUnavailableException("Offerwall is not available");
        });
        return url + "&hash=" + HmacUtils.hmacHex(HmacUtils.HMAC_SHA1, secret, url);
    }
}
