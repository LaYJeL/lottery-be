package com.game.lottery.config;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.valves.RemoteIpValve;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.autoconfigure.web.ServerProperties.ForwardHeadersStrategy;
import org.springframework.boot.cloud.CloudPlatform;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * Refuses to start the application when X-Forwarded-* headers would be trusted from arbitrary hops.
 * <p>
 * By default the strategy is {@code none} (remoteAddr = TCP peer). Behind a reverse proxy ops must set
 * {@code server.forward-headers-strategy=native} <b>and</b> {@code server.tomcat.remoteip.internal-proxies} to a regex
 * matching only the proxy/ingress addresses. Tomcat's default regex trusts every private/loopback/CGNAT hop, which makes
 * X-Forwarded-For spoofable behind docker bridges, SNAT load balancers and k8s services. Postback IP allowlists,
 * rate-limit IP keys and click IP hashes all rely on this.
 */
@Slf4j
@Component
public class ForwardedHeadersGuard {

    static final String NEVER_MATCHING_REGEX = "^$";
    static final String STRATEGY_PROPERTY = "server.forward-headers-strategy";
    static final String INTERNAL_PROXIES_PROPERTY = "server.tomcat.remoteip.internal-proxies";

    private final Environment environment;

    public ForwardedHeadersGuard(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    void verify() {
        Binder binder = Binder.get(environment);
        ForwardHeadersStrategy strategy = binder.bind(STRATEGY_PROPERTY, ForwardHeadersStrategy.class)
                .orElseGet(this::deducedStrategy);
        String internalProxies = binder.bind(INTERNAL_PROXIES_PROPERTY, String.class).orElse(null);
        validate(strategy, internalProxies);
    }

    /**
     * Spring Boot enables native forwarded-header handling on detected cloud platforms (e.g. Kubernetes) when no
     * strategy is configured; treat that the same as an explicit {@code native}.
     */
    private ForwardHeadersStrategy deducedStrategy() {
        CloudPlatform platform = CloudPlatform.getActive(environment);
        return platform != null && platform.isUsingForwardHeaders()
                ? ForwardHeadersStrategy.NATIVE
                : ForwardHeadersStrategy.NONE;
    }

    static void validate(ForwardHeadersStrategy strategy, String internalProxies) {
        if (strategy == ForwardHeadersStrategy.FRAMEWORK) {
            throw new IllegalStateException(STRATEGY_PROPERTY + "=framework trusts X-Forwarded-* from any client; "
                    + "use 'none' or 'native' with an explicit " + INTERNAL_PROXIES_PROPERTY + " regex");
        }
        if (strategy != ForwardHeadersStrategy.NATIVE) {
            return;
        }
        if (internalProxies == null || internalProxies.isBlank()
                || NEVER_MATCHING_REGEX.equals(internalProxies.trim())
                || defaultInternalProxies().contains(internalProxies.trim())) {
            throw new IllegalStateException(STRATEGY_PROPERTY + "=native requires " + INTERNAL_PROXIES_PROPERTY
                    + " to be an explicit regex matching only the reverse proxy addresses "
                    + "(blank, '^$' and Tomcat's default private-range regex are refused)");
        }
        log.info("Forwarded headers are trusted only from internal proxies matching '{}'", internalProxies);
    }

    private static Set<String> defaultInternalProxies() {
        // Set.copyOf tolerates the two defaults being identical
        return Set.copyOf(List.of(
                new ServerProperties().getTomcat().getRemoteip().getInternalProxies(),
                new RemoteIpValve().getInternalProxies()));
    }
}
