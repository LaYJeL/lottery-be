package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Application security settings ({@code app.security}). Not to be confused with Spring Boot's own
 * {@code spring.security} properties.
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.security")
public class SecurityProperties {

    /** Maximum age of the access token's {@code auth_time} for sensitive operations (redemption, phone change). */
    private Duration reauthMaxAge = Duration.ofMinutes(5);
}
