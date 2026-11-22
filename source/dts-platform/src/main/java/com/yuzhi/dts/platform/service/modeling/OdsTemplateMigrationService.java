package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateColumn;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.UpsertCommand;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Idempotent, re-entrant platform-side migration service (F3/S16/T03):
 * converts legacy SOURCE/ODS ModelSpecs into {@code modeling_ods_template}, detaches downstream
 * references to ODS ModelSpec revisions without ever deleting downstream models, preserves confirmed
 * historical readiness at physical-table granularity, and removes ODS target/preparation/rebuild/schedule entries.
 */
@Service
public class OdsTemplateMigrationService {

    private final JdbcTemplate jdbc;
    private final OdsTemplateService templateService;
    private final OdsTemplateRepository templateRepository;
    private final ObjectMapper objectMapper;
    private final String defaultTenantId;
    private DbtConfigService dbtConfigService;

    @Autowired
    public OdsTemplateMigrationService(
        JdbcTemplate jdbc,
        OdsTemplateService templateService,
        OdsTemplateRepository templateRepository,
        ObjectMapper objectMapper,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String defaultTenantId
    ) {
        this.jdbc = jdbc;
        this.templateService = templateService;
        this.templateRepository = templateRepository;
        this.objectMapper = objectMapper;
        this.defaultTenantId = StringUtils.hasText(defaultTenantId) ? defaultTenantId.trim() : "default";
    }

    @Autowired(required = false)
    void setDbtConfigService(DbtConfigService dbtConfigService) {
        this.dbtConfigService = dbtConfigService;
    }

    public record DownstreamModelRef(UUID modelSpecId, String name, String layer) {}

    public record OdsModelPreviewItem(
        UUID modelSpecId,
        String modelName,
        String packageKey,
        String schemaName,
        String tableName,
        UUID planId,
        UUID domainId,
        String status,
        int revision,
        boolean templateAlreadyExists,
        boolean duplicatePhysicalTable,
        boolean hasConfirmedHistoricalData,
        List<DownstreamModelRef> downstreamModels
    ) {
        public OdsModelPreviewItem {
            downstreamModels = downstreamModels == null ? List.of() : List.copyOf(downstreamModels);
        }
    }

