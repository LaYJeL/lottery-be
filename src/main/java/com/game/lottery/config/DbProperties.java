package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Database behaviour settings ({@code app.db}).
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.db")
public class DbProperties {

    /** {@code SET LOCAL lock_timeout} applied at the start of every locking transaction. */
    private Duration lockTimeout = Duration.ofSeconds(5);
}
