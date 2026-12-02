--liquibase formatted sql

--changeset dts-mdm:0002-mdm-change-log-created-xid dbms:postgresql
ALTER TABLE mdm_change_log
    ADD COLUMN IF NOT EXISTS created_xid xid8 NOT NULL DEFAULT pg_current_xact_id();

CREATE INDEX IF NOT EXISTS idx_mdm_change_log_xid_seq
    ON mdm_change_log (created_xid, change_seq);
