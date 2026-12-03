package com.game.lottery.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Startup check of {@code app.networks.public-base-url} ({@code APP_PUBLIC_API_BASE_URL}). BitLabs signs the full
 * public callback URL (spec 7.3), so a deployment that keeps the {@code http://localhost:8088} default rejects every
 * BitLabs postback as {@code SIGNATURE_INVALID}, which looks like provider fraud. When BitLabs is in use (offerwall
 * enabled or its secret configured) outside the {@value #LOCAL_PROFILE} profile, a base URL that is not {@code https}
 * or points to a loopback host is logged as ERROR at startup. Postbacks keep being verified against the configured
 * value; the check never blocks startup (ITs run with {@code http://localhost} on purpose).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PublicBaseUrlGuard {

    static final String LOCAL_PROFILE = "local";
    private static final String HTTPS = "https";
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]", "::1", "0.0.0.0");

    private final NetworksProperties networksProperties;
    private final OfferwallProperties offerwallProperties;
    private final Environment environment;

    @EventListener(ApplicationReadyEvent.class)
    public void checkOnStartup() {
        problem().ifPresent(problem -> log.error("app.networks.public-base-url (APP_PUBLIC_API_BASE_URL) = '{}' {}. "
                + "BitLabs signs the full public callback URL, so every BitLabs postback will fail signature "
                + "verification (SIGNATURE_INVALID). Set APP_PUBLIC_API_BASE_URL to the https URL registered at "
                + "BitLabs.", networksProperties.getPublicBaseUrl(), problem));
    }

    /** Why the configured base URL cannot work for BitLabs, or empty when it is fine or the check does not apply. */
    Optional<String> problem() {
        if (!bitlabsInUse() || environment.acceptsProfiles(Profiles.of(LOCAL_PROFILE))) {
            return Optional.empty();
        }
        String baseUrl = networksProperties.getPublicBaseUrl();
        URI uri;
        try {
            uri = new URI(baseUrl == null ? "" : baseUrl.trim());
        } catch (URISyntaxException ex) {
            return Optional.of("is not a valid URL");
        }
        if (!HTTPS.equalsIgnoreCase(uri.getScheme())) {
            return Optional.of("is not an https URL");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (host.isEmpty() || LOOPBACK_HOSTS.contains(host) || host.endsWith(".localhost")) {
            return Optional.of("points to a local host");
        }
        return Optional.empty();
    }

    private boolean bitlabsInUse() {
        OfferwallProperties.Bitlabs bitlabs = offerwallProperties.getBitlabs();
        return bitlabs.isEnabled()
                || StringUtils.hasText(networksProperties.getSecrets().get(bitlabs.getNetworkCode()));
    }
}
