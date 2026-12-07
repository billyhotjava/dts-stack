--liquibase formatted sql

--changeset dts-mdm:0008-retire-empty-project-registration dbms:postgresql splitStatements:false
-- Forward only. Retire the exact seed from 0004 without inferring ownership for any stored object.
DO $$
DECLARE
    unbound_count bigint;
BEGIN
    DELETE FROM mdm_object_definition AS object
    WHERE object.object_code = 'PROJECT_ARCHIVE'
      AND object.domain_code = 'Domain_Prj'
      AND object.domain_id IS NULL
      AND NOT EXISTS (SELECT 1 FROM mdm_object_definition_version AS definition WHERE definition.object_code = object.object_code)
      AND NOT EXISTS (SELECT 1 FROM mdm_business_record AS record WHERE record.object_code = object.object_code);

    SELECT count(*) INTO unbound_count FROM mdm_object_definition WHERE domain_id IS NULL;
    IF unbound_count > 0 THEN
        RAISE WARNING 'MDM object domain migration retained % unbound object(s); domain_id remains nullable until the objects are reviewed', unbound_count;
    END IF;
END;
$$;

--changeset dts-mdm:0008-allow-empty-domain-code dbms:postgresql
-- Forward only. A directory domain may have a UUID without a display code.
ALTER TABLE mdm_object_definition ALTER COLUMN domain_code DROP NOT NULL;

--changeset dts-mdm:0008-require-object-domain dbms:postgresql
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT count(*) FROM mdm_object_definition WHERE domain_id IS NULL
ALTER TABLE mdm_object_definition ALTER COLUMN domain_id SET NOT NULL;

--rollback ALTER TABLE mdm_object_definition ALTER COLUMN domain_id DROP NOT NULL;
