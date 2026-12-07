--liquibase formatted sql

--changeset dts-mdm:0005-mdm-business-records dbms:postgresql
CREATE TABLE mdm_business_record (
    id uuid PRIMARY KEY,
    object_code varchar(64) NOT NULL REFERENCES mdm_object_definition (object_code),
    business_key varchar(128) NOT NULL,
    owner_department_code varchar(64) NOT NULL,
    current_version integer,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (object_code, business_key),
    UNIQUE (id, object_code)
);

CREATE TABLE mdm_business_record_version (
    record_id uuid NOT NULL,
    object_code varchar(64) NOT NULL,
    version integer NOT NULL CHECK (version > 0),
    revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0),
    definition_version integer NOT NULL,
    based_on_version integer CHECK (based_on_version < version),
    request_id uuid NOT NULL,
    request_fingerprint varchar(64) NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('DRAFT', 'IN_REVIEW', 'APPROVED', 'REJECTED', 'PUBLISHED', 'SUPERSEDED')),
    change_kind varchar(12) NOT NULL CHECK (change_kind IN ('UPSERT', 'RETIRE', 'RESTORE')),
    target_version integer CHECK (target_version < version),
    record_data jsonb NOT NULL CHECK (jsonb_typeof(record_data) = 'object'),
    classification smallint NOT NULL CHECK (classification BETWEEN 0 AND 3),
    author_id varchar(255) NOT NULL,
    reviewer_id varchar(255) CHECK (reviewer_id <> author_id),
    publisher_id varchar(255),
    submit_comment varchar(1000),
    review_comment varchar(1000),
    publish_comment varchar(1000),
    change_comment varchar(1000),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    submitted_at timestamptz,
    reviewed_at timestamptz,
    published_at timestamptz,
    PRIMARY KEY (record_id, version),
    UNIQUE (object_code, request_id),
    FOREIGN KEY (record_id, object_code) REFERENCES mdm_business_record (id, object_code),
    FOREIGN KEY (object_code, definition_version) REFERENCES mdm_object_definition_version (object_code, version),
    FOREIGN KEY (record_id, based_on_version) REFERENCES mdm_business_record_version (record_id, version),
    FOREIGN KEY (record_id, target_version) REFERENCES mdm_business_record_version (record_id, version),
    CHECK ((change_kind = 'RESTORE') = (target_version IS NOT NULL)),
    CHECK ((status <> 'DRAFT') = (submitted_at IS NOT NULL)),
    CHECK ((status IN ('APPROVED', 'REJECTED', 'PUBLISHED', 'SUPERSEDED')) = (reviewed_at IS NOT NULL)),
    CHECK ((reviewer_id IS NOT NULL) = (reviewed_at IS NOT NULL)),
    CHECK ((status IN ('PUBLISHED', 'SUPERSEDED')) = (published_at IS NOT NULL)),
    CHECK ((publisher_id IS NOT NULL) = (published_at IS NOT NULL))
);

ALTER TABLE mdm_business_record ADD CONSTRAINT fk_mdm_business_record_current_version
    FOREIGN KEY (id, current_version) REFERENCES mdm_business_record_version (record_id, version);

CREATE UNIQUE INDEX uk_mdm_business_record_open_change
    ON mdm_business_record_version (record_id) WHERE status IN ('DRAFT', 'IN_REVIEW', 'APPROVED');

CREATE UNIQUE INDEX uk_mdm_business_record_published
    ON mdm_business_record_version (record_id) WHERE status = 'PUBLISHED';

CREATE INDEX idx_mdm_business_record_department
    ON mdm_business_record (object_code, owner_department_code, business_key);

--rollback ALTER TABLE mdm_business_record DROP CONSTRAINT fk_mdm_business_record_current_version;
--rollback DROP TABLE mdm_business_record_version;
--rollback DROP TABLE mdm_business_record;
