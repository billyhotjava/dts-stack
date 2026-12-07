--liquibase formatted sql

--changeset dts-mdm:0009-complete-legacy-contract-rules dbms:postgresql splitStatements:false
-- Forward only. New definitions always persist a rules array, even when it is empty.
DO $$
DECLARE
    legacy record;
    stage_field jsonb;
    stage_options jsonb;
    signed_stages jsonb;
    amount_field jsonb;
    amount_precision integer;
    amount_scale integer;
    amount_minimum text;
    amount_maximum text;
    fields jsonb;
    rules jsonb;
BEGIN
    FOR legacy IN
        SELECT version, definition FROM mdm_object_definition_version
        WHERE object_code = 'MDM_CONTRACT' AND definition ->> 'rules' IS NULL
        ORDER BY version
    LOOP
        fields := legacy.definition -> 'fields';
        IF jsonb_typeof(fields) IS DISTINCT FROM 'array' THEN
            RAISE EXCEPTION 'MDM_CONTRACT version %: legacy fields are not an array', legacy.version;
        END IF;

        SELECT field INTO stage_field FROM jsonb_array_elements(fields) AS existing(field)
        WHERE field ->> 'code' = 'signing_stage_code';
        signed_stages := '[]'::jsonb;
        IF stage_field ->> 'dataType' = 'STRING' THEN
            stage_options := coalesce(nullif(stage_field -> 'allowedValues', 'null'::jsonb), '[]'::jsonb);
            IF jsonb_typeof(stage_options) <> 'array' THEN
                RAISE EXCEPTION 'MDM_CONTRACT version %: legacy signing stages are not an array', legacy.version;
            END IF;
            SELECT coalesce(jsonb_agg(code ORDER BY position), '[]'::jsonb) INTO signed_stages
            FROM (VALUES ('SS-SIGNED', 1), ('SS-ARCHIVED', 2)) AS signed(code, position)
            WHERE (stage_options = '[]'::jsonb OR stage_options ? code)
                AND char_length(code) <= coalesce((stage_field ->> 'maxLength')::integer, 4096);
        END IF;

        SELECT field INTO amount_field FROM jsonb_array_elements(fields) AS existing(field)
        WHERE field ->> 'code' = 'signed_amount_wan';
        rules := '[]'::jsonb;
        IF signed_stages <> '[]'::jsonb THEN
            IF amount_field IS NULL OR NOT (fields @> '[{"code":"contract_no"}]'::jsonb) THEN
                RAISE EXCEPTION 'MDM_CONTRACT version %: legacy signing stages require both contract_no and signed_amount_wan fields',
                    legacy.version;
            END IF;
            rules := jsonb_build_array(
                jsonb_build_object('type', 'REQUIRED_WHEN', 'field', 'contract_no',
                    'when', jsonb_build_object('field', 'signing_stage_code', 'op', 'IN', 'values', signed_stages),
                    'message', '已签订或归档的合同须填写正式合同编号'),
                jsonb_build_object('type', 'REQUIRED_WHEN', 'field', 'signed_amount_wan',
                    'when', jsonb_build_object('field', 'signing_stage_code', 'op', 'IN', 'values', signed_stages),
                    'message', '已签订或归档的合同须填写签订金额')
            );
        END IF;

        IF amount_field IS NOT NULL THEN
            IF amount_field ->> 'dataType' IS DISTINCT FROM 'DECIMAL' THEN
                RAISE EXCEPTION 'MDM_CONTRACT version %: legacy signed_amount_wan type requires manual conversion', legacy.version;
            END IF;
            amount_precision := coalesce((amount_field ->> 'precision')::integer, 38);
            amount_scale := (amount_field ->> 'scale')::integer;
            amount_minimum := amount_field ->> 'minValue';
            amount_maximum := amount_field ->> 'maxValue';
            IF amount_precision NOT BETWEEN 1 AND 38 OR amount_scale NOT BETWEEN 0 AND amount_precision
                OR (amount_scale IS NULL AND amount_precision < 18)
                OR (amount_maximum IS NOT NULL AND amount_maximum::numeric < 0)
            THEN
                RAISE EXCEPTION 'MDM_CONTRACT version %: legacy signed_amount_wan bounds require manual conversion', legacy.version;
            END IF;
            -- Retain the intersection of any configured bounds and the old 14 integer / 4 fraction digit limits.
            amount_precision := least(amount_precision - coalesce(amount_scale, 0), 14) + least(coalesce(amount_scale, 4), 4);
            amount_scale := least(coalesce(amount_scale, 4), 4);
            amount_minimum := CASE WHEN amount_minimum::numeric >= 0 THEN amount_minimum ELSE '0' END;
            SELECT jsonb_agg(
                CASE WHEN field ->> 'code' = 'signed_amount_wan'
                    THEN field || jsonb_build_object('precision', amount_precision, 'scale', amount_scale, 'minValue', amount_minimum)
                    ELSE field END ORDER BY position
            ) INTO fields
            FROM jsonb_array_elements(fields) WITH ORDINALITY AS existing(field, position);
        END IF;

        UPDATE mdm_object_definition_version
        SET definition = legacy.definition || jsonb_build_object('fields', fields, 'rules', rules)
        WHERE object_code = 'MDM_CONTRACT' AND version = legacy.version;
    END LOOP;
END;
$$;
