package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Offerwall providers ({@code app.offerwall}, spec 7.4).
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.offerwall")
public class OfferwallProperties {

    private Bitlabs bitlabs = new Bitlabs();
    private CpxResearch cpxResearch = new CpxResearch();

    @Getter
    @Setter
    public static class Bitlabs {
        private boolean enabled = false;
        private String networkCode = "bitlabs";
        private String baseUrl = "https://web.bitlabs.ai/";
        /** Blank = offerwall unavailable (404 OFFERWALL_UNAVAILABLE). */
        private String appToken = "";
        private String theme = "DARK";
        /** Optional, e.g. {@code surveys,offers}. */
        private String displayMode = "";
        private boolean iframeHashEnabled = false;
    }

    @Getter
    @Setter
    public static class CpxResearch {
        private boolean enabled = false;
        private String networkCode = "cpxresearch";
        private String baseUrl = "https://offers.cpx-research.com/index.php";
        /** Blank = provider unavailable. The app secure hash is the network's secret ({@code app.networks.secrets}). */
        private String appId = "";
    }
}
