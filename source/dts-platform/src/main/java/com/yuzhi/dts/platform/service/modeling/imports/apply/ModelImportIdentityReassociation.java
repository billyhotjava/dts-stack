package com.yuzhi.dts.platform.service.modeling.imports.apply;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves a model's effective dbt identity from a former unique id to its new one (S106 F5-T03, S104 F12 rule: an
 * explicit one-to-one rename migrates the effective key and appends an audit; a name change is not an identity
 * change). Runs inside the candidate transaction before the implementation is saved under the new id, so a failed
 * candidate rolls the move back. Only the active implementation row moves; artifacts, apply results, release and
 * build history keep the id they were recorded with.
 */
@Component
public class ModelImportIdentityReassociation {

    public static final String RENAME_ACTION = "MODELING_MODEL_IMPORT_RENAME";
    private static final ObjectMapper EVIDENCE_READER = new ObjectMapper();

    private final JdbcTemplate jdbcTemplate;
    private final AuditService auditService;

    public ModelImportIdentityReassociation(JdbcTemplate jdbcTemplate, AuditService auditService) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
    }

    /** The former unique id preview recorded for a rename candidate, or null. */
    public static String renamedFrom(String evidenceJson) {
        if (evidenceJson == null || evidenceJson.isBlank()) return null;
        try {
            JsonNode value = EVIDENCE_READER.readTree(evidenceJson).get("renameSourceUniqueId");
            return value != null && value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            return null;
        }
    }

    @Transactional
    public void reassociate(
        String tenantId,
        String actorId,
        String projectKey,
        String formerUniqueId,
        String uniqueId,
        UUID modelSpecId,
        UUID runId
    ) {
        int moved = jdbcTemplate.update(
            """
            update modeling_model_implementation set dbt_unique_id = ?
             where tenant_id = ? and project_key = ? and dbt_unique_id = ? and model_spec_id = ? and import_reset_id is null
            """,
            uniqueId,
            tenantId,
            projectKey,
            formerUniqueId,
            modelSpecId
        );
        if (moved == 0) {
            Integer already = jdbcTemplate.queryForObject(
                """
                select count(*) from modeling_model_implementation
                 where tenant_id = ? and project_key = ? and dbt_unique_id = ? and model_spec_id = ? and import_reset_id is null
                """,
                Integer.class,
                tenantId,
                projectKey,
                uniqueId,
                modelSpecId
            );
            if (already == null || already == 0) {
                throw new IllegalStateException("The renamed model no longer owns its former dbt identity");
            }
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("actor", actorId);
        payload.put("tenantId", tenantId);
        payload.put("projectKey", projectKey);
        payload.put("modelSpecId", modelSpecId);
        payload.put("fromUniqueId", formerUniqueId);
        payload.put("toUniqueId", uniqueId);
        payload.put("importRunId", runId);
        auditService.auditAction(RENAME_ACTION, AuditStage.SUCCESS, modelSpecId.toString(), payload);
    }
}
