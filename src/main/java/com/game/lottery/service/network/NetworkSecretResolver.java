package com.game.lottery.service.network;

import com.game.lottery.config.NetworksProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Optional;

/**
 * Resolves a network's {@code secret_ref} to its secret from {@code app.networks.secrets} (spec 7.2). A blank secret
 * counts as missing, so callers fail closed (postback {@code CONFIG_ERROR}). Secrets are never logged.
 */
@Component
@RequiredArgsConstructor
public class NetworkSecretResolver {

    private final NetworksProperties networksProperties;

    public Optional<String> resolve(String secretRef) {
        if (secretRef == null) {
            return Optional.empty();
        }
        String secret = networksProperties.getSecrets().get(secretRef);
        return StringUtils.hasText(secret) ? Optional.of(secret) : Optional.empty();
    }

    /** {@code true} when a non-blank secret is configured for {@code secretRef}. */
    public boolean isConfigured(String secretRef) {
        return resolve(secretRef).isPresent();
    }
}
