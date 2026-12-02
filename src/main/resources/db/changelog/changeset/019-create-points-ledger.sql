--liquibase formatted sql

--changeset offerwall-mvp:019-1-points-ledger-tables
CREATE TABLE lottery.points_accounts (
    id          UUID PRIMARY KEY,
    user_id     UUID NULL REFERENCES lottery.users(id),
    type        VARCHAR(32) NOT NULL,
    balance     BIGINT NOT NULL DEFAULT 0,
    version     BIGINT NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    modified_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_points_accounts_type CHECK (type IN ('USER_PENDING','USER_AVAILABLE','USER_REDEEM_RESERVED','USER_DEBT',
                                                     'SYSTEM_ISSUANCE','SYSTEM_REDEMPTION_PAYOUT')),
    CONSTRAINT ck_points_accounts_owner CHECK (
        (type IN ('USER_PENDING','USER_AVAILABLE','USER_REDEEM_RESERVED','USER_DEBT') AND user_id IS NOT NULL)
        OR (type IN ('SYSTEM_ISSUANCE','SYSTEM_REDEMPTION_PAYOUT') AND user_id IS NULL)),
    CONSTRAINT ck_points_accounts_balance_sign CHECK (
        (type IN ('USER_PENDING','USER_AVAILABLE','USER_REDEEM_RESERVED') AND balance >= 0)
        OR (type = 'USER_DEBT' AND balance <= 0)
        OR (type IN ('SYSTEM_ISSUANCE','SYSTEM_REDEMPTION_PAYOUT') AND balance = 0)),
    CONSTRAINT uk_points_accounts_user_type UNIQUE (user_id, type)
);
CREATE UNIQUE INDEX ux_points_accounts_system_type ON lottery.points_accounts(type) WHERE user_id IS NULL;

CREATE TABLE lottery.points_transactions (
    id              UUID PRIMARY KEY,
    type            VARCHAR(40) NOT NULL,
    reference_type  VARCHAR(32) NOT NULL,
    reference_id    UUID NOT NULL,
    idempotency_key VARCHAR(160) NOT NULL,
    description     VARCHAR(255),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_by      UUID NULL,
    CONSTRAINT uk_points_transactions_idem UNIQUE (idempotency_key),
    CONSTRAINT ck_points_transactions_type CHECK (type IN ('CONVERSION_PENDING_CREDIT','CONVERSION_RELEASE',
        'CONVERSION_REVERSAL_PENDING','CONVERSION_REVERSAL_CLAWBACK','CONVERSION_REINSTATE_CREDIT',
        'REDEMPTION_RESERVE','REDEMPTION_FULFILL','REDEMPTION_RELEASE')),
    CONSTRAINT ck_points_transactions_ref CHECK (reference_type IN ('CONVERSION','REDEMPTION'))
);
CREATE INDEX idx_points_transactions_reference ON lottery.points_transactions(reference_type, reference_id);

CREATE TABLE lottery.points_ledger_entries (
    id             UUID PRIMARY KEY,
    transaction_id UUID NOT NULL REFERENCES lottery.points_transactions(id),
    account_id     UUID NOT NULL REFERENCES lottery.points_accounts(id),
    amount         BIGINT NOT NULL,
    balance_after  BIGINT NULL,          -- set for user accounts, NULL for system accounts
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_points_entries_amount_nonzero CHECK (amount <> 0),
    CONSTRAINT uk_points_entries_txn_account UNIQUE (transaction_id, account_id)
);
CREATE INDEX idx_points_entries_account_created ON lottery.points_ledger_entries(account_id, created_at DESC);

--changeset offerwall-mvp:019-2-points-ledger-triggers splitStatements:false
CREATE OR REPLACE FUNCTION lottery.forbid_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'Table % is append-only', TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER tr_points_entries_immutable BEFORE UPDATE OR DELETE ON lottery.points_ledger_entries
    FOR EACH ROW EXECUTE FUNCTION lottery.forbid_mutation();
CREATE TRIGGER tr_points_transactions_immutable BEFORE UPDATE OR DELETE ON lottery.points_transactions
    FOR EACH ROW EXECUTE FUNCTION lottery.forbid_mutation();

CREATE OR REPLACE FUNCTION lottery.check_points_txn_balanced() RETURNS trigger AS $$
DECLARE
    s BIGINT;
    c INT;
BEGIN
    SELECT COALESCE(SUM(amount), 0), COUNT(*) INTO s, c
      FROM lottery.points_ledger_entries WHERE transaction_id = NEW.transaction_id;
    IF s <> 0 OR c < 2 THEN
        RAISE EXCEPTION 'Unbalanced points transaction % (sum=%, entries=%)', NEW.transaction_id, s, c;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER tr_points_entries_balanced
    AFTER INSERT ON lottery.points_ledger_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION lottery.check_points_txn_balanced();

--changeset offerwall-mvp:019-3-seed-system-accounts
INSERT INTO lottery.points_accounts (id, user_id, type, balance) VALUES
    ('00000000-0000-0000-0000-000000000001', NULL, 'SYSTEM_ISSUANCE', 0),
    ('00000000-0000-0000-0000-000000000002', NULL, 'SYSTEM_REDEMPTION_PAYOUT', 0);
