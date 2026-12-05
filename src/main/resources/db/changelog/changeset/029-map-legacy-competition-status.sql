--liquibase formatted sql
--changeset offerwall-mvp:029-map-legacy-competition-status
-- The legacy seed changesets 013 and 016 inserted past competitions (end_time in 2025) with status 'COMPLETED'.
-- CompetitionStatus has never had that value (DRAFT, ACTIVE, ENDED, CANCELLED; the frontend type is the same), so
-- Hibernate failed on every query that loaded such a row (GET /api/v1/admin/competitions answered 500). 'COMPLETED'
-- meant "over", which is ENDED. Data fix only: no draw or winner logic reads this column.
UPDATE lottery.competitions SET status = 'ENDED' WHERE status = 'COMPLETED';
