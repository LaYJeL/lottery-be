package com.game.lottery.service.offerwall;

import com.game.lottery.config.NetworksProperties;
import com.game.lottery.config.OfferwallProperties;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.exception.OfferwallUnavailableException;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.service.network.CpxResearchProtocol;
import com.game.lottery.service.network.NetworkSecretResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CpxResearchOfferwallUrlBuilderTest {

    private static final String UID = "4fK9a0b1c2d3e4f5g6h7i8";

    private final OfferwallProperties properties = new OfferwallProperties();
    private final NetworksProperties networksProperties = new NetworksProperties();
    private final AdvertiserNetwork network = AdvertiserNetwork.builder().id(UUID.randomUUID())
            .adapterType(NetworkAdapterType.CPX_RESEARCH).secretRef("cpxresearch").build();
    private CpxResearchOfferwallUrlBuilder builder;

    @BeforeEach
    void setUp() {
        properties.getCpxResearch().setEnabled(true);
        properties.getCpxResearch().setAppId("16548");
        networksProperties.setSecrets(Map.of("cpxresearch", "secret"));
        builder = new CpxResearchOfferwallUrlBuilder(properties, new NetworkSecretResolver(networksProperties));
    }

    @Test
    void build_shouldContainAppIdPrefixedUidAndHash_whenConfigured() {
        assertThat(builder.build(UID, network)).isEqualTo("https://offers.cpx-research.com/index.php?app_id=16548"
                + "&ext_user_id=lp-" + UID + "&secure_hash=" + CpxResearchProtocol.hash("lp-" + UID, "secret"));
    }

    @Test
    void isConfigured_shouldBeFalse_whenDisabledOrAppIdBlank() {
        properties.getCpxResearch().setAppId(" ");
        assertThat(builder.isConfigured()).isFalse();
        properties.getCpxResearch().setAppId("16548");
        properties.getCpxResearch().setEnabled(false);
        assertThat(builder.isConfigured()).isFalse();
        assertThatThrownBy(() -> builder.build(UID, network)).isInstanceOf(OfferwallUnavailableException.class);
    }

    @Test
    void supports_shouldBeFalse_whenSecretMissingOrOtherAdapter() {
        assertThat(builder.supports(network)).isTrue();
        networksProperties.setSecrets(Map.of());
        assertThat(builder.supports(network)).isFalse();
        assertThatThrownBy(() -> builder.build(UID, network)).isInstanceOf(OfferwallUnavailableException.class);
        networksProperties.setSecrets(Map.of("cpxresearch", "secret"));
        network.setAdapterType(NetworkAdapterType.GENERIC);
        assertThat(builder.supports(network)).isFalse();
    }
}
