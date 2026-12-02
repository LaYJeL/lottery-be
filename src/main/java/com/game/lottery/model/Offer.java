package com.game.lottery.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A direct affiliate offer of a GENERIC network (spec 5.4). The tracking URL and payout are never exposed to users.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "offers", schema = "lottery")
public class Offer extends Auditable {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "network_id", nullable = false, updatable = false)
    private AdvertiserNetwork network;

    @Column(name = "external_id", nullable = false, length = 128, updatable = false)
    private String externalId;

    @Column(name = "title", nullable = false, length = 255)
    private String title;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "image_url", length = 500)
    private String imageUrl;

    /** {@code https://} URL containing the {@code {click_id}} placeholder. */
    @Column(name = "tracking_url_template", nullable = false, length = 2048)
    private String trackingUrlTemplate;

    @Column(name = "payout", nullable = false, precision = 19, scale = 4)
    private BigDecimal payout;

    @Column(name = "reward_points", nullable = false)
    private long rewardPoints;

    @Column(name = "max_conversions_per_click", nullable = false)
    @Builder.Default
    private int maxConversionsPerClick = 1;

    /** {@code null} = unlimited. */
    @Column(name = "max_conversions_per_user")
    private Integer maxConversionsPerUser;

    /** ISO-3166 alpha-2 codes; empty = all countries. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "country_codes", nullable = false, columnDefinition = "text[]")
    @Builder.Default
    private List<String> countryCodes = new ArrayList<>();

    @Column(name = "active", nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(name = "sort_order", nullable = false)
    @Builder.Default
    private int sortOrder = 0;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;
}
