package com.game.lottery.controller;

import com.game.lottery.dto.offerwall.OfferwallProviderDto;
import com.game.lottery.dto.offerwall.OfferwallUrlResponse;
import com.game.lottery.exception.OfferwallUnavailableException;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.offerwall.OfferwallService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(OfferwallController.class)
class OfferwallControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private OfferwallService offerwallService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(userId);
    }

    @Test
    void providers_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(get("/api/v1/offerwall/providers")).andExpect(status().isUnauthorized());
    }

    @Test
    void providers_shouldReturnList_whenAuthenticated() throws Exception {
        given(offerwallService.providers()).willReturn(List.of(new OfferwallProviderDto("bitlabs", "BitLabs")));

        mockMvc.perform(get("/api/v1/offerwall/providers").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].provider").value("bitlabs"))
                .andExpect(jsonPath("$[0].name").value("BitLabs"));
    }

    @Test
    void providers_shouldReturnEmptyList_whenNoneEnabled() throws Exception {
        given(offerwallService.providers()).willReturn(List.of());

        mockMvc.perform(get("/api/v1/offerwall/providers").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void url_shouldReturnIframeUrl_whenAvailable() throws Exception {
        given(offerwallService.url(userId, "bitlabs"))
                .willReturn(new OfferwallUrlResponse("bitlabs", "https://web.bitlabs.ai/?uid=abc&token=t"));

        mockMvc.perform(get("/api/v1/offerwall/bitlabs").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("bitlabs"))
                .andExpect(jsonPath("$.url").value("https://web.bitlabs.ai/?uid=abc&token=t"));
    }

    @Test
    void url_shouldReturn404_whenUnavailable() throws Exception {
        given(offerwallService.url(userId, "tapjoy")).willThrow(new OfferwallUnavailableException("nope"));

        mockMvc.perform(get("/api/v1/offerwall/tapjoy").with(jwt()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("OFFERWALL_UNAVAILABLE"));
    }
}
