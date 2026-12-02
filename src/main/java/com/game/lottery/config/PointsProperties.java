package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Points economics ({@code app.points}, spec 3, 9.2).
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.points")
public class PointsProperties {

    /** Points per 1.00 unit of payout currency BEFORE margin (manual FX). Keys are ISO-4217 codes. */
    private Map<String, Long> pointsPerUnit = new LinkedHashMap<>();
    private BigDecimal minMargin = new BigDecimal("0.20");
    private BigDecimal maxMargin = new BigDecimal("0.50");
    private int minHoldDays = 7;
}
