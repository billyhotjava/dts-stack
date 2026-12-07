--liquibase formatted sql

--changeset dts-mdm:0012-mdm-approval-ticket dbms:postgresql
-- One approval ticket per submitted definition or record version. The provider is fixed when the ticket is opened.
CREATE TABLE mdm_approval_ticket (
    id uuid PRIMARY KEY,
    subject_type varchar(16) NOT NULL CHECK (subject_type IN ('DEFINITION', 'RECORD')),
    domain_id uuid NOT NULL,
    object_code varchar(64) NOT NULL REFERENCES mdm_object_definition (object_code),
    record_id uuid,
    version integer NOT NULL CHECK (version > 0),
    submitted_revision bigint NOT NULL CHECK (submitted_revision > 0),
    provider varchar(16) NOT NULL CHECK (provider IN ('BUILTIN', 'EXTERNAL')),
    status varchar(16) NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    submitter_id varchar(255) NOT NULL,
    decided_by varchar(255),
    decision_comment varchar(1000),
    external_ref varchar(128),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_at timestamptz,
    CHECK ((subject_type = 'RECORD') = (record_id IS NOT NULL)),
    CHECK ((status = 'PENDING') = (decided_at IS NULL)),
    CHECK ((decided_by IS NULL) = (decided_at IS NULL)),
    CHECK (decided_by IS NULL OR decided_by <> submitter_id)
);

CREATE UNIQUE INDEX uk_mdm_approval_definition_version
    ON mdm_approval_ticket (object_code, version) WHERE subject_type = 'DEFINITION';
CREATE UNIQUE INDEX uk_mdm_approval_record_version
    ON mdm_approval_ticket (record_id, version) WHERE subject_type = 'RECORD';
CREATE INDEX idx_mdm_approval_domain_pending
    ON mdm_approval_ticket (domain_id, created_at) WHERE status = 'PENDING';
CREATE INDEX idx_mdm_approval_external_pending
    ON mdm_approval_ticket (created_at, id) WHERE provider = 'EXTERNAL' AND status = 'PENDING';

-- Backfill tickets for versions submitted before this table existed, so pending reviews stay visible.
INSERT INTO mdm_approval_ticket (
    id, subject_type, domain_id, object_code, record_id, version, submitted_revision, provider, status,
    submitter_id, decided_by, decision_comment, created_at, decided_at
)
SELECT gen_random_uuid(), 'DEFINITION', o.domain_id, v.object_code, NULL, v.version, v.revision, 'BUILTIN',
       CASE WHEN v.status = 'IN_REVIEW' THEN 'PENDING' WHEN v.status = 'REJECTED' THEN 'REJECTED' ELSE 'APPROVED' END,
       v.author_id, v.reviewer_id, v.review_comment, v.submitted_at, v.reviewed_at
  FROM mdm_object_definition_version v
  JOIN mdm_object_definition o ON o.object_code = v.object_code
 WHERE v.submitted_at IS NOT NULL;

INSERT INTO mdm_approval_ticket (
    id, subject_type, domain_id, object_code, record_id, version, submitted_revision, provider, status,
    submitter_id, decided_by, decision_comment, created_at, decided_at
)
SELECT gen_random_uuid(), 'RECORD', o.domain_id, v.object_code, v.record_id, v.version, v.revision, 'BUILTIN',
       CASE WHEN v.status = 'IN_REVIEW' THEN 'PENDING' WHEN v.status = 'REJECTED' THEN 'REJECTED' ELSE 'APPROVED' END,
       v.author_id, v.reviewer_id, v.review_comment, v.submitted_at, v.reviewed_at
  FROM mdm_business_record_version v
  JOIN mdm_object_definition o ON o.object_code = v.object_code
 WHERE v.submitted_at IS NOT NULL;

--rollback DROP TABLE mdm_approval_ticket;
