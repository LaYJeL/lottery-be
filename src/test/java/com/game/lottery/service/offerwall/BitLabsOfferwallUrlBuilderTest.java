package com.game.lottery.service.offerwall;

import com.game.lottery.config.NetworksProperties;
import com.game.lottery.config.OfferwallProperties;
import com.game.lottery.exception.OfferwallUnavailableException;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.service.network.NetworkSecretResolver;
import com.game.lottery.service.postback.HmacUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BitLabsOfferwallUrlBuilderTest {

    private static final String UID = "4fK9a0b1c2d3e4f5g6h7i8";

    private final OfferwallProperties properties = new OfferwallProperties();
    private final NetworksProperties networksProperties = new NetworksProperties();
    private final AdvertiserNetwork network = AdvertiserNetwork.builder().id(UUID.randomUUID()).secretRef("bitlabs")
            .build();
    private BitLabsOfferwallUrlBuilder builder;

    @BeforeEach
    void setUp() {
        properties.getBitlabs().setEnabled(true);
        properties.getBitlabs().setAppToken("app-token-1");
        networksProperties.setSecrets(new HashMap<>());
        builder = new BitLabsOfferwallUrlBuilder(properties, new NetworkSecretResolver(networksProperties));
    }

    @Test
    void build_shouldContainUidTokenAndTheme_whenConfigured() {
        assertThat(builder.build(UID, network))
                .isEqualTo("https://web.bitlabs.ai/?uid=" + UID + "&token=app-token-1&theme=DARK");
    }

    @Test
    void build_shouldAddDisplayMode_whenConfigured() {
        properties.getBitlabs().setDisplayMode("surveys,offers");
        assertThat(builder.build(UID, network)).endsWith("&theme=DARK&display_mode=surveys,offers");
    }

    @Test
    void build_shouldThrowUnavailable_whenDisabledOrTokenBlank() {
        properties.getBitlabs().setEnabled(false);
        assertThatThrownBy(() -> builder.build(UID, network)).isInstanceOf(OfferwallUnavailableException.class);
        properties.getBitlabs().setEnabled(true);
        properties.getBitlabs().setAppToken(" ");
        assertThat(builder.isConfigured()).isFalse();
        assertThatThrownBy(() -> builder.build(UID, network)).isInstanceOf(OfferwallUnavailableException.class);
    }

    @Test
    void build_shouldAppendHmacSha1Hash_whenIframeHashEnabled() {
        properties.getBitlabs().setIframeHashEnabled(true);
        networksProperties.getSecrets().put("bitlabs", "app-secret");

        String url = builder.build(UID, network);

        String unsigned = "https://web.bitlabs.ai/?uid=" + UID + "&token=app-token-1&theme=DARK";
        assertThat(url).isEqualTo(unsigned + "&hash=" + HmacUtils.hmacHex("HmacSHA1", "app-secret", unsigned));
    }

    @Test
    void build_shouldFailClosed_whenIframeHashEnabledWithoutSecret() {
        properties.getBitlabs().setIframeHashEnabled(true);
        assertThatThrownBy(() -> builder.build(UID, network)).isInstanceOf(OfferwallUnavailableException.class);
    }
}
