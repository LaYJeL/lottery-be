--liquibase formatted sql
--changeset offerwall-mvp:024-1-create-admin-audit-log
CREATE TABLE lottery.admin_audit_log (
    id           UUID PRIMARY KEY,
    actor_id     UUID         NOT NULL,
    action       VARCHAR(64)  NOT NULL,
    entity_type  VARCHAR(40)  NOT NULL,      -- NETWORK | OFFER | REDEMPTION_OPTION | REDEMPTION | CONVERSION | USER
    entity_id    UUID         NULL,
    before_state JSONB        NULL,
    after_state  JSONB        NULL,
    reason       VARCHAR(500) NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_admin_audit_entity ON lottery.admin_audit_log(entity_type, entity_id, created_at DESC);
CREATE INDEX idx_admin_audit_created ON lottery.admin_audit_log(created_at DESC);

--changeset offerwall-mvp:024-2-admin-audit-log-immutable splitStatements:false
CREATE TRIGGER tr_admin_audit_log_immutable BEFORE UPDATE OR DELETE ON lottery.admin_audit_log
    FOR EACH ROW EXECUTE FUNCTION lottery.forbid_mutation();
