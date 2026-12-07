--liquibase formatted sql

--changeset dts-mdm:0011-contract-number-uniqueness dbms:postgresql splitStatements:false
-- Keep the extra rule separate from rules so an older runtime can still read the definition.
DO $$
DECLARE
    standard_definition CONSTANT jsonb := $template$
        {
          "businessKey":"contract_req_code", "ownerDepartmentField":"resp_dept_code",
          "fields":[
            {"code":"contract_req_code","dataType":"STRING","required":true,"maxLength":64},
            {"code":"contract_no","dataType":"STRING","maxLength":64},
            {"code":"contract_name","dataType":"STRING","required":true},
            {"code":"contract_type_code","dataType":"STRING","required":true},
            {"code":"signing_stage_code","dataType":"STRING","required":true,
             "allowedValues":["SS-INIT","SS-REVIEW","SS-APPROVING","SS-SIGNED","SS-ARCHIVED","SS-TERMINATED"]},
            {"code":"resp_dept_code","dataType":"STRING","required":true,"reference":"ORGANIZATION"},
            {"code":"actual_sign_date","dataType":"DATE"},
            {"code":"signed_amount_wan","dataType":"DECIMAL"}
          ],
          "rules":[{"type":"REQUIRED_WHEN","field":"contract_no",
                    "when":{"field":"signing_stage_code","op":"IN","values":["SS-SIGNED","SS-ARCHIVED"]}}]
        }
    $template$::jsonb;
    unique_rule CONSTANT jsonb := $rule$
        [{"type":"UNIQUE_WHEN","field":"contract_no",
          "when":{"field":"signing_stage_code","op":"IN","values":["SS-SIGNED","SS-ARCHIVED"]},
          "message":"已签订或归档的正式合同编号不可重复"}]
    $rule$::jsonb;
    rule_identity CONSTANT jsonb := $rule$
        [{"type":"UNIQUE_WHEN","field":"contract_no",
          "when":{"field":"signing_stage_code","op":"IN","values":["SS-SIGNED","SS-ARCHIVED"]}}]
    $rule$::jsonb;
    current_version integer;
    pending_version integer;
BEGIN
    LOCK TABLE mdm_object_definition_version, mdm_business_record, mdm_business_record_version IN SHARE ROW EXCLUSIVE MODE;

    SELECT version INTO current_version FROM mdm_object_definition_version
    WHERE object_code = 'MDM_CONTRACT' AND status = 'PUBLISHED' AND definition @> standard_definition;

    IF current_version IS NOT NULL THEN
        IF EXISTS (
            SELECT 1 FROM mdm_business_record r
            JOIN mdm_business_record_version v ON v.record_id = r.id AND v.version = r.current_version
            WHERE r.object_code = 'MDM_CONTRACT' AND v.status = 'PUBLISHED' AND v.change_kind <> 'RETIRE'
              AND v.record_data ->> 'signing_stage_code' IN ('SS-SIGNED', 'SS-ARCHIVED')
              AND jsonb_typeof(v.record_data -> 'contract_no') = 'string' AND v.record_data ->> 'contract_no' <> ''
            GROUP BY v.record_data -> 'contract_no'
            HAVING count(*) > 1
        ) THEN
            RAISE EXCEPTION 'MDM_CONTRACT UNIQUE_WHEN contract_no: duplicate numbers in current active signed or archived records'
                USING HINT = 'Have the contract data owner reconcile duplicate numbers before retrying the upgrade.';
        END IF;

        SELECT version INTO pending_version FROM mdm_object_definition_version
        WHERE object_code = 'MDM_CONTRACT' AND status IN ('DRAFT', 'IN_REVIEW', 'APPROVED') AND based_on_version = current_version
          AND NOT (definition @> standard_definition OR coalesce(definition -> 'uniqueRules', '[]'::jsonb) @> rule_identity)
        ORDER BY version LIMIT 1;

        IF pending_version IS NOT NULL THEN
            RAISE EXCEPTION 'MDM_CONTRACT UNIQUE_WHEN contract_no: pending definition version % needs reconciliation', pending_version
                USING HINT = 'Review the pending definition and preserve the formal number rule before retrying the upgrade.';
        END IF;
    END IF;

    UPDATE mdm_object_definition_version
    SET definition = jsonb_set(definition, '{uniqueRules}', coalesce(definition -> 'uniqueRules', '[]'::jsonb) || unique_rule)
    WHERE object_code = 'MDM_CONTRACT' AND status IN ('DRAFT', 'IN_REVIEW', 'APPROVED', 'PUBLISHED')
      AND definition @> standard_definition AND NOT (coalesce(definition -> 'uniqueRules', '[]'::jsonb) @> rule_identity);
END;
$$;
