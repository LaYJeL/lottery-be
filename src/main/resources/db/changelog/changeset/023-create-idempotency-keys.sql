--liquibase formatted sql
--changeset offerwall-mvp:023-create-idempotency-keys
CREATE TABLE lottery.idempotency_keys (
    id                  UUID PRIMARY KEY,
    user_id             UUID         NOT NULL REFERENCES lottery.users(id),
    scope               VARCHAR(64)  NOT NULL,      -- e.g. 'REDEMPTION_CREATE'
    idem_key            VARCHAR(128) NOT NULL,
    request_fingerprint VARCHAR(64)  NOT NULL,      -- hex SHA-256 of canonical request
    status              VARCHAR(16)  NOT NULL,
    response_status     INT          NULL,
    response_body       TEXT         NULL,          -- JSON of the response DTO
    response_location   VARCHAR(255) NULL,          -- Location header to replay
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at          TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uk_idempotency_keys UNIQUE (user_id, scope, idem_key),
    CONSTRAINT ck_idempotency_status CHECK (status IN ('IN_PROGRESS','COMPLETED'))
);
CREATE INDEX idx_idempotency_keys_expires ON lottery.idempotency_keys(expires_at);
