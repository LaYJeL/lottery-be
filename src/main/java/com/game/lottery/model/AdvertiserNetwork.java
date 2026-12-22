package com.game.lottery.model;

import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.NetworkPostbackMode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * An offerwall/affiliate network that reports conversions via S2S postbacks (spec 5.4). {@code postbackMode} is the
 * revenue kill switch; {@code active} only controls exposure of offers/offerwall to users.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "advertiser_networks", schema = "lottery")
public class AdvertiserNetwork extends Auditable {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "code", nullable = false, length = 32, updatable = false)
    private String code;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "adapter_type", nullable = false, length = 16, updatable = false)
    private NetworkAdapterType adapterType;

    /** Key of {@code app.networks.secrets}; the secret itself is never stored in the database. */
    @Column(name = "secret_ref", nullable = false, length = 32)
    private String secretRef;

    /** Literal IPv4/IPv6 addresses or CIDR ranges; empty = any source IP. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "allowed_ips", nullable = false, columnDefinition = "text[]")
    @Builder.Default
    private List<String> allowedIps = new ArrayList<>();

    @Column(name = "payout_currency", nullable = false, length = 3)
    private String payoutCurrency;

    @Column(name = "platform_margin", nullable = false, precision = 5, scale = 4)
    private BigDecimal platformMargin;

    @Column(name = "hold_days", nullable = false)
    private int holdDays;

    @Column(name = "max_payout_per_conversion", nullable = false, precision = 19, scale = 4)
    private BigDecimal maxPayoutPerConversion;

    @Enumerated(EnumType.STRING)
    @Column(name = "postback_mode", nullable = false, length = 16)
    @Builder.Default
    private NetworkPostbackMode postbackMode = NetworkPostbackMode.ACTIVE;

    @Column(name = "active", nullable = false)
    @Builder.Default
    private boolean active = true;

    /** GENERIC networks only; {@code null} for the offerwall adapters. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "postback_config", columnDefinition = "jsonb")
    private GenericPostbackConfig postbackConfig;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;
}
