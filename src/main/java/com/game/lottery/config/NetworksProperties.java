package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Advertiser network settings ({@code app.networks}, spec 4.3, 7.1). Secrets are referenced by
 * {@code advertiser_networks.secret_ref} and never stored in the database or logged.
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.networks")
public class NetworksProperties {

    /** Scheme + host (+ port) exactly as registered at the networks; used to rebuild the signed postback URL. */
    private String publicBaseUrl = "http://localhost:8088";

    /** {@code secret_ref -> secret}; env {@code APP_NETWORKS_SECRETS_<SECRETREF>} binds to key {@code <secretref>}. */
    private Map<String, String> secrets = new LinkedHashMap<>();
}
