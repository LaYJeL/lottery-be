--liquibase formatted sql
--changeset offerwall-mvp:027-seed-bitlabs-network
INSERT INTO lottery.advertiser_networks
    (id, code, name, adapter_type, secret_ref, allowed_ips, payout_currency, platform_margin, hold_days,
     max_payout_per_conversion, postback_mode, active, postback_config)
VALUES
    (gen_random_uuid(), 'bitlabs', 'BitLabs', 'BITLABS', 'bitlabs',
     '{20.76.54.40/29,18.199.243.90,18.157.62.114,18.193.24.206}', 'USD', 0.3000, 30, 20.0000, 'ACTIVE', TRUE, NULL);
