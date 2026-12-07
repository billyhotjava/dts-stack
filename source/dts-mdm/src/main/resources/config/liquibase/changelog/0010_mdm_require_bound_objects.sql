--liquibase formatted sql

--changeset dts-mdm:0010-require-bound-objects dbms:postgresql splitStatements:false
-- 0008 could mark the constraint as applied while retaining unbound objects.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM mdm_object_definition WHERE domain_id IS NULL) THEN
        RAISE EXCEPTION 'MDM upgrade blocked: object registrations without a catalog domain UUID'
            USING HINT = 'Confirm each legacy object domain in the platform catalog and bind its UUID before retrying the upgrade.';
    END IF;

    ALTER TABLE mdm_object_definition ALTER COLUMN domain_id SET NOT NULL;
END;
$$;
