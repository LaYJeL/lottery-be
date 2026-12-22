--liquibase formatted sql
--changeset gamification:030-1-create-user-streaks
-- One row per user, updated by the daily check-in (one atomic upsert). Days are calendar days in app.gamification.zone.
CREATE TABLE lottery.user_streaks (
    user_id          UUID        PRIMARY KEY REFERENCES lottery.users(id),
    current_streak   INT         NOT NULL,      -- as of last_check_in_on; it has ended once that day is before yesterday
    longest_streak   INT         NOT NULL,
    last_check_in_on DATE        NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    modified_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_user_streaks_counts CHECK (current_streak >= 1 AND longest_streak >= current_streak)
);

--changeset gamification:030-2-add-conversion-bonus
-- reward_points stays the total that is credited, released and reversed; bonus_points is the part of it that comes from
-- the user's level and streak. Rate, level and streak are snapshots taken when the conversion was created (audit).
ALTER TABLE lottery.conversions
    ADD COLUMN bonus_rate       DECIMAL(5,4) NOT NULL DEFAULT 0,
    ADD COLUMN bonus_points     BIGINT       NOT NULL DEFAULT 0,
    ADD COLUMN level_at_credit  VARCHAR(16)  NULL,             -- NULL: created before levels existed
    ADD COLUMN streak_at_credit INT          NULL,
    ADD CONSTRAINT ck_conversions_bonus CHECK (bonus_rate >= 0 AND bonus_rate < 1
        AND bonus_points >= 0 AND bonus_points <= reward_points),
    ADD CONSTRAINT ck_conversions_level CHECK (level_at_credit IS NULL OR level_at_credit IN ('BRONZE','SILVER','GOLD'));
