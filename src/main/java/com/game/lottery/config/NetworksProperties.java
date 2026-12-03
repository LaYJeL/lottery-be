package com.game.lottery.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Advertiser network settings ({@code app.networks}, spec 4.3, 7.1). Secrets are referenced by
 * {@code advertiser_networks.secret_ref} and never stored in the database or logged.
 */
@Getter
@Setter
@Validated
@Configuration
@ConfigurationProperties(prefix = "app.networks")
public class NetworksProperties {

    /**
     * Scheme + host (+ port) exactly as registered at the networks; used to rebuild the signed postback URL. Checked
     * at startup by {@link PublicBaseUrlGuard}.
     */
    @NotBlank
    @Pattern(regexp = "(?i)^https?://\\S+$", message = "must be an absolute http(s) URL")
    private String publicBaseUrl = "http://localhost:8088";

    /** {@code secret_ref -> secret}; env {@code APP_NETWORKS_SECRETS_<SECRETREF>} binds to key {@code <secretref>}. */
    private Map<String, String> secrets = new LinkedHashMap<>();

    /**
     * Shortest CIDR prefix accepted in a network's {@code allowedIps} for IPv4 notation. Broader ranges (e.g.
     * {@code 0.0.0.0/0}) are rejected at save and never bypass the postback rate limit.
     */
    @Min(0)
    @Max(32)
    private int minAllowedIpv4Prefix = 16;

    /** Shortest CIDR prefix accepted in a network's {@code allowedIps} for IPv6 notation (rejects {@code ::/0}). */
    @Min(0)
    @Max(128)
    private int minAllowedIpv6Prefix = 32;
}
