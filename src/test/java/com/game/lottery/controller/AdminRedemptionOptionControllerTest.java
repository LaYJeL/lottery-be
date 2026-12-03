package com.game.lottery.controller;

import com.game.lottery.dto.admin.AdminRedemptionOptionDto;
import com.game.lottery.dto.admin.UpsertRedemptionOptionRequest;
import com.game.lottery.exception.BelowMinRedemptionException;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.RedemptionOptionAlreadyExistsException;
import com.game.lottery.exception.RedemptionOptionNotFoundException;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.redemption.RedemptionOptionService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(AdminRedemptionOptionController.class)
class AdminRedemptionOptionControllerTest {

    private static final String BASE = "/api/v1/admin/redemption-options";
    private static final String BODY = "{\"code\":\"GIFT_CARD_UAH_500\",\"title\":\"Gift card\",\"pointsCost\":13000,"
            + "\"faceValue\":500,\"faceCurrency\":\"UAH\",\"imageUrl\":\"https://cdn.example.com/card.png\","
            + "\"active\":true,\"sortOrder\":1}";

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private RedemptionOptionService optionService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(UUID.randomUUID());
    }

    @Test
    void endpoints_shouldReturn401And403_withoutAdminRole() throws Exception {
        mockMvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(BASE).with(user())).andExpect(status().isForbidden());
        mockMvc.perform(post(BASE).with(user()).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(BASE + "/{id}", UUID.randomUUID()).with(user()).contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isForbidden());
        verifyNoInteractions(optionService);
    }

    @Test
    void list_shouldReturnAllOptionsWithFloor_whenAdmin() throws Exception {
        given(optionService.listAll()).willReturn(List.of(option(UUID.randomUUID(), false)));

        mockMvc.perform(get(BASE).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("GIFT_CARD_UAH_500"))
                .andExpect(jsonPath("$[0].active").value(false))
                .andExpect(jsonPath("$[0].minPointsCost").value(11_875))
                .andExpect(jsonPath("$[0].impliedPointsPerUnit").value(26.0))
                .andExpect(jsonPath("$[0].faceValue").value(500.0));
    }

    @Test
    void create_shouldReturn201_whenValid() throws Exception {
        UUID id = UUID.randomUUID();
        given(optionService.create(eq(new UpsertRedemptionOptionRequest("GIFT_CARD_UAH_500", "Gift card", null,
                13_000L, new BigDecimal("500"), "UAH", "https://cdn.example.com/card.png", true, 1))))
                .willReturn(option(id, true));

        mockMvc.perform(post(BASE).with(admin()).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.pointsCost").value(13_000));
    }

    @Test
    void create_shouldReturn400ValidationFailed_whenRequiredFieldsMissing() throws Exception {
        mockMvc.perform(post(BASE).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\" \",\"title\":\"t\",\"pointsCost\":13000,\"faceValue\":500,"
                                + "\"faceCurrency\":\"UAH\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        mockMvc.perform(post(BASE).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"GIFT\",\"title\":\"t\",\"faceValue\":500,\"faceCurrency\":\"UAH\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        mockMvc.perform(post(BASE).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"GIFT\",\"title\":\"t\",\"pointsCost\":13000,\"faceCurrency\":\"UAH\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        verifyNoInteractions(optionService);
    }

    @Test
    void create_shouldMapDomainErrors() throws Exception {
        given(optionService.create(any()))
                .willThrow(new InvalidRequestException("points cost below the face-value floor of 11875"))
                .willThrow(new BelowMinRedemptionException("below minimum"))
                .willThrow(new RedemptionOptionAlreadyExistsException("exists"));

        create().andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        create().andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("BELOW_MIN_REDEMPTION"));
        create().andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("REDEMPTION_OPTION_ALREADY_EXISTS"));
    }

    @Test
    void update_shouldReturnUpdatedOption_andMapErrors() throws Exception {
        UUID id = UUID.randomUUID();
        given(optionService.update(eq(id), any())).willReturn(option(id, true))
                .willThrow(new InvalidRequestException("code is immutable"))
                .willThrow(new RedemptionOptionNotFoundException("not found"));

        update(id).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id.toString()));
        update(id).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        update(id).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("REDEMPTION_OPTION_NOT_FOUND"));
        mockMvc.perform(put(BASE + "/not-a-uuid").with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    private ResultActions create() throws Exception {
        return mockMvc.perform(post(BASE).with(admin()).contentType(MediaType.APPLICATION_JSON).content(BODY));
    }

    private ResultActions update(UUID id) throws Exception {
        return mockMvc.perform(put(BASE + "/{id}", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                .content(BODY));
    }

    private static AdminRedemptionOptionDto option(UUID id, boolean active) {
        return new AdminRedemptionOptionDto(id, "GIFT_CARD_UAH_500", "Gift card", null, 13_000,
                new BigDecimal("500.00"), "UAH", "https://cdn.example.com/card.png", active, 1, 11_875,
                new BigDecimal("26.00"), Instant.parse("2026-12-01T12:00:00Z"), Instant.parse("2026-12-01T12:00:00Z"));
    }

    private static RequestPostProcessor admin() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    private static RequestPostProcessor user() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"));
    }
}
