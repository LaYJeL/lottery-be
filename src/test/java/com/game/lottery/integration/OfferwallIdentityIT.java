package com.game.lottery.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.game.lottery.config.OfferwallProperties;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.offerwall.OfferwallIdentityService;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spec 7.4: the offerwall iframe URL carries a stable pseudonymous uid (never the user UUID), and concurrent first
 * requests create exactly one identity row.
 */
class OfferwallIdentityIT extends IntegrationTestBase {

    private static final int THREADS = 8;
    private static final long TIMEOUT_SECONDS = 20;

    @Autowired
    private OfferwallProperties offerwallProperties;
    @Autowired
    private OfferwallIdentityService identityService;
    @Autowired
    private AdvertiserNetworkRepository networkRepository;
    @Autowired
    private UserProvisioningService userProvisioningService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;

    private boolean previousEnabled;
    private String previousToken;

    @BeforeEach
    void enableBitLabs() {
        previousEnabled = offerwallProperties.getBitlabs().isEnabled();
        previousToken = offerwallProperties.getBitlabs().getAppToken();
        offerwallProperties.getBitlabs().setEnabled(true);
        offerwallProperties.getBitlabs().setAppToken("it-app-token");
    }

    @AfterEach
    void restoreBitLabs() {
        offerwallProperties.getBitlabs().setEnabled(previousEnabled);
        offerwallProperties.getBitlabs().setAppToken(previousToken);
    }

    @Test
    void url_shouldReuseStablePseudonymousUid_whenRequestedTwice() throws Exception {
        UUID userId = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/offerwall/providers").with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].provider").value("bitlabs"));

        String first = uidOf(mockMvc.perform(get("/api/v1/offerwall/bitlabs").with(userJwt(userId)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        String second = uidOf(mockMvc.perform(get("/api/v1/offerwall/bitlabs").with(userJwt(userId)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        assertThat(first).hasSize(22).matches("[0-9A-Za-z]{22}").isEqualTo(second);
        assertThat(first).doesNotContain(userId.toString().replace("-", ""));
        assertThat(identityRows(userId)).isEqualTo(1);
    }

    @Test
    void url_shouldReturn404_whenProviderUnknown() throws Exception {
        mockMvc.perform(get("/api/v1/offerwall/tapjoy").with(userJwt(UUID.randomUUID())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("OFFERWALL_UNAVAILABLE"));
    }

    @Test
    void getOrCreate_shouldCreateOneIdentity_whenCalledConcurrently() throws Exception {
        UUID userId = newUser();
        UUID networkId = networkRepository.findByCode("bitlabs").orElseThrow().getId();
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        try {
            CyclicBarrier start = new CyclicBarrier(THREADS);
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                futures.add(executor.submit(() -> {
                    start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    return identityService.getOrCreate(userId, networkId);
                }));
            }
            Set<String> uids = new HashSet<>();
            for (Future<String> future : futures) {
                uids.add(future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            }
            assertThat(uids).hasSize(1);
            assertThat(identityRows(userId)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    private String uidOf(String body) throws Exception {
        JsonNode json = objectMapper.readTree(body);
        assertThat(json.get("provider").asText()).isEqualTo("bitlabs");
        String url = json.get("url").asText();
        assertThat(url).startsWith("https://web.bitlabs.ai/").contains("token=it-app-token");
        return UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("uid");
    }

    private Integer identityRows(UUID userId) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM lottery.offerwall_identities WHERE user_id = ?", Integer.class, userId);
    }

    private UUID newUser() {
        UUID id = UUID.randomUUID();
        return userProvisioningService.ensureUserExists(Jwt.withTokenValue("token").header("alg", "none")
                .subject(id.toString()).claim("email", id + "@offerwall-it.test").build());
    }
}
