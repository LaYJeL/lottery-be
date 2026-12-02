--liquibase formatted sql
--changeset offerwall-mvp:022-create-redemptions
CREATE TABLE lottery.redemption_options (
    id            UUID PRIMARY KEY,
    code          VARCHAR(64)   NOT NULL,
    title         VARCHAR(255)  NOT NULL,
    description   TEXT          NULL,
    points_cost   BIGINT        NOT NULL,
    face_value    DECIMAL(19,2) NOT NULL,
    face_currency VARCHAR(3)    NOT NULL,
    image_url     VARCHAR(500)  NULL,
    active        BOOLEAN       NOT NULL DEFAULT FALSE,
    sort_order    INT           NOT NULL DEFAULT 0,
    version       BIGINT        NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by    UUID,
    modified_by   UUID,
    CONSTRAINT uk_redemption_options_code UNIQUE (code),
    CONSTRAINT ck_redemption_options_code CHECK (code ~ '^[A-Z0-9_]{2,64}$'),
    CONSTRAINT ck_redemption_options_cost CHECK (points_cost > 0),
    CONSTRAINT ck_redemption_options_face CHECK (face_value > 0),
    CONSTRAINT ck_redemption_options_currency CHECK (face_currency ~ '^[A-Z]{3}$')
);

CREATE TABLE lottery.redemption_requests (
    id                    UUID PRIMARY KEY,
    user_id               UUID          NOT NULL REFERENCES lottery.users(id),
    option_id             UUID          NOT NULL REFERENCES lottery.redemption_options(id),
    points_cost           BIGINT        NOT NULL,      -- snapshot
    face_value            DECIMAL(19,2) NOT NULL,      -- snapshot
    face_currency         VARCHAR(3)    NOT NULL,      -- snapshot
    status                VARCHAR(16)   NOT NULL,
    voucher_code          VARCHAR(512)  NULL,          -- sensitive: never logged, masked in lists (9.2)
    fulfillment_reference VARCHAR(255)  NULL,
    rejection_reason      VARCHAR(500)  NULL,
    admin_note            VARCHAR(1000) NULL,
    decided_by            UUID          NULL,
    decided_at            TIMESTAMPTZ   NULL,
    reserve_txn_id        UUID          NULL REFERENCES lottery.points_transactions(id),
    settle_txn_id         UUID          NULL REFERENCES lottery.points_transactions(id),
    version               BIGINT        NOT NULL DEFAULT 0,
    created_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at           TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by            UUID,
    modified_by           UUID,
    CONSTRAINT ck_redemption_requests_status CHECK (status IN ('PENDING','APPROVED','REJECTED','CANCELLED')),
    CONSTRAINT ck_redemption_requests_cost CHECK (points_cost > 0),
    CONSTRAINT ck_redemption_requests_not_self CHECK (decided_by IS NULL OR decided_by <> user_id)
);
CREATE UNIQUE INDEX ux_redemptions_one_pending_per_user ON lottery.redemption_requests(user_id) WHERE status = 'PENDING';
CREATE INDEX idx_redemptions_user_created ON lottery.redemption_requests(user_id, created_at DESC);
CREATE INDEX idx_redemptions_status_created ON lottery.redemption_requests(status, created_at);
