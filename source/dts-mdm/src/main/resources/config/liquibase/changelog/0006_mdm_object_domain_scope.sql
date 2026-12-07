--liquibase formatted sql

--changeset dts-mdm:0006-object-domain-scope dbms:postgresql
ALTER TABLE mdm_object_definition ADD COLUMN domain_id uuid;
CREATE INDEX idx_mdm_object_definition_domain ON mdm_object_definition (domain_id, object_code);

--rollback DROP INDEX idx_mdm_object_definition_domain;
--rollback ALTER TABLE mdm_object_definition DROP COLUMN domain_id;
