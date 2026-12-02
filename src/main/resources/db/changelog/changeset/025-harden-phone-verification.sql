--liquibase formatted sql
--changeset offerwall-mvp:025-harden-phone-verification
ALTER TABLE lottery.verification_codes ADD COLUMN phone_e164 VARCHAR(16) NULL;
ALTER TABLE lottery.verification_codes ADD COLUMN consumed_at TIMESTAMPTZ NULL;
CREATE INDEX idx_verification_codes_user_type_created ON lottery.verification_codes(user_id, type, created_at);
CREATE INDEX idx_verification_codes_phone_created ON lottery.verification_codes(phone_e164, created_at);

CREATE TABLE lottery.phone_verifications (
    id          UUID PRIMARY KEY,
    phone_e164  VARCHAR(16)  NOT NULL,
    user_id     UUID         NOT NULL REFERENCES lottery.users(id),
    method      VARCHAR(16)  NOT NULL,
    verified_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    verified_by UUID         NULL,           -- admin for method = ADMIN
    released_at TIMESTAMPTZ  NULL,
    released_by UUID         NULL,
    CONSTRAINT ck_phone_verifications_e164 CHECK (phone_e164 ~ '^\+[1-9][0-9]{7,14}$'),
    CONSTRAINT ck_phone_verifications_method CHECK (method IN ('OTP','ADMIN'))
);
CREATE UNIQUE INDEX ux_phone_verifications_active_phone ON lottery.phone_verifications(phone_e164) WHERE released_at IS NULL;
CREATE INDEX idx_phone_verifications_user ON lottery.phone_verifications(user_id);

-- All existing verifications came from the bypassable mock flow (2.16).
UPDATE lottery.user_onboardings SET phone_verified = FALSE WHERE phone_verified = TRUE;
