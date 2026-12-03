--liquibase formatted sql
--changeset offerwall-mvp:021-1-conversions-and-events
CREATE TABLE lottery.postback_events (              -- raw diagnostic log; NOT used for dedup (may be purged, 5.12)
    id                 UUID PRIMARY KEY,
    network_id         UUID          NOT NULL REFERENCES lottery.advertiser_networks(id),
    received_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    remote_ip          VARCHAR(45)   NOT NULL,
    http_method        VARCHAR(8)    NOT NULL,
    raw_query          VARCHAR(2048) NULL,      -- redacted (7.6 step 7), truncated to the raw-log caps
    sampled            BOOLEAN       NOT NULL DEFAULT FALSE,   -- true = truncated row for rejected traffic
    user_agent         VARCHAR(512)  NULL,
    signature_valid    BOOLEAN       NULL,
    ip_allowed         BOOLEAN       NULL,
    event_kind         VARCHAR(16)   NULL,
    provider_event_key VARCHAR(160)  NULL,
    conversion_ref     VARCHAR(128)  NULL,
    processing_status  VARCHAR(32)   NOT NULL,
    error_message      VARCHAR(1000) NULL,
    conversion_id      UUID          NULL,      -- informational, no FK (raw log is purged independently)
    processed_at       TIMESTAMPTZ   NULL,
    CONSTRAINT ck_postback_events_kind CHECK (event_kind IS NULL OR event_kind IN
        ('CREDIT','REVERSAL','REINSTATEMENT','IGNORE','NEEDS_REVIEW')),
    CONSTRAINT ck_postback_events_status CHECK (processing_status IN ('RECEIVED','APPLIED','DUPLICATE','IGNORED',
        'NEEDS_REVIEW','UNKNOWN_USER','UNKNOWN_CLICK','UNMATCHED','REJECTED_IP','REJECTED_SIGNATURE','REJECTED_DISABLED',
        'INVALID_REQUEST','CONFIG_ERROR','INTERNAL_ERROR'))
);
CREATE INDEX idx_postback_events_received ON lottery.postback_events(received_at DESC);
CREATE INDEX idx_postback_events_status ON lottery.postback_events(processing_status, received_at DESC);
CREATE INDEX idx_postback_events_network ON lottery.postback_events(network_id, received_at DESC);

CREATE TABLE lottery.conversions (
    id                      UUID PRIMARY KEY,
    network_id              UUID NOT NULL REFERENCES lottery.advertiser_networks(id),
    user_id                 UUID NOT NULL REFERENCES lottery.users(id),
    offer_id                UUID NULL REFERENCES lottery.offers(id),
    click_id                UUID NULL REFERENCES lottery.clicks(click_id),
    external_txn_id         VARCHAR(128)  NOT NULL,     -- the conversion reference (BitLabs tx / GENERIC txn)
    external_offer_id       VARCHAR(128)  NULL,
    offer_name              VARCHAR(255)  NULL,         -- GENERIC: offer.title snapshot; BITLABS: NULL (not requested, 7.3)
    payout_amount           DECIMAL(19,4) NOT NULL,
    payout_currency         VARCHAR(3)    NOT NULL,
    margin_applied          DECIMAL(5,4)  NOT NULL,
    reward_points           BIGINT        NOT NULL,
    status                  VARCHAR(16)   NOT NULL,
    cycle                   INT           NOT NULL DEFAULT 0,
    hold_until              TIMESTAMPTZ   NOT NULL,
    approved_at             TIMESTAMPTZ   NULL,
    reversed_at             TIMESTAMPTZ   NULL,
    reversal_reason         VARCHAR(255)  NULL,
    clawback_points         BIGINT        NOT NULL DEFAULT 0,
    debt_points             BIGINT        NOT NULL DEFAULT 0,
    review_required         BOOLEAN       NOT NULL DEFAULT FALSE,   -- credited but frozen until an admin acts
    review_reason           VARCHAR(255)  NULL,
    review_dismissed_at     TIMESTAMPTZ   NULL,
    release_attempts        INT           NOT NULL DEFAULT 0,
    next_release_attempt_at TIMESTAMPTZ   NULL,
    last_release_error      VARCHAR(500)  NULL,
    version                 BIGINT        NOT NULL DEFAULT 0,
    created_at              TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at             TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by              UUID,
    modified_by             UUID,
    CONSTRAINT uk_conversions_network_txn UNIQUE (network_id, external_txn_id),
    CONSTRAINT ck_conversions_status CHECK (status IN ('PENDING','APPROVED','REVERSED','UNDER_REVIEW','REJECTED')),
    CONSTRAINT ck_conversions_points CHECK (reward_points >= 0),
    CONSTRAINT ck_conversions_payout CHECK (payout_amount >= 0),
    CONSTRAINT ck_conversions_clawback CHECK (clawback_points >= 0 AND debt_points >= 0),
    CONSTRAINT ck_conversions_review CHECK (NOT review_required OR status IN ('PENDING','APPROVED'))
);
CREATE INDEX idx_conversions_release ON lottery.conversions(hold_until, id) WHERE status = 'PENDING' AND review_required = FALSE;
CREATE INDEX idx_conversions_user_created ON lottery.conversions(user_id, created_at DESC);
CREATE INDEX idx_conversions_network_status ON lottery.conversions(network_id, status);
CREATE INDEX idx_conversions_click ON lottery.conversions(click_id) WHERE click_id IS NOT NULL;
CREATE INDEX idx_conversions_user_offer ON lottery.conversions(user_id, offer_id) WHERE offer_id IS NOT NULL;
CREATE INDEX idx_conversions_review_queue ON lottery.conversions(created_at) WHERE status = 'UNDER_REVIEW' OR review_required;

