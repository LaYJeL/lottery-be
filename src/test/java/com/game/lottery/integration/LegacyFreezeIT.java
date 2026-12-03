package com.game.lottery.integration;

import com.game.lottery.enums.CompetitionStatus;
import com.game.lottery.enums.CompetitionType;
import com.game.lottery.model.Competition;
import com.game.lottery.repository.CompetitionRepository;
import com.game.lottery.service.BankSimulationService;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Legacy money features are frozen by default (spec 4.1–4.2): no simulated bank job, and every money-moving legacy
 * endpoint answers 403 FEATURE_DISABLED. Read endpoints keep working.
 */
class LegacyFreezeIT extends IntegrationTestBase {

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private CompetitionRepository competitionRepository;

    @Test
    void context_shouldNotContainBankSimulationService_whenFlagOff() {
        assertThat(applicationContext.getBeanNamesForType(BankSimulationService.class)).isEmpty();
    }

    @Test
    void deposit_shouldReturnFeatureDisabled() throws Exception {
        mockMvc.perform(post("/api/v1/wallet/deposit").with(userJwt(UUID.randomUUID()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 10.00}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FEATURE_DISABLED"))
                .andExpect(jsonPath("$.message").value("Feature disabled: deposits"));
    }

    @Test
    void withdraw_shouldReturnFeatureDisabled() throws Exception {
        mockMvc.perform(post("/api/v1/wallet/withdraw").with(userJwt(UUID.randomUUID()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 10.00}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FEATURE_DISABLED"))
                .andExpect(jsonPath("$.message").value("Feature disabled: withdrawals"));
    }

    @Test
    void addPaymentMethod_shouldReturnFeatureDisabled() throws Exception {
        mockMvc.perform(post("/api/v1/wallet/payment-methods").with(userJwt(UUID.randomUUID()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\": \"CREDIT_CARD\", \"identifier\": \"4242\", \"label\": \"card\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FEATURE_DISABLED"))
                .andExpect(jsonPath("$.message").value("Feature disabled: payment-methods"));
    }

    @Test
    void joinCompetition_shouldReturnFeatureDisabled_whenCompetitionIsPaid() throws Exception {
        Competition paid = saveActiveCompetition(new BigDecimal("5.00"));

        mockMvc.perform(post("/api/v1/competitions/{id}/join", paid.getId()).with(userJwt(UUID.randomUUID())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FEATURE_DISABLED"));
    }

    @Test
    void joinCompetition_shouldReturnFeatureDisabled_whenCompetitionIsFree() throws Exception {
        Competition free = saveActiveCompetition(BigDecimal.ZERO);

        mockMvc.perform(post("/api/v1/competitions/{id}/join", free.getId()).with(userJwt(UUID.randomUUID())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FEATURE_DISABLED"));
    }

    @Test
    void walletSummary_shouldStillBeReadable() throws Exception {
        mockMvc.perform(get("/api/v1/wallet").with(userJwt(UUID.randomUUID())))
                .andExpect(status().isOk());
    }

    private Competition saveActiveCompetition(BigDecimal entryFee) {
        return competitionRepository.save(Competition.builder()
                .title("Legacy freeze IT " + UUID.randomUUID())
                .type(CompetitionType.values()[0])
                .entryFee(entryFee)
                .status(CompetitionStatus.ACTIVE)
                .build());
    }
}
