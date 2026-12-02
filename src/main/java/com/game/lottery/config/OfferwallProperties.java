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
}
