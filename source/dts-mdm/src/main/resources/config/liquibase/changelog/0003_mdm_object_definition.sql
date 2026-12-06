--liquibase formatted sql

--changeset dts-mdm:0003-mdm-object-definition-schema dbms:postgresql
CREATE TABLE mdm_object_definition (
    object_code varchar(64) PRIMARY KEY,
    domain_code varchar(64) NOT NULL
);

CREATE TABLE mdm_object_definition_version (
    object_code varchar(64) NOT NULL REFERENCES mdm_object_definition (object_code),
    version integer NOT NULL CHECK (version > 0),
    based_on_version integer CHECK (based_on_version < version),
    revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0),
    status varchar(16) NOT NULL CHECK (status IN ('DRAFT', 'IN_REVIEW', 'APPROVED', 'REJECTED', 'PUBLISHED', 'SUPERSEDED')),
    definition jsonb NOT NULL CHECK (jsonb_typeof(definition) = 'object'),
    author_id varchar(255) NOT NULL,
    reviewer_id varchar(255) CHECK (reviewer_id <> author_id),
    publisher_id varchar(255),
    submit_comment varchar(1000),
    review_comment varchar(1000),
    publish_comment varchar(1000),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    submitted_at timestamptz,
    reviewed_at timestamptz,
    published_at timestamptz,
    PRIMARY KEY (object_code, version),
    FOREIGN KEY (object_code, based_on_version) REFERENCES mdm_object_definition_version (object_code, version),
    CHECK ((status <> 'DRAFT') = (submitted_at IS NOT NULL)),
    CHECK ((status IN ('APPROVED', 'REJECTED', 'PUBLISHED', 'SUPERSEDED')) = (reviewed_at IS NOT NULL)),
    CHECK ((reviewer_id IS NOT NULL) = (reviewed_at IS NOT NULL)),
    CHECK ((status IN ('PUBLISHED', 'SUPERSEDED')) = (published_at IS NOT NULL)),
    CHECK ((publisher_id IS NOT NULL) = (published_at IS NOT NULL))
);

CREATE UNIQUE INDEX uk_mdm_object_definition_current
    ON mdm_object_definition_version (object_code) WHERE status = 'PUBLISHED';

--rollback DROP TABLE mdm_object_definition_version;
--rollback DROP TABLE mdm_object_definition;

--changeset dts-mdm:0004-mdm-project-archive-identity dbms:postgresql
INSERT INTO mdm_object_definition (object_code, domain_code) VALUES ('PROJECT_ARCHIVE', 'Domain_Prj');

--rollback DELETE FROM mdm_object_definition WHERE object_code = 'PROJECT_ARCHIVE';
