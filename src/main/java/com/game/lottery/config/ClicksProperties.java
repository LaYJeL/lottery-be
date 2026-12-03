package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Click tracking ({@code app.clicks}, spec 9.2).
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.clicks")
public class ClicksProperties {

    /** HMAC key for {@code clicks.ip_hash}; blank = IP hash not stored (WARN once). */
    private String ipHashPepper = "";
    private int attributionWindowDays = 30;
    /** Edge-provided country header (e.g. {@code CF-IPCountry}); blank = not used. */
    private String geoCountryHeader = "";
}