    public record PreviewResult(
        boolean canExecute,
        List<String> blockers,
        int odsModelCount,
        int odsTargetCount,
        int odsPreparationCount,
        int odsRebuildCount,
        int scheduleEntryCount,
        int confirmedHistoricalCount,
        int activeOperationCount,
        List<OdsModelPreviewItem> items
    ) {
        public PreviewResult {
            blockers = blockers == null ? List.of() : List.copyOf(blockers);
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public record ExecuteResult(
        boolean success,
        int templatesCreated,
        int templatesUpdated,
        int templatesSkipped,
        int readinessConfirmationsPreserved,
        int downstreamModelsDetached,
        int scheduleEntriesRemoved,
        int odsTargetsRemoved,
        int odsPreparationsRemoved,
        int odsRebuildsRemoved,
        int odsModelsRemoved,
        List<String> warnings
    ) {
        public ExecuteResult {
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    public record VerifyResult(
        boolean passed,
        int remainingOdsModels,
        int remainingOdsTargets,
        int remainingOdsPreparations,
        int remainingOdsRebuilds,
        int danglingDownstreamRefs,
        int migratedTemplateCount,
        int preservedReadinessConfirmations,
        List<String> findings
    ) {
        public VerifyResult {
            findings = findings == null ? List.of() : List.copyOf(findings);
        }
    }

    @Transactional(readOnly = true)
    public PreviewResult preview() {
        return preview(defaultTenantId);
    }

    @Transactional(readOnly = true)
    public PreviewResult preview(String tenantId) {
        String tenant = effectiveTenant(tenantId);
        List<LegacyOdsModel> models = loadLegacyOdsModels(tenant);
        String defaultSchema = resolveRuntimeSchema();
        Map<String, Integer> tableCounts = new LinkedHashMap<>();
        for (LegacyOdsModel m : models) {
            String tbl = m.tableName().toLowerCase(Locale.ROOT);
            tableCounts.merge(tbl, 1, Integer::sum);
        }

        int activeOps = countActiveOdsOperations(tenant, models);
        List<String> blockers = new ArrayList<>();
        if (activeOps > 0) {
            blockers.add("存在 " + activeOps + " 个运行中的 ODS 构建或重建任务，请先停止后再执行迁移");
        }

        List<OdsModelPreviewItem> items = new ArrayList<>(models.size());
        int confirmedCount = 0;
        for (LegacyOdsModel m : models) {
            String schema = StringUtils.hasText(m.schemaName()) ? m.schemaName() : defaultSchema;
            boolean existsTemplate = templateRepository.findByPackageAndTable(tenant, m.packageKey(), m.tableName()).isPresent();
            boolean duplicateTable = tableCounts.getOrDefault(m.tableName().toLowerCase(Locale.ROOT), 0) > 1;
            boolean hasConfirmed = hasConfirmedTarget(tenant, m.id());
            if (hasConfirmed) confirmedCount++;
            List<DownstreamModelRef> downstreams = findDownstreamModels(tenant, m.id());
            items.add(new OdsModelPreviewItem(
                m.id(),
                m.name(),
                m.packageKey(),
                schema,
                m.tableName(),
                m.planId(),
                m.domainId(),
                m.status(),
                m.revision(),
                existsTemplate,
                duplicateTable,
                hasConfirmed,
                downstreams
            ));
        }
        int targetCount = countTableRowsForOds(tenant, "modeling_ods_target", models);
        int prepCount = countTableRowsForOds(tenant, "modeling_ods_preparation", models);
        int rebuildCount = countTableRowsForOds(tenant, "modeling_ods_rebuild", models);
        int schedCount = countScheduleEntriesForOds(tenant, models);

        return new PreviewResult(
            blockers.isEmpty(),
            blockers,
            models.size(),
            targetCount,
            prepCount,
            rebuildCount,
            schedCount,
            confirmedCount,
            activeOps,
            items
        );
    }

    @Transactional
    public ExecuteResult execute(String actor) {
        return execute(defaultTenantId, actor);
    }

    @Transactional
    public ExecuteResult execute(String tenantId, String actor) {
        String tenant = effectiveTenant(tenantId);
        String effectiveActor = StringUtils.hasText(actor) ? actor.trim() : "system-migration";
        List<LegacyOdsModel> models = loadLegacyOdsModels(tenant);
        if (models.isEmpty()) {
            // Re-entrant cleanup for any orphan ODS target/preparation/rebuild rows
            int orphanRebuilds = jdbc.update("delete from modeling_ods_generation_fence where tenant_id = ?", tenant);
            orphanRebuilds += jdbc.update("delete from modeling_ods_rebuild where tenant_id = ?", tenant);
            int orphanPreps = jdbc.update("delete from modeling_ods_preparation where tenant_id = ?", tenant);
            int orphanTargets = preserveConfirmationsAndDeleteAllTargets(tenant);
            return new ExecuteResult(true, 0, 0, 0, 0, 0, 0, orphanTargets, orphanPreps, orphanRebuilds, 0, List.of());
        }

        int activeOps = countActiveOdsOperations(tenant, models);
        if (activeOps > 0) {
            throw new ModelSpecException(
                "ODS_MIGRATION_ACTIVE_OPERATIONS",
                "存在运行中的 ODS 构建或重建任务（共 " + activeOps + " 项），请先停止后再执行迁移",
                ModelSpecException.Kind.CONFLICT
            );
        }

        String defaultSchema = resolveRuntimeSchema();
        int created = 0;
        int updated = 0;
        int skipped = 0;
        List<String> warnings = new ArrayList<>();
        Map<String, Integer> tableCounts = new LinkedHashMap<>();
        for (LegacyOdsModel m : models) {
            tableCounts.merge(m.tableName().toLowerCase(Locale.ROOT), 1, Integer::sum);
        }

        // 1. Idempotently convert each legacy SOURCE/ODS model into modeling_ods_template
        for (LegacyOdsModel m : models) {
            if (tableCounts.getOrDefault(m.tableName().toLowerCase(Locale.ROOT), 0) > 1) {
                warnings.add("物理表 " + m.tableName() + " 对应多个存量 ODS 模型，已分别生成独立模板并保留唯一物理表");
            }
            List<OdsTemplateColumn> columns = extractLegacyColumns(tenant, m);
            List<String> pks = columns.stream().filter(OdsTemplateColumn::primaryKey).map(OdsTemplateColumn::name).toList();
            String schema = StringUtils.hasText(m.schemaName()) ? m.schemaName() : defaultSchema;
            var res = templateService.upsert(new UpsertCommand(
                tenant,
                m.packageKey(),
                schema,
                m.tableName(),
                m.name(),
                m.grainStatement(),
                m.domainId(),
                null,
                m.planId(),
                m.ownerDept(),
                columns,
                pks,
                List.of("ODS", "migrated"),
                "LEGACY_MIGRATION",
                null,
                null,
                m.dbtUniqueId(),
                effectiveActor
            ));
            if (res.created()) created++;
            else if (res.revisionBumped()) updated++;
            else skipped++;
        }

        // 2. Preserve READY_CONFIRMED historical confirmations at physical-table level
        UUID[] odsIds = models.stream().map(LegacyOdsModel::id).toArray(UUID[]::new);
        int preserved = preserveConfirmedReadiness(tenant, odsIds);

        // 3. Detach downstream references to ODS ModelSpecs WITHOUT deleting any downstream model!
        int detachedDownstreams = detachDownstreamReferences(tenant, odsIds);

        // 4. Remove ODS entries from schedules (keeping downstream models in shared bindings intact!)
        int schedRemoved = jdbc.update(
            "delete from modeling_plan_execution_binding_entry where tenant_id = ? and model_spec_id = any(?)",
            tenant,
            odsIds
        );

        // 5. Remove ODS-specific target/preparation/rebuild/fence/evidence records
        jdbc.update("delete from modeling_ods_generation_fence where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        jdbc.update(
            "delete from modeling_ods_ingestion_evidence where target_id in (select id from modeling_ods_target where tenant_id = ? and model_spec_id = any(?))",
            tenant,
            odsIds
        );
        int rebuildsRemoved = jdbc.update("delete from modeling_ods_rebuild where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        int prepsRemoved = jdbc.update("delete from modeling_ods_preparation where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        int targetsRemoved = jdbc.update("delete from modeling_ods_target where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);

        // 6. Remove ODS model metadata cleanly (dedicated migration path; never touches downstream models!)
        int modelsRemoved = deleteOdsModelMetadataOnly(tenant, odsIds);

        return new ExecuteResult(
            true,
            created,
            updated,
            skipped,
            preserved,
            detachedDownstreams,
            schedRemoved,
            targetsRemoved,
            prepsRemoved,
            rebuildsRemoved,
            modelsRemoved,
            warnings
        );
    }

    @Transactional(readOnly = true)
    public VerifyResult verify() {
        return verify(defaultTenantId);
    }

    @Transactional(readOnly = true)
    public VerifyResult verify(String tenantId) {
        String tenant = effectiveTenant(tenantId);
        int remainingOdsModels = countQuery(
            "select count(*) from modeling_model_spec where tenant_id = ? and upper(coalesce(model_type, '')) = 'SOURCE' and upper(coalesce(layer, '')) = 'ODS'",
            tenant
        );
        int remainingTargets = countQuery("select count(*) from modeling_ods_target where tenant_id = ?", tenant);
        int remainingPreps = countQuery("select count(*) from modeling_ods_preparation where tenant_id = ?", tenant);
        int remainingRebuilds = countQuery("select count(*) from modeling_ods_rebuild where tenant_id = ?", tenant);
        int migratedTemplates = countQuery("select count(*) from modeling_ods_template where tenant_id = ?", tenant);
        int preservedConfirmations = countQuery("select count(*) from modeling_ods_table_readiness_confirmation where tenant_id = ?", tenant);
        int danglingDownstreams = countDanglingDownstreamRefs(tenant);

        List<String> findings = new ArrayList<>();
        if (remainingOdsModels > 0) findings.add("仍有 " + remainingOdsModels + " 个未迁移的 SOURCE/ODS 模型");
        if (remainingTargets > 0) findings.add("仍有 " + remainingTargets + " 条未清理的 modeling_ods_target 记录");
        if (remainingPreps > 0) findings.add("仍有 " + remainingPreps + " 条未清理的 modeling_ods_preparation 记录");
        if (remainingRebuilds > 0) findings.add("仍有 " + remainingRebuilds + " 条未清理的 modeling_ods_rebuild 记录");
        if (danglingDownstreams > 0) findings.add("检测到 " + danglingDownstreams + " 条下游悬空模型依赖引用");

        boolean passed = findings.isEmpty();
        return new VerifyResult(
            passed,
            remainingOdsModels,
            remainingTargets,
            remainingPreps,
            remainingRebuilds,
            danglingDownstreams,
            migratedTemplates,
            preservedConfirmations,
            findings
        );
    }

    private int preserveConfirmedReadiness(String tenant, UUID[] odsIds) {
        List<Map<String, Object>> confirmedRows = jdbc.queryForList(
            """
            select data_source_id, database_name, schema_name, identifier, object_id, confirmed_by, confirmed_at
              from modeling_ods_target
             where tenant_id = ? and model_spec_id = any(?) and data_state = 'READY_CONFIRMED'
            """,
            tenant,
            odsIds
        );
        for (Map<String, Object> row : confirmedRows) {
            Timestamp confirmedTs = (Timestamp) row.get("confirmed_at");
            templateRepository.upsertTableReadinessConfirmation(
                tenant,
                (UUID) row.get("data_source_id"),
                (String) row.get("database_name"),
                (String) row.get("schema_name"),
                (String) row.get("identifier"),
                row.get("object_id") instanceof Number n ? n.longValue() : null,
                (String) row.get("confirmed_by"),
                confirmedTs == null ? Instant.now() : confirmedTs.toInstant(),
                "LEGACY_MIGRATION"
            );
        }
        return confirmedRows.size();
    }

    private int preserveConfirmationsAndDeleteAllTargets(String tenant) {
        List<Map<String, Object>> confirmedRows = jdbc.queryForList(
            """
            select data_source_id, database_name, schema_name, identifier, object_id, confirmed_by, confirmed_at
              from modeling_ods_target
             where tenant_id = ? and data_state = 'READY_CONFIRMED'
            """,
            tenant
        );
        for (Map<String, Object> row : confirmedRows) {
            Timestamp confirmedTs = (Timestamp) row.get("confirmed_at");
            templateRepository.upsertTableReadinessConfirmation(
                tenant,
                (UUID) row.get("data_source_id"),
                (String) row.get("database_name"),
                (String) row.get("schema_name"),
                (String) row.get("identifier"),
                row.get("object_id") instanceof Number n ? n.longValue() : null,
                (String) row.get("confirmed_by"),
                confirmedTs == null ? Instant.now() : confirmedTs.toInstant(),
                "LEGACY_MIGRATION"
            );
        }
        jdbc.update(
            "delete from modeling_ods_ingestion_evidence where target_id in (select id from modeling_ods_target where tenant_id = ?)",
            tenant
        );
        return jdbc.update("delete from modeling_ods_target where tenant_id = ?", tenant);
    }

    private int detachDownstreamReferences(String tenant, UUID[] odsIds) {
        String[] odsIdTexts = java.util.Arrays.stream(odsIds).map(UUID::toString).toArray(String[]::new);
        int updatedSpecs = jdbc.update(
            """
            update modeling_model_spec s
               set depends_on = coalesce(
                   (select jsonb_agg(elem)
                      from jsonb_array_elements(coalesce(s.depends_on, '[]'::jsonb)) elem
                     where not (coalesce(elem->>'modelSpecId', '') = any(?))),
                   '[]'::jsonb
               ),
               dimension_refs = coalesce(
                   (select jsonb_agg(elem)
                      from jsonb_array_elements(coalesce(s.dimension_refs, '[]'::jsonb)) elem
                     where not (coalesce(elem->>'modelSpecId', '') = any(?))),
                   '[]'::jsonb
               )
             where s.tenant_id = ?
               and not (s.id = any(?))
               and (
                   exists (select 1 from jsonb_array_elements(coalesce(s.depends_on, '[]'::jsonb)) elem where coalesce(elem->>'modelSpecId', '') = any(?))
                   or exists (select 1 from jsonb_array_elements(coalesce(s.dimension_refs, '[]'::jsonb)) elem where coalesce(elem->>'modelSpecId', '') = any(?))
               )
            """,
            odsIdTexts,
            odsIdTexts,
            tenant,
            odsIds,
            odsIdTexts,
            odsIdTexts
        );
        int updatedImpls = jdbc.update(
            """
            update modeling_model_implementation i
               set inputs_json = coalesce(
                   (select jsonb_agg(elem)
                      from jsonb_array_elements(coalesce(i.inputs_json, '[]'::jsonb)) elem
                     where not (coalesce(elem->>'modelSpecId', '') = any(?))),
                   '[]'::jsonb
               )
             where i.tenant_id = ?
               and not (i.model_spec_id = any(?))
               and exists (select 1 from jsonb_array_elements(coalesce(i.inputs_json, '[]'::jsonb)) elem where coalesce(elem->>'modelSpecId', '') = any(?))
            """,
            odsIdTexts,
            tenant,
            odsIds,
            odsIdTexts
        );
        deleteIfTableExists(
            "delete from modeling_model_definition_input where tenant_id = ? and upstream_model_id = any(?) and not (owner_model_id = any(?))",
            tenant,
            odsIds,
            odsIds
        );
        jdbc.update(
            "delete from modeling_lineage_edge where from_model_spec_id = any(?) or to_model_spec_id = any(?)",
            odsIds,
            odsIds
        );
        return Math.max(updatedSpecs, updatedImpls);
    }

    private int deleteOdsModelMetadataOnly(String tenant, UUID[] odsIds) {
        deleteIfTableExists("delete from modeling_build_wait where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_model_release_candidate_entry where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_physical_relation_observation where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_pipeline_run where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_model_definition_input where tenant_id = ? and owner_model_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_model_definition_event where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_model_definition_restore where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_model_lifecycle_event where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_model_reclassification_command where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_model_implementation_command_receipt where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists(
            "delete from modeling_model_implementation_revision where tenant_id = ? and implementation_id in (select id from modeling_model_implementation where tenant_id = ? and model_spec_id = any(?))",
            tenant,
            tenant,
            odsIds
        );
        deleteIfTableExists("delete from modeling_model_implementation where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_dbt_implementation_draft where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_dbt_artifact where model_spec_id = any(?)", (Object) odsIds);
        deleteIfTableExists("delete from modeling_catalog_model_serving_projection where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_model_context_migration_evidence where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_model_context_migration_issue where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_model_access where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
        deleteIfTableExists("delete from modeling_standard_binding where model_spec_id = any(?)", (Object) odsIds);
        deleteIfTableExists("delete from modeling_model_spec_revision where model_spec_id = any(?)", (Object) odsIds);
        return jdbc.update("delete from modeling_model_spec where tenant_id = ? and id = any(?)", tenant, odsIds);
    }

    private void deleteIfTableExists(String sql, Object... args) {
        try {
            jdbc.update(sql, args);
        } catch (org.springframework.jdbc.BadSqlGrammarException ignored) {
            // Optional table not present in minimal test schemas
        }
    }

    private List<LegacyOdsModel> loadLegacyOdsModels(String tenant) {
        return jdbc.query(
            """
            select s.id, s.name, s.plan_id, s.domain_id, s.status, s.revision,
                   s.dbt_project_key, s.dbt_unique_id, s.grain_statement,
                   p.owner_department_id as owner_dept,
                   t.schema_name as target_schema,
                   coalesce(
                       t.identifier,
                       i.settings_json->>'targetPhysicalName',
                       nullif(split_part(coalesce(s.dbt_unique_id, ''), '.', 3), ''),
                       s.name
                   ) as table_name
              from modeling_model_spec s
              left join modeling_warehouse_plan p on p.id = s.plan_id and p.tenant_id = s.tenant_id
              left join modeling_ods_target t on t.model_spec_id = s.id and t.tenant_id = s.tenant_id
              left join modeling_model_implementation i on i.model_spec_id = s.id and i.tenant_id = s.tenant_id and i.status = 'ACTIVE'
             where s.tenant_id = ?
               and upper(coalesce(s.model_type, '')) = 'SOURCE'
               and upper(coalesce(s.layer, '')) = 'ODS'
             order by s.name, s.id
            """,
            (rs, n) -> {
                String pkg = rs.getString("dbt_project_key");
                if (!StringUtils.hasText(pkg)) pkg = "legacy";
                String tbl = rs.getString("table_name");
                if (!StringUtils.hasText(tbl)) tbl = rs.getString("name");
                return new LegacyOdsModel(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getObject("plan_id", UUID.class),
                    rs.getObject("domain_id", UUID.class),
                    rs.getString("status"),
                    rs.getInt("revision"),
                    pkg.trim().toLowerCase(Locale.ROOT),
                    rs.getString("dbt_unique_id"),
                    rs.getString("grain_statement"),
                    rs.getString("owner_dept"),
                    rs.getString("target_schema"),
                    tbl.trim().toLowerCase(Locale.ROOT)
                );
            },
            tenant
        );
    }

    private List<OdsTemplateColumn> extractLegacyColumns(String tenant, LegacyOdsModel model) {
        // 1. Try dts_columns from modeling_dbt_artifact SQL
        List<String> sqls = jdbc.queryForList(
            "select content from modeling_dbt_artifact where model_spec_id = ? and artifact_type = 'SQL' order by revision desc limit 1",
            String.class,
            model.id()
        );
        if (!sqls.isEmpty() && StringUtils.hasText(sqls.getFirst()) && sqls.getFirst().contains("dts_columns")) {
            try {
                List<Map<String, Object>> declared = OdsDeclaredColumns.fromModelSql(sqls.getFirst());
                List<OdsTemplateColumn> cols = new ArrayList<>(declared.size());
                for (Map<String, Object> c : declared) {
                    String name = String.valueOf(c.getOrDefault("name", "")).trim().toLowerCase(Locale.ROOT);
                    if (name.isEmpty()) continue;
                    String type = String.valueOf(c.getOrDefault("data_type", "text"));
                    boolean nullable = !Boolean.FALSE.equals(c.get("nullable"));
                    boolean identity = Boolean.TRUE.equals(c.get("identity"));
                    String def = c.get("default") == null ? null : String.valueOf(c.get("default"));
                    cols.add(OdsTemplateColumn.of(name, name, type, nullable, identity, identity, def, null));
                }
                if (!cols.isEmpty()) return cols;
            } catch (IllegalArgumentException ignored) {}
        }
        // 2. Fallback to latest modeling_model_spec_revision spec_json fields
        List<String> specs = jdbc.queryForList(
            "select spec_json from modeling_model_spec_revision where model_spec_id = ? order by revision desc limit 1",
            String.class,
            model.id()
        );
        if (!specs.isEmpty() && StringUtils.hasText(specs.getFirst())) {
            try {
                JsonNode root = objectMapper.readTree(specs.getFirst());
                JsonNode fields = root.path("fields");
                if (fields.isArray()) {
                    List<OdsTemplateColumn> cols = new ArrayList<>();
                    for (JsonNode f : fields) {
                        String name = f.path("name").asText("").trim().toLowerCase(Locale.ROOT);
                        if (name.isEmpty()) continue;
                        String type = f.path("dataType").asText("text");
                        String label = f.path("displayName").asText(f.path("description").asText(name));
                        String desc = f.path("description").asText(null);
                        boolean nullable = f.path("nullable").asBoolean(true);
                        boolean pk = "KEY".equalsIgnoreCase(f.path("role").asText(""));
                        cols.add(OdsTemplateColumn.of(name, label, type, nullable && !pk, pk, false, null, desc));
                    }
                    if (!cols.isEmpty()) return cols;
                }
            } catch (Exception ignored) {}
        }
        return List.of();
    }

    private List<DownstreamModelRef> findDownstreamModels(String tenant, UUID odsModelId) {
        Map<UUID, DownstreamModelRef> result = new LinkedHashMap<>();
        String idText = odsModelId.toString();
        jdbc.query(
            """
            select s.id, s.name, coalesce(s.layer, s.model_type, 'MODEL') as layer
              from modeling_model_spec s
             where s.tenant_id = ?
               and s.id <> ?
               and (
                   exists (select 1 from jsonb_array_elements(coalesce(s.depends_on, '[]'::jsonb)) elem where elem->>'modelSpecId' = ?)
                   or exists (select 1 from modeling_model_implementation i where i.tenant_id = s.tenant_id and i.model_spec_id = s.id
                       and exists (select 1 from jsonb_array_elements(coalesce(i.inputs_json, '[]'::jsonb)) inp where inp->>'modelSpecId' = ?))
                   or exists (select 1 from modeling_lineage_edge e where e.from_model_spec_id = ? and e.to_model_spec_id = s.id)
               )
             order by s.name
            """,
            rs -> {
                UUID id = rs.getObject("id", UUID.class);
                result.putIfAbsent(id, new DownstreamModelRef(id, rs.getString("name"), rs.getString("layer")));
            },
            tenant,
            odsModelId,
            idText,
            idText,
            odsModelId
        );
        return List.copyOf(result.values());
    }

    private int countActiveOdsOperations(String tenant, List<LegacyOdsModel> models) {
        if (models.isEmpty()) return 0;
        UUID[] odsIds = models.stream().map(LegacyOdsModel::id).toArray(UUID[]::new);
        int active = 0;
        active += countQuery(
            "select count(*) from modeling_ods_rebuild where tenant_id = ? and model_spec_id = any(?) and state = 'ACTIVE'",
            tenant,
            odsIds
        );
        active += countQuery(
            "select count(*) from modeling_ods_preparation where tenant_id = ? and model_spec_id = any(?) and state = 'RUNNING'",
            tenant,
            odsIds
        );
        active += countQuery(
            "select count(*) from modeling_pipeline_run where tenant_id = ? and model_spec_id = any(?) and status in ('PENDING','CLAIMED','QUEUED','SUBMITTED','RUNNING')",
            tenant,
            odsIds
        );
        return active;
    }

    private boolean hasConfirmedTarget(String tenant, UUID modelSpecId) {
        return countQuery(
            "select count(*) from modeling_ods_target where tenant_id = ? and model_spec_id = ? and data_state = 'READY_CONFIRMED'",
            tenant,
            modelSpecId
        ) > 0;
    }

    private int countTableRowsForOds(String tenant, String table, List<LegacyOdsModel> models) {
        if (models.isEmpty()) return 0;
        UUID[] odsIds = models.stream().map(LegacyOdsModel::id).toArray(UUID[]::new);
        return countQuery("select count(*) from " + table + " where tenant_id = ? and model_spec_id = any(?)", tenant, odsIds);
    }

    private int countScheduleEntriesForOds(String tenant, List<LegacyOdsModel> models) {
        if (models.isEmpty()) return 0;
        UUID[] odsIds = models.stream().map(LegacyOdsModel::id).toArray(UUID[]::new);
        return countQuery(
            "select count(*) from modeling_plan_execution_binding_entry where tenant_id = ? and model_spec_id = any(?)",
            tenant,
            odsIds
        );
    }

    private int countDanglingDownstreamRefs(String tenant) {
        return countQuery(
            """
            select count(*)
              from modeling_model_spec s
             where s.tenant_id = ?
               and exists (
                   select 1
                     from jsonb_array_elements(coalesce(s.depends_on, '[]'::jsonb)) elem
                    where elem->>'modelSpecId' is not null
                      and not exists (
                          select 1 from modeling_model_spec u
                           where u.tenant_id = s.tenant_id and u.id::text = elem->>'modelSpecId'
                      )
               )
            """,
            tenant
        );
    }

    private int countQuery(String sql, Object... args) {
        try {
            Integer count = jdbc.queryForObject(sql, Integer.class, args);
            return count == null ? 0 : count;
        } catch (org.springframework.jdbc.BadSqlGrammarException ignored) {
            return 0;
        }
    }

    private String resolveRuntimeSchema() {
        if (dbtConfigService != null) {
            try {
                var cfg = dbtConfigService.loadRuntimeConfig();
                if (cfg != null && StringUtils.hasText(cfg.schema())) {
                    return cfg.schema().trim().toLowerCase(Locale.ROOT);
                }
            } catch (RuntimeException ignored) {}
        }
        return "public";
    }

    private String effectiveTenant(String tenantId) {
        return StringUtils.hasText(tenantId) ? tenantId.trim() : defaultTenantId;
    }

    private record LegacyOdsModel(
        UUID id,
        String name,
        UUID planId,
        UUID domainId,
        String status,
        int revision,
        String packageKey,
        String dbtUniqueId,
        String grainStatement,
        String ownerDept,
        String schemaName,
        String tableName
    ) {}
}
