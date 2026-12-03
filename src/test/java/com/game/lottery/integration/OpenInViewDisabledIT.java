package com.game.lottery.integration;

import com.game.lottery.enums.CompetitionStatus;
import com.game.lottery.enums.CompetitionType;
import com.game.lottery.enums.PaymentMethodType;
import com.game.lottery.enums.TransactionStatus;
import com.game.lottery.enums.TransactionType;
import com.game.lottery.model.Competition;
import com.game.lottery.model.CompetitionEntry;
import com.game.lottery.model.PaymentMethod;
import com.game.lottery.model.Transaction;
import com.game.lottery.model.User;
import com.game.lottery.model.Wallet;
import com.game.lottery.repository.CompetitionEntryRepository;
import com.game.lottery.repository.CompetitionRepository;
import com.game.lottery.repository.PaymentMethodRepository;
import com.game.lottery.repository.TransactionRepository;
import com.game.lottery.repository.UserRepository;
import com.game.lottery.repository.WalletRepository;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code spring.jpa.open-in-view=false}: no EntityManager is bound to the web request, so every endpoint must load
 * what it renders inside its own transaction. Smoke-tests the read endpoints (legacy and new) that render entity
 * associations, for a freshly provisioned user and an admin; a lazy load outside a transaction would answer 500.
 */
class OpenInViewDisabledIT extends IntegrationTestBase {

    @Autowired
    private Environment environment;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private CompetitionRepository competitionRepository;
    @Autowired
    private CompetitionEntryRepository competitionEntryRepository;
    @Autowired
    private WalletRepository walletRepository;
    @Autowired
    private PaymentMethodRepository paymentMethodRepository;
    @Autowired
    private TransactionRepository transactionRepository;

    @Test
    void openInView_shouldBeDisabled() {
        assertThat(environment.getProperty("spring.jpa.open-in-view")).isEqualTo("false");
    }

    @Test
    void userEndpoints_shouldRenderWithoutOpenSession_whenUserProvisioned() throws Exception {
        UUID user = UUID.randomUUID();

        mockMvc.perform(put("/api/v1/users/me").with(userJwt(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"firstName\":\"Ada\",\"country\":\"UA\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/users/me").with(userJwt(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(user.toString()))
                .andExpect(jsonPath("$.firstName").value("Ada"))
                .andExpect(jsonPath("$.onboardingStatus.countryPresent").value(true));
        mockMvc.perform(get("/api/v1/tasks").with(userJwt(user))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/competitions").with(userJwt(user))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/competitions/my-entries").with(userJwt(user))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/wallet").with(userJwt(user))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/wallet/transactions").with(userJwt(user))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/points/balance").with(userJwt(user))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/points/ledger").with(userJwt(user))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/points/conversions").with(userJwt(user))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/offers").with(userJwt(user))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/redemption-options").with(userJwt(user))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/redemptions/eligibility").with(userJwt(user))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/redemptions").with(userJwt(user))).andExpect(status().isOk());
    }

    @Test
    void legacyLists_shouldRenderLazyAssociations_whenRowsExist() throws Exception {
        UUID user = UUID.randomUUID();
        mockMvc.perform(get("/api/v1/wallet").with(userJwt(user))).andExpect(status().isOk()); // provisions + wallet
        String title = "OSIV IT " + UUID.randomUUID();
        transactionTemplate.executeWithoutResult(status -> {
            User owner = userRepository.findById(user).orElseThrow();
            Competition competition = competitionRepository.save(Competition.builder()
                    .title(title)
                    .type(CompetitionType.values()[0])
                    .entryFee(BigDecimal.ZERO)
                    .status(CompetitionStatus.ACTIVE)
                    .build());
            competitionEntryRepository.save(CompetitionEntry.builder()
                    .competition(competition)
                    .user(owner.getProfile())
                    .build());
            PaymentMethod card = paymentMethodRepository.save(PaymentMethod.builder()
                    .user(owner)
                    .type(PaymentMethodType.CREDIT_CARD)
                    .label("Visa 4242")
                    .identifier("****4242")
                    .build());
            Wallet wallet = walletRepository.findByUserId(user).orElseThrow();
            transactionRepository.save(Transaction.builder()
                    .wallet(wallet)
                    .type(TransactionType.DEPOSIT)
                    .amount(new BigDecimal("10.00"))
                    .status(TransactionStatus.COMPLETED)
                    .paymentMethod(card)
                    .build());
        });

        mockMvc.perform(get("/api/v1/competitions/my-entries").with(userJwt(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].competitionTitle").value(title));
        mockMvc.perform(get("/api/v1/wallet/transactions").with(userJwt(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].paymentMethodLabel").value("Visa 4242"));
    }

    @Test
    void adminEndpoints_shouldRenderWithoutOpenSession() throws Exception {
        UUID admin = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/admin/tasks").with(adminJwt(admin))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/admin/networks").with(adminJwt(admin))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/admin/offers").with(adminJwt(admin))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/admin/redemption-options").with(adminJwt(admin))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/admin/redemptions").with(adminJwt(admin))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/admin/conversions").with(adminJwt(admin))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/admin/postbacks").with(adminJwt(admin))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/admin/audit-log").with(adminJwt(admin))).andExpect(status().isOk());
    }
}
