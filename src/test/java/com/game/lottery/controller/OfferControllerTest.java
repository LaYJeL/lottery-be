package com.game.lottery.controller;

import com.game.lottery.config.ClicksProperties;
import com.game.lottery.config.WebPagingConfig;
import com.game.lottery.dto.offer.OfferClickResponse;
import com.game.lottery.dto.offer.OfferDto;
import com.game.lottery.exception.OfferNotAvailableException;
import com.game.lottery.exception.OfferNotFoundException;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.offer.ClickRequestContext;
import com.game.lottery.service.offer.ClickService;
import com.game.lottery.service.offer.OfferService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(OfferController.class)
@Import({ WebPagingConfig.class, ClicksProperties.class })
class OfferControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ClicksProperties clicksProperties;
    @MockBean
    private OfferService offerService;
    @MockBean
    private ClickService clickService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    private final UUID userId = UUID.randomUUID();
    private final UUID offerId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        clicksProperties.setGeoCountryHeader("");
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(userId);
    }

    @Test
    void list_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(get("/api/v1/offers")).andExpect(status().isUnauthorized());
    }

    @Test
    void list_shouldReturnPageWithoutTrackingUrlOrPayout_whenAuthenticated() throws Exception {
        given(offerService.listVisible(eq(userId), any(Pageable.class))).willReturn(new PageImpl<>(List.of(
                new OfferDto(offerId, "admitad", "Install app", null, null, 1500, List.of("UA")))));

        mockMvc.perform(get("/api/v1/offers").param("size", "500").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(offerId.toString()))
                .andExpect(jsonPath("$.content[0].networkCode").value("admitad"))
                .andExpect(jsonPath("$.content[0].rewardPoints").value(1500))
                .andExpect(jsonPath("$.content[0].description").isEmpty())
                .andExpect(jsonPath("$.content[0].trackingUrlTemplate").doesNotExist())
                .andExpect(jsonPath("$.content[0].payout").doesNotExist())
                .andExpect(jsonPath("$.page.totalElements").value(1));

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(offerService).listVisible(eq(userId), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(100);
    }

    @Test
    void click_shouldReturn201WithRedirectUrl_whenOfferAvailable() throws Exception {
        UUID clickId = UUID.randomUUID();
        given(clickService.createClick(eq(userId), eq(offerId), any(ClickRequestContext.class)))
                .willReturn(new OfferClickResponse(clickId, "https://track.example.com/c?sub=" + clickId));

        mockMvc.perform(post("/api/v1/offers/" + offerId + "/click").header("User-Agent", "UA-test")
                        .header("CF-IPCountry", "UA").with(jwt()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.clickId").value(clickId.toString()))
                .andExpect(jsonPath("$.redirectUrl").value("https://track.example.com/c?sub=" + clickId));

        ArgumentCaptor<ClickRequestContext> context = ArgumentCaptor.forClass(ClickRequestContext.class);
        verify(clickService).createClick(eq(userId), eq(offerId), context.capture());
        assertThat(context.getValue().userAgent()).isEqualTo("UA-test");
        assertThat(context.getValue().remoteIp()).isEqualTo("127.0.0.1");
        assertThat(context.getValue().geoCountryHeader()).as("header not configured").isNull();
    }

    @Test
    void click_shouldPassGeoHeader_whenConfigured() throws Exception {
        clicksProperties.setGeoCountryHeader("CF-IPCountry");
        given(clickService.createClick(eq(userId), eq(offerId), any(ClickRequestContext.class)))
                .willReturn(new OfferClickResponse(UUID.randomUUID(), "https://t.example/x"));

        mockMvc.perform(post("/api/v1/offers/" + offerId + "/click").header("CF-IPCountry", "UA").with(jwt()))
                .andExpect(status().isCreated());

        ArgumentCaptor<ClickRequestContext> context = ArgumentCaptor.forClass(ClickRequestContext.class);
        verify(clickService).createClick(eq(userId), eq(offerId), context.capture());
        assertThat(context.getValue().geoCountryHeader()).isEqualTo("UA");
    }

    @Test
    void click_shouldMapErrors_whenOfferMissingOrUnavailable() throws Exception {
        given(clickService.createClick(eq(userId), eq(offerId), any(ClickRequestContext.class)))
                .willThrow(new OfferNotFoundException("missing"));
        mockMvc.perform(post("/api/v1/offers/" + offerId + "/click").with(jwt()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("OFFER_NOT_FOUND"));

        given(clickService.createClick(eq(userId), eq(offerId), any(ClickRequestContext.class)))
                .willThrow(new OfferNotAvailableException("Offer is not available"));
        mockMvc.perform(post("/api/v1/offers/" + offerId + "/click").with(jwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("OFFER_NOT_AVAILABLE"));
    }

    @Test
    void click_shouldReturn400InvalidParameter_whenOfferIdNotUuid() throws Exception {
        mockMvc.perform(post("/api/v1/offers/not-a-uuid/click").with(jwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(clickService);
    }
}
