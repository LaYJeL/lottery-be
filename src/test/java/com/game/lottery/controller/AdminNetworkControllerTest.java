package com.game.lottery.controller;

import com.game.lottery.dto.admin.AdminNetworkDto;
import com.game.lottery.dto.admin.CreateNetworkRequest;
import com.game.lottery.dto.admin.NetworkStatsDto;
import com.game.lottery.dto.admin.UpdateNetworkRequest;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.NetworkAlreadyExistsException;
import com.game.lottery.exception.NetworkNotFoundException;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.network.NetworkAdminService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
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
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(AdminNetworkController.class)
class AdminNetworkControllerTest {

    private static final String CREATE_BODY = """
            {"code":"admitad","name":"Admitad","adapterType":"GENERIC","secretRef":"admitad","allowedIps":[],
             "payoutCurrency":"USD","platformMargin":0.3,"holdDays":7,"maxPayoutPerConversion":50.0,
             "postbackMode":"ACTIVE","active":true,
             "postbackConfig":{"clickIdParam":"click_id","txnIdParam":"txn_id","payoutParam":"payout",
               "currencyParam":null,"statusParam":"status","approvedValues":["approved"],"pendingValues":[],
               "reversedValues":["rejected"],"signatureMode":"HMAC_SHA256","signatureParam":"sig","redactParams":[]}}
            """;
    private static final String UPDATE_BODY = """
            {"name":"BitLabs","secretRef":"bitlabs","allowedIps":["18.199.243.90"],"payoutCurrency":"USD",
             "platformMargin":0.3,"holdDays":30,"maxPayoutPerConversion":20.0,"postbackMode":"DISABLED",
             "active":true,"postbackConfig":null}
            """;

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private NetworkAdminService networkAdminService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    private final UUID adminId = UUID.randomUUID();
    private final UUID networkId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(adminId);
    }

    @Test
    void list_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(get("/api/v1/admin/networks")).andExpect(status().isUnauthorized());
    }

    @Test
    void list_shouldReturn403_whenNotAdmin() throws Exception {
        mockMvc.perform(get("/api/v1/admin/networks").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(networkAdminService);
    }

    @Test
    void list_shouldReturnNetworks_whenAdmin() throws Exception {
        given(networkAdminService.list()).willReturn(List.of(dto(NetworkPostbackMode.ACTIVE)));

        mockMvc.perform(get("/api/v1/admin/networks").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(networkId.toString()))
                .andExpect(jsonPath("$[0].code").value("bitlabs"))
                .andExpect(jsonPath("$[0].adapterType").value("BITLABS"))
                .andExpect(jsonPath("$[0].secretConfigured").value(true))
                .andExpect(jsonPath("$[0].allowedIps[0]").value("18.199.243.90"))
                .andExpect(jsonPath("$[0].platformMargin").value(0.3))
                .andExpect(jsonPath("$[0].holdDays").value(30))
                .andExpect(jsonPath("$[0].postbackConfig").isEmpty())
                .andExpect(jsonPath("$[0].postbackUrlExample").isEmpty())
                .andExpect(jsonPath("$[0].stats.conversions90d").value(412))
                .andExpect(jsonPath("$[0].stats.reversed90d").value(9))
                .andExpect(jsonPath("$[0].stats.reversalRate90d").value(0.0218));
    }

    @Test
    void create_shouldReturn201_whenAdminAndValid() throws Exception {
        given(networkAdminService.create(any(CreateNetworkRequest.class))).willReturn(dto(NetworkPostbackMode.ACTIVE));

        mockMvc.perform(post("/api/v1/admin/networks").contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY)
                        .with(admin()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("bitlabs"));
    }

    @Test
    void create_shouldReturn400ValidationFailed_whenRequiredFieldMissing() throws Exception {
        mockMvc.perform(post("/api/v1/admin/networks").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"admitad\"}").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        verifyNoInteractions(networkAdminService);
    }

    @Test
    void create_shouldReturn400ValidationFailed_whenServiceRejects() throws Exception {
        given(networkAdminService.create(any(CreateNetworkRequest.class)))
                .willThrow(new InvalidRequestException("platformMargin must be between 0.20 and 0.50"));

        mockMvc.perform(post("/api/v1/admin/networks").contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY)
                        .with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("platformMargin must be between 0.20 and 0.50"));
    }

    @Test
    void create_shouldReturn409_whenCodeExists() throws Exception {
        given(networkAdminService.create(any(CreateNetworkRequest.class)))
                .willThrow(new NetworkAlreadyExistsException("exists"));

        mockMvc.perform(post("/api/v1/admin/networks").contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY)
                        .with(admin()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("NETWORK_ALREADY_EXISTS"));
    }

    @Test
    void update_shouldReturn200_whenAdmin() throws Exception {
        given(networkAdminService.update(eq(networkId), any(UpdateNetworkRequest.class)))
                .willReturn(dto(NetworkPostbackMode.DISABLED));

        mockMvc.perform(put("/api/v1/admin/networks/" + networkId).contentType(MediaType.APPLICATION_JSON)
                        .content(UPDATE_BODY).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.postbackMode").value("DISABLED"));
    }

    @Test
    void update_shouldReturn404_whenNetworkMissing() throws Exception {
        given(networkAdminService.update(eq(networkId), any(UpdateNetworkRequest.class)))
                .willThrow(new NetworkNotFoundException("missing"));

        mockMvc.perform(put("/api/v1/admin/networks/" + networkId).contentType(MediaType.APPLICATION_JSON)
                        .content(UPDATE_BODY).with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NETWORK_NOT_FOUND"));
    }

    @Test
    void update_shouldReturn400InvalidParameter_whenIdNotUuid() throws Exception {
        mockMvc.perform(put("/api/v1/admin/networks/not-a-uuid").contentType(MediaType.APPLICATION_JSON)
                        .content(UPDATE_BODY).with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    private AdminNetworkDto dto(NetworkPostbackMode mode) {
        return new AdminNetworkDto(networkId, "bitlabs", "BitLabs", NetworkAdapterType.BITLABS, "bitlabs", true,
                List.of("18.199.243.90"), "USD", new BigDecimal("0.3000"), 30, new BigDecimal("20.0000"), mode, true,
                null, "https://api.example.com/api/public/postback/bitlabs", null,
                new NetworkStatsDto(412, 9, new BigDecimal("0.0218")), Instant.parse("2026-12-01T10:00:00Z"),
                Instant.parse("2026-12-02T10:00:00Z"));
    }

    private static RequestPostProcessor admin() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ROLE_ADMIN"));
    }
}
