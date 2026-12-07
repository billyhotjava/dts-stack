--liquibase formatted sql

--changeset dts-mdm:0007-definition-role-fields dbms:postgresql splitStatements:false
-- Forward-only backfill. The role keys are additive, and the explicit project minimum keeps the old effective value.
DO $$
DECLARE
    missing_owner_count bigint;
BEGIN
    WITH eligible AS (
        SELECT object_code, version,
               CASE WHEN NOT (definition ? 'ownerDepartmentField')
                    THEN '{"ownerDepartmentField":"resp_dept_code"}'::jsonb
                    ELSE '{}'::jsonb END
               || CASE WHEN NOT (definition ? 'classificationField')
                            AND definition @> '{"fields":[{"code":"classification","dataType":"STRING"}]}'
                       THEN jsonb_build_object('classificationField', 'classification', 'fields', (
                           SELECT jsonb_agg(
                               CASE WHEN field @> '{"code":"classification","dataType":"STRING"}'
                                         AND coalesce(nullif(field -> 'allowedValues', 'null'::jsonb), '[]'::jsonb) = '[]'::jsonb
                                    THEN field || '{"allowedValues":["PUBLIC","INTERNAL","SECRET","CONFIDENTIAL"]}'::jsonb
                                    ELSE field END ORDER BY position
                           )
                           FROM jsonb_array_elements(definition -> 'fields') WITH ORDINALITY AS existing(field, position)
                       ))
                       ELSE '{}'::jsonb END
               || CASE WHEN object_code = 'PROJECT_ARCHIVE'
                            AND nullif(btrim(definition ->> 'minimumClassification'), '') IS NULL
                       THEN '{"minimumClassification":"SECRET"}'::jsonb
                       ELSE '{}'::jsonb END AS properties
        FROM mdm_object_definition_version
        WHERE definition @> '{"fields":[{"code":"resp_dept_code","dataType":"STRING","required":true,"reference":"ORGANIZATION"}]}'
    )
    UPDATE mdm_object_definition_version AS stored
    SET definition = stored.definition || eligible.properties
    FROM eligible
    WHERE stored.object_code = eligible.object_code
      AND stored.version = eligible.version
      AND eligible.properties <> '{}'::jsonb;

    SELECT count(*) INTO missing_owner_count
    FROM mdm_object_definition_version
    WHERE nullif(btrim(definition ->> 'ownerDepartmentField'), '') IS NULL;

    IF missing_owner_count > 0 THEN
        RAISE WARNING 'MDM definition role fields: % version(s) still have no ownerDepartmentField and require manual review', missing_owner_count;
    END IF;
END;
$$;

--changeset dts-mdm:0007-legacy-definition-rules dbms:postgresql splitStatements:false
-- Preserve the previously enforced validation as rules on older definitions only.
DO $$
DECLARE
    unmatched_count bigint;
BEGIN
    UPDATE mdm_object_definition_version
    SET definition = definition || $project$
        {"rules":[
            {"type":"COMPARE","left":"cycle_end_date","op":"GE","right":"cycle_start_date",
             "message":"研制结束日期须等于或晚于开始日期"}
        ]}
    $project$::jsonb
    WHERE object_code = 'PROJECT_ARCHIVE'
      AND definition ->> 'rules' IS NULL
      AND definition @> '{"fields":[
          {"code":"resp_dept_code","dataType":"STRING","required":true,"reference":"ORGANIZATION"},
          {"code":"cycle_start_date","dataType":"DATE"},
          {"code":"cycle_end_date","dataType":"DATE"}
      ]}';

    UPDATE mdm_object_definition_version
    SET definition = definition
        || jsonb_build_object('fields', (
            SELECT jsonb_agg(
                CASE WHEN field ->> 'code' = 'signed_amount_wan'
                     THEN field || jsonb_build_object(
                         'precision', coalesce(nullif(field -> 'precision', 'null'::jsonb),
                             greatest('18'::jsonb, CASE WHEN jsonb_typeof(field -> 'scale') = 'number' THEN field -> 'scale' END)),
                         'scale', coalesce(nullif(field -> 'scale', 'null'::jsonb),
                             least('4'::jsonb, CASE WHEN jsonb_typeof(field -> 'precision') = 'number' THEN field -> 'precision' END)),
                         'minValue', coalesce(nullif(field -> 'minValue', 'null'::jsonb), '"0"'::jsonb)
                     )
                     ELSE field END ORDER BY position
            )
            FROM jsonb_array_elements(definition -> 'fields') WITH ORDINALITY AS existing(field, position)
        ))
        || $contract$
            {"rules":[
                {"type":"REQUIRED_WHEN","field":"contract_no",
                 "when":{"field":"signing_stage_code","op":"IN","values":["SS-SIGNED","SS-ARCHIVED"]},
                 "message":"已签订或归档的合同须填写正式合同编号"},
                {"type":"REQUIRED_WHEN","field":"signed_amount_wan",
                 "when":{"field":"signing_stage_code","op":"IN","values":["SS-SIGNED","SS-ARCHIVED"]},
                 "message":"已签订或归档的合同须填写签订金额"}
            ]}
        $contract$::jsonb
    WHERE object_code = 'MDM_CONTRACT'
      AND definition ->> 'rules' IS NULL
      AND definition @> '{"fields":[
          {"code":"resp_dept_code","dataType":"STRING","required":true,"reference":"ORGANIZATION"},
          {"code":"signing_stage_code","dataType":"STRING","allowedValues":["SS-SIGNED","SS-ARCHIVED"]},
          {"code":"contract_no","dataType":"STRING"},
          {"code":"signed_amount_wan","dataType":"DECIMAL"}
      ]}';

    SELECT count(*) INTO unmatched_count
    FROM mdm_object_definition_version
    WHERE object_code IN ('PROJECT_ARCHIVE', 'MDM_CONTRACT') AND definition ->> 'rules' IS NULL;

    IF unmatched_count > 0 THEN
        RAISE WARNING 'MDM legacy definition rules: % version(s) do not match the historical field definitions and require manual review', unmatched_count;
    END IF;
END;
$$;
