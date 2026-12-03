--liquibase formatted sql
--changeset offerwall-mvp:028-index-conversion-events-received-at
-- The nightly re-match sweep and the unmatched-events gauge (7.6.3) filter conversion_events by received_at only
CREATE INDEX idx_conversion_events_received_at ON lottery.conversion_events(received_at);
