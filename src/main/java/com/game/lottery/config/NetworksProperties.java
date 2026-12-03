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

    /**
     * Shortest CIDR prefix accepted in a network's {@code allowedIps} for IPv4 notation. Broader ranges (e.g.
     * {@code 0.0.0.0/0}) are rejected at save and never bypass the postback rate limit.
     */
    private int minAllowedIpv4Prefix = 16;

    /** Shortest CIDR prefix accepted in a network's {@code allowedIps} for IPv6 notation (e.g. rejects {@code ::/0}). */
    private int minAllowedIpv6Prefix = 32;
}
