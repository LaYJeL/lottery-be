--liquibase formatted sql
--changeset offerwall-mvp:018-create-shedlock
CREATE TABLE IF NOT EXISTS lottery.shedlock (
    name       VARCHAR(64)  NOT NULL PRIMARY KEY,
    lock_until TIMESTAMP    NOT NULL,
    locked_at  TIMESTAMP    NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);
