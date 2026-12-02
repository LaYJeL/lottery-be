package com.game.lottery.controller;

import com.game.lottery.config.WebPagingConfig;
import com.game.lottery.dto.admin.AdminOfferDto;
import com.game.lottery.dto.admin.CreateOfferRequest;
import com.game.lottery.dto.admin.UpdateOfferRequest;
import com.game.lottery.exception.NetworkNotSupportedException;
import com.game.lottery.exception.OfferAlreadyExistsException;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.offer.OfferAdminService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(AdminOfferController.class)
@Import(WebPagingConfig.class)
class AdminOfferControllerTest {

    private final UUID networkId = UUID.randomUUID();
    private final UUID offerId = UUID.randomUUID();
    private final String createBody = """
            {"networkId":"%s","externalId":"ext-1","title":"Install","description":null,"imageUrl":null,
             "trackingUrlTemplate":"https://t.example/?s={click_id}","payout":2.5,"rewardPoints":1750,
             "maxConversionsPerClick":1,"maxConversionsPerUser":null,"countryCodes":["UA"],"active":true,"sortOrder":0}
            """.formatted(networkId);
    private static final String UPDATE_BODY = """
            {"title":"Install","description":null,"imageUrl":null,"trackingUrlTemplate":"https://t.example/?s={click_id}",
             "payout":2.5,"rewardPoints":1750,"maxConversionsPerClick":1,"maxConversionsPerUser":null,
             "countryCodes":[],"active":true,"sortOrder":0}
            """;

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private OfferAdminService offerAdminService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(UUID.randomUUID());
    }

    @Test
    void list_shouldReturn401And403_whenNotAdmin() throws Exception {
        mockMvc.perform(get("/api/v1/admin/offers")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/admin/offers").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(offerAdminService);
    }

    @Test
    void list_shouldReturnPage_whenAdmin() throws Exception {
        given(offerAdminService.list(eq(networkId), any(Pageable.class))).willReturn(new PageImpl<>(List.of(dto())));

        mockMvc.perform(get("/api/v1/admin/offers").param("networkId", networkId.toString())
                        .param("sort", "sortOrder,asc").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].trackingUrlTemplate").value("https://t.example/?s={click_id}"))
                .andExpect(jsonPath("$.content[0].payout").value(2.5))
                .andExpect(jsonPath("$.content[0].maxRewardPoints").value(1750))
                .andExpect(jsonPath("$.content[0].maxConversionsPerUser").isEmpty());
    }

    @Test
    void list_shouldListAllNetworks_whenNoNetworkId() throws Exception {
        given(offerAdminService.list(isNull(), any(Pageable.class))).willReturn(new PageImpl<>(List.of()));
        mockMvc.perform(get("/api/v1/admin/offers").with(admin())).andExpect(status().isOk());
    }

    @Test
    void list_shouldReturn400_whenSortNotWhitelisted() throws Exception {
        mockMvc.perform(get("/api/v1/admin/offers").param("sort", "payout,desc").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(offerAdminService);
    }

    @Test
    void create_shouldReturn201_whenAdmin() throws Exception {
        given(offerAdminService.create(any(CreateOfferRequest.class))).willReturn(dto());

        mockMvc.perform(post("/api/v1/admin/offers").contentType(MediaType.APPLICATION_JSON).content(createBody)
                        .with(admin()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(offerId.toString()));
    }

    @Test
    void create_shouldMapDomainErrors() throws Exception {
        given(offerAdminService.create(any(CreateOfferRequest.class)))
                .willThrow(new NetworkNotSupportedException("GENERIC only"));
        mockMvc.perform(post("/api/v1/admin/offers").contentType(MediaType.APPLICATION_JSON).content(createBody)
                        .with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("NETWORK_NOT_SUPPORTED"));

        given(offerAdminService.create(any(CreateOfferRequest.class)))
                .willThrow(new OfferAlreadyExistsException("exists"));
        mockMvc.perform(post("/api/v1/admin/offers").contentType(MediaType.APPLICATION_JSON).content(createBody)
                        .with(admin()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("OFFER_ALREADY_EXISTS"));
    }

    @Test
    void create_shouldReturn400ValidationFailed_whenBodyIncomplete() throws Exception {
        mockMvc.perform(post("/api/v1/admin/offers").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"x\"}").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
    }

    @Test
    void update_shouldReturn200_whenAdmin() throws Exception {
        given(offerAdminService.update(eq(offerId), any(UpdateOfferRequest.class))).willReturn(dto());

        mockMvc.perform(put("/api/v1/admin/offers/" + offerId).contentType(MediaType.APPLICATION_JSON)
                        .content(UPDATE_BODY).with(admin()))
                .andExpect(status().isOk());
    }

    private AdminOfferDto dto() {
        return new AdminOfferDto(offerId, networkId, "admitad", "ext-1", "Install", null, null,
                "https://t.example/?s={click_id}", new BigDecimal("2.5000"), "USD", 1750, 1750, 1, null,
                List.of("UA"), true, 0, Instant.parse("2026-12-01T10:00:00Z"), Instant.parse("2026-12-01T10:00:00Z"));
    }

    private static RequestPostProcessor admin() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ROLE_ADMIN"));
    }
}
