package com.game.lottery.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the committed Keycloak realm export: it must stay a structure-only template without key material, client
 * secrets or user credentials (spec 4.7). Keycloak generates keys and the client secret on import.
 */
class RealmTemplateSecretsTest {

    private static final Path REALM_TEMPLATE = Path.of("keycloak", "import", "lottery-realm.json");
    private static final Path USERS_EXAMPLE = Path.of("keycloak", "lottery-users-0.json.example");
    private static final Set<String> SECRET_FIELDS = Set.of("privateKey", "secret", "certificate");
    private static final String FRONTEND_CLIENT_ID = "lottery-frontend";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static JsonNode realm;

    @BeforeAll
    static void loadRealm() throws IOException {
        realm = MAPPER.readTree(REALM_TEMPLATE.toFile());
    }

    @Test
    void realmTemplate_shouldContainNoKeyProviders() {
        JsonNode keyProviders = realm.path("components").path("org.keycloak.keys.KeyProvider");

        assertThat(keyProviders.isMissingNode() || keyProviders.isEmpty())
                .as("components.\"org.keycloak.keys.KeyProvider\" must not be committed")
                .isTrue();
    }

    @Test
    void realmTemplate_shouldContainNoSecretValues() {
        List<String> violations = new ArrayList<>();
        collectSecretFields(realm, "$", violations);

        assertThat(violations).as("non-empty privateKey/secret/certificate values").isEmpty();
    }

    @Test
    void realmTemplate_shouldContainNoCredentialsArrays() {
        List<String> violations = new ArrayList<>();
        collectCredentialsArrays(realm, "$", violations);

        assertThat(violations).as("credentials arrays (users with passwords) must not be committed").isEmpty();
    }

    @Test
    void realmTemplate_shouldEnableBruteForceProtection() {
        assertThat(realm.path("bruteForceProtected").isBoolean()).isTrue();
        assertThat(realm.path("bruteForceProtected").asBoolean()).isTrue();
    }

    @Test
    void realmTemplate_shouldDisablePasswordGrant_whenClientIsFrontend() {
        JsonNode frontend = frontendClient();

        assertThat(frontend.path("directAccessGrantsEnabled").asBoolean(false)).isFalse();
    }

    @Test
    void realmTemplate_shouldAddBackendAudience_whenClientIsFrontend() {
        boolean hasAudienceMapper = StreamSupport.stream(frontendClient().path("protocolMappers").spliterator(), false)
                .anyMatch(mapper -> "oidc-audience-mapper".equals(mapper.path("protocolMapper").asText())
                        && "lottery-backend".equals(mapper.path("config").path("included.client.audience").asText())
                        && "true".equals(mapper.path("config").path("access.token.claim").asText()));

        assertThat(hasAudienceMapper).as("lottery-frontend access tokens must carry aud=lottery-backend").isTrue();
    }

    @Test
    void usersExample_shouldOnlyContainPlaceholderTemporaryPassword() throws IOException {
        JsonNode users = MAPPER.readTree(USERS_EXAMPLE.toFile()).path("users");

        assertThat(users.isEmpty()).isFalse();
        for (JsonNode user : users) {
            for (JsonNode credential : user.path("credentials")) {
                assertThat(credential.path("value").asText()).isEqualTo("CHANGE_ME_LOCAL_ONLY");
                assertThat(credential.path("temporary").asBoolean()).isTrue();
            }
        }
    }

    @Test
    void usersExample_shouldUseEmailAsUsername_whenRealmStoresEmailAsUsername() throws IOException {
        // registrationEmailAsUsername: Keycloak replaces an imported username with the e-mail address, so a
        // "username": "admin" in the example would suggest a login name that does not work (found in the smoke test)
        assertThat(realm.path("registrationEmailAsUsername").asBoolean()).isTrue();
        for (JsonNode user : MAPPER.readTree(USERS_EXAMPLE.toFile()).path("users")) {
            assertThat(user.path("username").asText()).isEqualTo(user.path("email").asText());
        }
    }

    private static JsonNode frontendClient() {
        return StreamSupport.stream(realm.path("clients").spliterator(), false)
                .filter(client -> FRONTEND_CLIENT_ID.equals(client.path("clientId").asText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("client " + FRONTEND_CLIENT_ID + " missing from realm template"));
    }

    private static void collectSecretFields(JsonNode node, String path, List<String> violations) {
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                String fieldPath = path + "." + field.getKey();
                if (SECRET_FIELDS.contains(field.getKey()) && !isEmptyValue(field.getValue())) {
                    violations.add(fieldPath);
                }
                collectSecretFields(field.getValue(), fieldPath, violations);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                collectSecretFields(node.get(i), path + "[" + i + "]", violations);
            }
        }
    }

    private static void collectCredentialsArrays(JsonNode node, String path, List<String> violations) {
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                String fieldPath = path + "." + field.getKey();
                if ("credentials".equals(field.getKey()) && field.getValue().isArray()) {
                    violations.add(fieldPath);
                }
                collectCredentialsArrays(field.getValue(), fieldPath, violations);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                collectCredentialsArrays(node.get(i), path + "[" + i + "]", violations);
            }
        }
    }

    private static boolean isEmptyValue(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return true;
        }
        if (value.isTextual()) {
            return value.asText().isEmpty();
        }
        if (value.isContainerNode()) {
            for (JsonNode child : value) {
                if (!isEmptyValue(child)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }
}
