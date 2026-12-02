package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Redemption rules ({@code app.redemption}, spec 8.2, 9.2).
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.redemption")
public class RedemptionProperties {

    private long minPoints = 5000;
    private boolean requirePhoneVerification = true;
    private int minAccountAgeDays = 45;
    private int maturedCreditAgeDays = 45;
    private BigDecimal minMaturedCreditShare = new BigDecimal("0.50");
    private long maxPointsPerDay = 50000;
    private long maxPointsPerWeek = 100000;
    /** Points per 1.00 unit of face currency; option price floor (spec 9.2). */
    private Map<String, Long> faceValuePointsPerUnit = new LinkedHashMap<>();
    private BigDecimal priceTolerance = new BigDecimal("0.05");
}