-- Durable, append-only provider/admin events per conversion reference. Dedup + ordering source of truth (7.6.2).
CREATE TABLE lottery.conversion_events (
    id                 UUID PRIMARY KEY,
    network_id         UUID          NOT NULL REFERENCES lottery.advertiser_networks(id),
    provider_event_key VARCHAR(160)  NOT NULL,   -- "<KIND>:<provider tx>" or "ADMIN:<uuid>"
    conversion_ref     VARCHAR(128)  NOT NULL,   -- = conversions.external_txn_id this event belongs to
    kind               VARCHAR(16)   NOT NULL,
    source             VARCHAR(16)   NOT NULL,
    signed_amount      DECIMAL(19,4) NULL,       -- as reported (scale 4); NULL if the provider sent none
    raw_type           VARCHAR(32)   NULL,       -- provider type/status value, informational
    postback_event_id  UUID          NULL,       -- informational, no FK
    created_by         UUID          NULL,       -- admin for source = ADMIN
    received_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uk_conversion_events_key UNIQUE (network_id, provider_event_key),
    CONSTRAINT ck_conversion_events_kind CHECK (kind IN ('CREDIT','REVERSAL','REINSTATEMENT')),
    CONSTRAINT ck_conversion_events_source CHECK (source IN ('POSTBACK','ADMIN'))
);
CREATE INDEX idx_conversion_events_ref ON lottery.conversion_events(network_id, conversion_ref, received_at, id);

CREATE TABLE lottery.conversion_status_history (
    id                    UUID PRIMARY KEY,
    conversion_id         UUID         NOT NULL REFERENCES lottery.conversions(id),
    from_status           VARCHAR(16)  NULL,
    to_status             VARCHAR(16)  NOT NULL,
    review_required       BOOLEAN      NOT NULL,
    cycle                 INT          NOT NULL,
    reason                VARCHAR(255) NULL,
    conversion_event_id   UUID         NULL,
    points_transaction_id UUID         NULL,
    actor_id              UUID         NULL,       -- NULL = system
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_conversion_status_history_conv ON lottery.conversion_status_history(conversion_id, created_at);

--changeset offerwall-mvp:021-2-conversion-events-immutable splitStatements:false
CREATE TRIGGER tr_conversion_events_immutable BEFORE UPDATE OR DELETE ON lottery.conversion_events
    FOR EACH ROW EXECUTE FUNCTION lottery.forbid_mutation();
CREATE TRIGGER tr_conversion_status_history_immutable BEFORE UPDATE OR DELETE ON lottery.conversion_status_history
    FOR EACH ROW EXECUTE FUNCTION lottery.forbid_mutation();
