--liquibase formatted sql
--changeset offerwall-mvp:020-create-networks-offers-clicks
CREATE TABLE lottery.advertiser_networks (
    id                        UUID PRIMARY KEY,
    code                      VARCHAR(32)   NOT NULL,
    name                      VARCHAR(120)  NOT NULL,
    adapter_type              VARCHAR(16)   NOT NULL,
    secret_ref                VARCHAR(32)   NOT NULL,
    allowed_ips               TEXT[]        NOT NULL DEFAULT '{}',
    payout_currency           VARCHAR(3)    NOT NULL DEFAULT 'USD',
    platform_margin           DECIMAL(5,4)  NOT NULL,
    hold_days                 INT           NOT NULL,
    max_payout_per_conversion DECIMAL(19,4) NOT NULL,
    postback_mode             VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE',   -- kill switch (7.6)
    active                    BOOLEAN       NOT NULL DEFAULT TRUE,       -- exposure to users only
    postback_config           JSONB         NULL,
    version                   BIGINT        NOT NULL DEFAULT 0,
    created_at                TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at               TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by                UUID,
    modified_by               UUID,
    CONSTRAINT uk_advertiser_networks_code UNIQUE (code),
    CONSTRAINT uk_advertiser_networks_secret_ref UNIQUE (secret_ref),
    CONSTRAINT ck_networks_code CHECK (code ~ '^[a-z0-9]{2,32}$'),
    CONSTRAINT ck_networks_secret_ref CHECK (secret_ref ~ '^[a-z0-9]{2,32}$'),
    CONSTRAINT ck_networks_adapter CHECK (adapter_type IN ('BITLABS','GENERIC')),
    CONSTRAINT ck_networks_currency CHECK (payout_currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_networks_margin CHECK (platform_margin >= 0 AND platform_margin < 1),
    CONSTRAINT ck_networks_hold CHECK (hold_days BETWEEN 1 AND 180),
    CONSTRAINT ck_networks_max_payout CHECK (max_payout_per_conversion > 0),
    CONSTRAINT ck_networks_postback_mode CHECK (postback_mode IN ('ACTIVE','QUARANTINE','DISABLED'))
);

CREATE TABLE lottery.offers (
    id                        UUID PRIMARY KEY,
    network_id                UUID          NOT NULL REFERENCES lottery.advertiser_networks(id),
    external_id               VARCHAR(128)  NOT NULL,
    title                     VARCHAR(255)  NOT NULL,
    description               TEXT          NULL,
    image_url                 VARCHAR(500)  NULL,
    tracking_url_template     VARCHAR(2048) NOT NULL,
    payout                    DECIMAL(19,4) NOT NULL,
    reward_points             BIGINT        NOT NULL,
    max_conversions_per_click INT           NOT NULL DEFAULT 1,
    max_conversions_per_user  INT           NULL,                       -- NULL = unlimited
    country_codes             TEXT[]        NOT NULL DEFAULT '{}',      -- empty = all countries
    active                    BOOLEAN       NOT NULL DEFAULT TRUE,
    sort_order                INT           NOT NULL DEFAULT 0,
    version                   BIGINT        NOT NULL DEFAULT 0,
    created_at                TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at               TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by                UUID,
    modified_by               UUID,
    CONSTRAINT uk_offers_network_external UNIQUE (network_id, external_id),
    CONSTRAINT ck_offers_payout CHECK (payout > 0),
    CONSTRAINT ck_offers_reward CHECK (reward_points > 0),
    CONSTRAINT ck_offers_caps CHECK (max_conversions_per_click BETWEEN 1 AND 100
                                     AND (max_conversions_per_user IS NULL OR max_conversions_per_user >= 1)),
    CONSTRAINT ck_offers_tracking CHECK (tracking_url_template LIKE 'https://%'
                                         AND position('{click_id}' IN tracking_url_template) > 0)
);
CREATE INDEX idx_offers_active_sort ON lottery.offers(active, sort_order);
CREATE INDEX idx_offers_network ON lottery.offers(network_id);

CREATE TABLE lottery.clicks (
    click_id             UUID PRIMARY KEY,            -- the value substituted into {click_id}
    user_id              UUID NOT NULL REFERENCES lottery.users(id),
    offer_id             UUID NOT NULL REFERENCES lottery.offers(id),
    network_id           UUID NOT NULL REFERENCES lottery.advertiser_networks(id),
    ip_hash              VARCHAR(64)  NULL,           -- hex HMAC-SHA256(pepper, ip); NULL if pepper not configured
    user_agent           VARCHAR(512) NULL,
    profile_country_code VARCHAR(2)   NULL,           -- user profile at click time, only if ^[A-Z]{2}$
    ip_country_code      VARCHAR(2)   NULL,           -- from app.clicks.geo-country-header, only if ^[A-Z]{2}$
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_clicks_user_created ON lottery.clicks(user_id, created_at DESC);
CREATE INDEX idx_clicks_offer_created ON lottery.clicks(offer_id, created_at DESC);

CREATE TABLE lottery.offerwall_identities (
    id           UUID PRIMARY KEY,
    user_id      UUID        NOT NULL REFERENCES lottery.users(id),
    network_id   UUID        NOT NULL REFERENCES lottery.advertiser_networks(id),
    external_uid VARCHAR(32) NOT NULL,                -- random 128-bit, base62, 22 chars; sent to the provider as uid
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    unlinked_at  TIMESTAMPTZ NULL,                    -- set on anonymisation (P1); callbacks then resolve to UNKNOWN_USER
    CONSTRAINT uk_offerwall_identities_user UNIQUE (user_id, network_id),
    CONSTRAINT uk_offerwall_identities_uid UNIQUE (network_id, external_uid),
    CONSTRAINT ck_offerwall_identities_uid CHECK (external_uid ~ '^[A-Za-z0-9]{22}$')
);
