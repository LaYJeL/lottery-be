package com.game.lottery.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spec 13 / BE-2 item 8: with {@code SWAGGER_ENABLED=true} (the variable {@code application.yml} reads for
 * {@code springdoc.api-docs.enabled} and {@code springdoc.swagger-ui.enabled}) the OpenAPI document and Swagger UI are
 * served and list every endpoint added by the offerwall/points MVP (spec 9.2) and by the gamification stage.
 */
@TestPropertySource(properties = "SWAGGER_ENABLED=true")
class OpenApiDocsIT extends IntegrationTestBase {

    /** Path → HTTP methods (lower case, as in the OpenAPI document) of the new endpoints. */
    private static final Map<String, List<String>> NEW_ENDPOINTS = Map.ofEntries(
            Map.entry("/api/v1/offers", List.of("get")),
            Map.entry("/api/v1/offers/{offerId}/click", List.of("post")),
            Map.entry("/api/v1/offerwall/providers", List.of("get")),
            Map.entry("/api/v1/offerwall/{provider}", List.of("get")),
            Map.entry("/api/v1/points/balance", List.of("get")),
            Map.entry("/api/v1/points/ledger", List.of("get")),
            Map.entry("/api/v1/points/conversions", List.of("get")),
            Map.entry("/api/v1/gamification/me", List.of("get")),
            Map.entry("/api/v1/gamification/check-in", List.of("post")),
            Map.entry("/api/v1/redemption-options", List.of("get")),
            Map.entry("/api/v1/redemptions/eligibility", List.of("get")),
            Map.entry("/api/v1/redemptions", List.of("get", "post")),
            Map.entry("/api/v1/redemptions/{id}/cancel", List.of("post")),
            Map.entry("/api/public/postback/{networkCode}", List.of("get", "post")),
            Map.entry("/api/v1/admin/networks", List.of("get", "post")),
            Map.entry("/api/v1/admin/networks/{id}", List.of("put")),
            Map.entry("/api/v1/admin/offers", List.of("get", "post")),
            Map.entry("/api/v1/admin/offers/{id}", List.of("put")),
            Map.entry("/api/v1/admin/redemption-options", List.of("get", "post")),
            Map.entry("/api/v1/admin/redemption-options/{id}", List.of("put")),
            Map.entry("/api/v1/admin/redemptions", List.of("get")),
            Map.entry("/api/v1/admin/redemptions/{id}", List.of("get")),
            Map.entry("/api/v1/admin/redemptions/{id}/approve", List.of("put")),
            Map.entry("/api/v1/admin/redemptions/{id}/reject", List.of("put")),
            Map.entry("/api/v1/admin/users/{userId}/phone-verification", List.of("put")),
            Map.entry("/api/v1/admin/conversions", List.of("get")),
            Map.entry("/api/v1/admin/conversions/{id}/review", List.of("put")),
            Map.entry("/api/v1/admin/postbacks", List.of("get")),
            Map.entry("/api/v1/admin/audit-log", List.of("get")));

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void apiDocs_shouldListEveryNewEndpoint_whenSwaggerEnabled() throws Exception {
        String body = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode paths = objectMapper.readTree(body).path("paths");

        NEW_ENDPOINTS.forEach((path, methods) -> {
            assertThat(paths.has(path)).as("OpenAPI path %s", path).isTrue();
            methods.forEach(method -> assertThat(paths.path(path).has(method))
                    .as("OpenAPI operation %s %s", method.toUpperCase(), path).isTrue());
        });
    }

    @Test
    void swaggerUi_shouldBeServed_whenSwaggerEnabled() throws Exception {
        mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    }
}
