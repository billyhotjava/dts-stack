--liquibase formatted sql

--changeset dts-mdm:0001-initial-schema
CREATE TABLE mdm_organization (
    id                BIGSERIAL PRIMARY KEY,
    dept_code         VARCHAR(64)   NOT NULL,
    parent_dept_code  VARCHAR(64),
    mdm_parent_code   VARCHAR(64),
    dept_name         VARCHAR(256)  NOT NULL,
    short_name        VARCHAR(256),
    org_code          VARCHAR(64),
    diep_id           VARCHAR(128),
    mdm_type          VARCHAR(64)   NOT NULL DEFAULT '部门',
    source_type       VARCHAR(32)   NOT NULL DEFAULT 'LOCAL',
    maintenance_owner VARCHAR(32)   NOT NULL DEFAULT 'LOCAL',
    enabled           BOOLEAN       NOT NULL DEFAULT TRUE,
    sort_order        VARCHAR(64),
    data_level        VARCHAR(64),
    contact           VARCHAR(128),
    phone             VARCHAR(64),
    description       VARCHAR(2000),
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Global case-insensitive uniqueness for dept_code across all branches/orgs.
CREATE UNIQUE INDEX ux_mdm_organization_dept_code_lower
    ON mdm_organization (LOWER(dept_code));

CREATE INDEX idx_mdm_organization_parent_lower
    ON mdm_organization (LOWER(parent_dept_code));

CREATE TABLE mdm_person (
    id                      BIGSERIAL PRIMARY KEY,
    person_code             VARCHAR(64)  NOT NULL,
    account                 VARCHAR(128),
    full_name               VARCHAR(128) NOT NULL,
    dept_code               VARCHAR(64),
    org_code                VARCHAR(64),
    diep_id                 VARCHAR(128),
    title                   VARCHAR(128),
    grade                   VARCHAR(64),
    email                   VARCHAR(128),
    phone                   VARCHAR(64),
    security_level          VARCHAR(32)  NOT NULL DEFAULT 'GENERAL',
    raw_mdm_security_level  VARCHAR(64),
    partner_codes           VARCHAR(512),
    source_type             VARCHAR(32)  NOT NULL DEFAULT 'LOCAL',
    maintenance_owner       VARCHAR(32)  NOT NULL DEFAULT 'LOCAL',
    mdm_enabled             INT          NOT NULL DEFAULT 1,
    status                  INT          NOT NULL DEFAULT 1,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ux_mdm_person_person_code UNIQUE (person_code)
);

-- Login account is cleanly separated from person_code and nullable; when non-null it is case-insensitively unique.
CREATE UNIQUE INDEX ux_mdm_person_account_lower
    ON mdm_person (LOWER(account))
    WHERE account IS NOT NULL AND BTRIM(account) <> '';

CREATE INDEX idx_mdm_person_dept_code_lower
    ON mdm_person (LOWER(dept_code));

CREATE TABLE mdm_person_import_detail (
    id                 BIGSERIAL PRIMARY KEY,
    batch_id           VARCHAR(128) NOT NULL,
    person_code        VARCHAR(64)  NOT NULL,
    external_id        VARCHAR(128),
    dept_code          VARCHAR(64),
    grade              VARCHAR(64),
    raw_security_level VARCHAR(64),
    partner_codes      VARCHAR(512),
    source_type        VARCHAR(32)  NOT NULL DEFAULT 'MDM',
    payload_json       JSONB        NOT NULL DEFAULT '{}'::jsonb,
    attributes_json    JSONB        NOT NULL DEFAULT '{}'::jsonb,
    imported_at        TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_mdm_person_import_detail_person
    ON mdm_person_import_detail (person_code, imported_at DESC, id DESC);

CREATE INDEX idx_mdm_person_import_detail_batch
    ON mdm_person_import_detail (batch_id);

-- Monotonic State-Pull cursor log for downstream consumers (dts-admin, dts-platform, etc.).
CREATE TABLE mdm_change_log (
    change_seq   BIGSERIAL PRIMARY KEY,
    entity_type  VARCHAR(32)  NOT NULL,
    entity_code  VARCHAR(128) NOT NULL,
    change_type  VARCHAR(32)  NOT NULL,
    payload_json JSONB        NOT NULL,
    changed_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_mdm_change_log_type_seq
    ON mdm_change_log (entity_type, change_seq);

-- Row-level migration audit log enabling exact reconciliation and safe row-level rollback.
CREATE TABLE mdm_migration_row_log (
    id                  BIGSERIAL PRIMARY KEY,
    batch_id            VARCHAR(128) NOT NULL,
    entity_type         VARCHAR(32)  NOT NULL,
    entity_code         VARCHAR(128) NOT NULL,
    action              VARCHAR(32)  NOT NULL,
    original_state_json JSONB,
    migrated_state_json JSONB        NOT NULL,
    status              VARCHAR(32)  NOT NULL DEFAULT 'APPLIED',
    migrated_at         TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    rolled_back_at      TIMESTAMPTZ
);

CREATE INDEX idx_mdm_migration_row_log_batch
    ON mdm_migration_row_log (batch_id, id DESC);

CREATE UNIQUE INDEX ux_mdm_migration_row_log_batch_entity
    ON mdm_migration_row_log (batch_id, entity_type, entity_code);
