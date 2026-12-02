package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Feature flags for the frozen legacy money features ({@code app.features.legacy}). All default to {@code false}:
 * deposits, withdrawals, payment methods, the simulated bank job, paid/free competition entry and currency rewards
 * from tasks are switched off. Existing balances are frozen, not migrated.
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.features.legacy")
public class LegacyFeatureProperties {

    private boolean depositsEnabled = false;
    private boolean withdrawalsEnabled = false;
    private boolean paymentMethodsEnabled = false;
    private boolean bankSimulationEnabled = false;
    private boolean paidCompetitionsEnabled = false;
    private boolean freeCompetitionsEnabled = false;
    private boolean taskCurrencyRewardsEnabled = false;
}
