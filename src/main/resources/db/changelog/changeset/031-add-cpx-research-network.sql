--liquibase formatted sql
--changeset offerwall-mvp:031-add-cpx-research-network
ALTER TABLE lottery.advertiser_networks DROP CONSTRAINT ck_networks_adapter;
ALTER TABLE lottery.advertiser_networks ADD CONSTRAINT ck_networks_adapter
    CHECK (adapter_type IN ('BITLABS','GENERIC','CPX_RESEARCH'));

-- Hidden from users until CPX_ENABLED=true, CPX_APP_ID and CPX_SECURE_HASH are set. QUARANTINE: credits wait for an
-- admin until the postback format is checked against the CPX publisher portal (IMPLEMENTATION_NOTES.md, "Stage 3").
INSERT INTO lottery.advertiser_networks
    (id, code, name, adapter_type, secret_ref, allowed_ips, payout_currency, platform_margin, hold_days,
     max_payout_per_conversion, postback_mode, active, postback_config)
VALUES
    (gen_random_uuid(), 'cpxresearch', 'CPX Research', 'CPX_RESEARCH', 'cpxresearch',
     '{188.40.3.73,157.90.97.92,2a01:4f8:d0a:30ff::2}', 'USD', 0.3000, 30, 20.0000, 'QUARANTINE', TRUE, NULL);
