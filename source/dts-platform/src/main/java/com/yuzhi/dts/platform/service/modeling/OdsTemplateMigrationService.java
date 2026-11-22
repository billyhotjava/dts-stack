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
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 * active references without deleting downstream models or historical run/release records, preserves
 * confirmed historical readiness at physical-table granularity, removes blocking ODS operational rows
 * (target, preparation, fence, rebuild, build_wait, schedule entries), and retires ODS ModelSpecs in place
 * with {@code status = 'RETIRED_TO_TEMPLATE'} and {@code import_reset_id}.
 */
@Service
public class OdsTemplateMigrationService {

    public static final String RETIRED_STATUS = "RETIRED_TO_TEMPLATE";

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

        public int odsModelsRetired() {
            return odsModelsRemoved;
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
            // Re-entrant cleanup strictly scoped to already-retired SOURCE/ODS models; never touches non-ODS tenant rows.
            List<UUID> retiredIds = loadAllOdsModelIds(tenant);
            if (retiredIds.isEmpty()) {
                return new ExecuteResult(true, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, List.of());
            }
            UUID[] odsIds = retiredIds.toArray(UUID[]::new);
            int preserved = preserveConfirmedReadiness(tenant, odsIds);
            int detached = detachDownstreamReferences(tenant, odsIds);
            BlockingCleanupCounts cleaned = removeBlockingOdsControlRows(tenant, odsIds);
            return new ExecuteResult(
                true, 0, 0, 0, preserved, detached,
                cleaned.scheduleEntries(), cleaned.targets(), cleaned.preparations(), cleaned.rebuilds(), 0, List.of()
            );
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
            List<OdsTemplateColumn> columns = extractLegacyColumns(m);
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

        // 3. Detach active downstream head references to ODS ModelSpecs without deleting downstream models or history
        int detachedDownstreams = detachDownstreamReferences(tenant, odsIds);

        // 4. Remove only operational/blocking ODS control records (keeping run & release history intact!)
        BlockingCleanupCounts cleaned = removeBlockingOdsControlRows(tenant, odsIds);

        // 5. Retire ODS ModelSpecs and implementations in place (status = RETIRED_TO_TEMPLATE + import_reset_id)
        int modelsRetired = retireOdsModelsInPlace(tenant, odsIds);

        return new ExecuteResult(
            true,
            created,
            updated,
            skipped,
            preserved,
            detachedDownstreams,
            cleaned.scheduleEntries(),
            cleaned.targets(),
            cleaned.preparations(),
            cleaned.rebuilds(),
            modelsRetired,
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
        int remainingOdsModels = countIfTableExists(
            "modeling_model_spec",
            """
            select count(*)
              from modeling_model_spec
             where tenant_id = ?
               and upper(coalesce(model_type, '')) = 'SOURCE'
               and upper(coalesce(layer, '')) = 'ODS'
               and upper(coalesce(status, '')) <> 'RETIRED_TO_TEMPLATE'
            """,
            tenant
        );
        int remainingTargets = countOdsScopedRows(tenant, "modeling_ods_target");
        int remainingPreps = countOdsScopedRows(tenant, "modeling_ods_preparation");
        int remainingRebuilds = countOdsScopedRows(tenant, "modeling_ods_rebuild");
        int migratedTemplates = countIfTableExists(
            "modeling_ods_template",
            "select count(*) from modeling_ods_template where tenant_id = ?",
            tenant
        );
        int preservedConfirmations = countIfTableExists(
            "modeling_ods_table_readiness_confirmation",
            "select count(*) from modeling_ods_table_readiness_confirmation where tenant_id = ?",
            tenant
        );
        int danglingDownstreams = countDanglingDownstreamRefs(tenant);

        List<String> findings = new ArrayList<>();
        if (remainingOdsModels > 0) findings.add("仍有 " + remainingOdsModels + " 个未退役的 SOURCE/ODS 模型");
        if (remainingTargets > 0) findings.add("仍有 " + remainingTargets + " 条未清理的 ODS modeling_ods_target 记录");
        if (remainingPreps > 0) findings.add("仍有 " + remainingPreps + " 条未清理的 ODS modeling_ods_preparation 记录");
        if (remainingRebuilds > 0) findings.add("仍有 " + remainingRebuilds + " 条未清理的 ODS modeling_ods_rebuild 记录");
        if (danglingDownstreams > 0) findings.add("检测到 " + danglingDownstreams + " 条下游未解耦或悬空的模型依赖引用");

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

    private record BlockingCleanupCounts(int scheduleEntries, int targets, int preparations, int rebuilds) {}

    private BlockingCleanupCounts removeBlockingOdsControlRows(String tenant, UUID[] odsIds) {
        int schedRemoved = updateIfTableExists(
            "modeling_plan_execution_binding_entry",
            "delete from modeling_plan_execution_binding_entry where tenant_id = ? and model_spec_id = any(?)",
            tenant,
            odsIds
        );
        updateIfTableExists(
            "modeling_build_wait",
            "delete from modeling_build_wait where tenant_id = ? and model_spec_id = any(?)",
            tenant,
            odsIds
        );
        updateIfTableExists(
            "modeling_ods_generation_fence",
            "delete from modeling_ods_generation_fence where tenant_id = ? and model_spec_id = any(?)",
            tenant,
            odsIds
        );
        if (tableExists("modeling_ods_ingestion_evidence") && tableExists("modeling_ods_target")) {
            jdbc.update(
                "delete from modeling_ods_ingestion_evidence where target_id in (select id from modeling_ods_target where tenant_id = ? and model_spec_id = any(?))",
                tenant,
                odsIds
            );
        }
        int rebuildsRemoved = updateIfTableExists(
            "modeling_ods_rebuild",
            "delete from modeling_ods_rebuild where tenant_id = ? and model_spec_id = any(?)",
            tenant,
            odsIds
        );
        int prepsRemoved = updateIfTableExists(
            "modeling_ods_preparation",
            "delete from modeling_ods_preparation where tenant_id = ? and model_spec_id = any(?)",
            tenant,
            odsIds
        );
        int targetsRemoved = updateIfTableExists(
            "modeling_ods_target",
            "delete from modeling_ods_target where tenant_id = ? and model_spec_id = any(?)",
            tenant,
            odsIds
        );
        return new BlockingCleanupCounts(schedRemoved, targetsRemoved, prepsRemoved, rebuildsRemoved);
    }

    private int retireOdsModelsInPlace(String tenant, UUID[] odsIds) {
        updateIfTableExists(
            "modeling_model_implementation",
            """
            update modeling_model_implementation
               set import_reset_id = coalesce(import_reset_id, md5('ods-template-migration:' || model_spec_id::text)::uuid),
                   last_modified_date = current_timestamp
             where tenant_id = ? and model_spec_id = any(?)
            """,
            tenant,
            odsIds
        );
        return jdbc.update(
            """
            update modeling_model_spec
               set status = 'RETIRED_TO_TEMPLATE',
                   import_reset_id = coalesce(import_reset_id, md5('ods-template-migration:' || id::text)::uuid),
                   last_modified_date = current_timestamp
             where tenant_id = ?
               and id = any(?)
               and upper(coalesce(status, '')) <> 'RETIRED_TO_TEMPLATE'
            """,
            tenant,
            odsIds
        );
    }

    private int preserveConfirmedReadiness(String tenant, UUID[] odsIds) {
        if (!tableExists("modeling_ods_target")) {
            return 0;
        }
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
        int updatedImpls = 0;
        if (tableExists("modeling_model_implementation")) {
            // Preserve ck_modeling_implementation_input_payload: if removing ODS upstream inputs empties an UPSTREAM_MODEL array,
            // transition input_mode to GENERATED with a valid DBT generator descriptor and strip joins.
            updatedImpls = jdbc.update(
                """
                with filtered as (
                    select i.id,
                           coalesce(
                               (select jsonb_agg(elem)
                                  from jsonb_array_elements(coalesce(i.inputs_json, '[]'::jsonb)) elem
                                 where not (coalesce(elem->>'modelSpecId', '') = any(?))),
                               '[]'::jsonb
                           ) as remaining_inputs,
                           i.project_key,
                           i.dbt_unique_id,
                           coalesce(i.settings_json, '{}'::jsonb) - 'joins' as clean_settings
                      from modeling_model_implementation i
                     where i.tenant_id = ?
                       and not (i.model_spec_id = any(?))
                       and i.input_mode = 'UPSTREAM_MODEL'
                       and exists (
                           select 1 from jsonb_array_elements(coalesce(i.inputs_json, '[]'::jsonb)) elem
                            where coalesce(elem->>'modelSpecId', '') = any(?)
                       )
                )
                update modeling_model_implementation target
                   set input_mode = case when jsonb_array_length(f.remaining_inputs) = 0 then 'GENERATED' else target.input_mode end,
                       inputs_json = case
                           when jsonb_array_length(f.remaining_inputs) = 0 then
                               jsonb_build_array(
                                   jsonb_build_object(
                                       'generatorType', 'DBT',
                                       'config', jsonb_build_object(
                                           'projectKey', coalesce(f.project_key, 'legacy'),
                                           'dbtUniqueId', coalesce(f.dbt_unique_id, 'model.legacy.migrated')
                                       )
                                   )
                               )
                           else f.remaining_inputs
                       end,
                       field_mappings_json = case when jsonb_array_length(f.remaining_inputs) = 0 then '[]'::jsonb else target.field_mappings_json end,
                       settings_json = case when jsonb_array_length(f.remaining_inputs) <= 1 then f.clean_settings else target.settings_json end
                  from filtered f
                 where target.id = f.id
                """,
                odsIdTexts,
                tenant,
                odsIds,
                odsIdTexts
            );
        }
        updateIfTableExists(
            "modeling_model_definition_input",
            "delete from modeling_model_definition_input where tenant_id = ? and upstream_model_id = any(?) and not (owner_model_id = any(?))",
            tenant,
            odsIds,
            odsIds
        );
        updateIfTableExists(
            "modeling_lineage_edge",
            "delete from modeling_lineage_edge where from_model_spec_id = any(?) or to_model_spec_id = any(?)",
            odsIds,
            odsIds
        );
        return Math.max(updatedSpecs, updatedImpls);
    }

    private List<UUID> loadAllOdsModelIds(String tenant) {
        if (!tableExists("modeling_model_spec")) {
            return List.of();
        }
        List<UUID> ids = jdbc.query(
            """
            select id
              from modeling_model_spec
             where tenant_id = ?
               and upper(coalesce(model_type, '')) = 'SOURCE'
               and upper(coalesce(layer, '')) = 'ODS'
             order by id
            """,
            (rs, n) -> rs.getObject("id", UUID.class),
            tenant
        );
        return ids == null ? List.of() : ids;
    }

    private List<LegacyOdsModel> loadLegacyOdsModels(String tenant) {
        return jdbc.query(
            """
            select s.id, s.name, s.plan_id, s.domain_id, s.status, s.revision,
                   s.grain_statement,
                   s.fields::text as spec_fields_json,
                   i.project_key as dbt_project_key,
                   i.dbt_unique_id as dbt_unique_id,
                   p.owner_department_id as owner_dept,
                   t.schema_name as target_schema,
                   coalesce(
                       t.identifier,
                       i.settings_json->>'targetPhysicalName',
                       nullif(split_part(coalesce(i.dbt_unique_id, ''), '.', 3), ''),
                       s.name
                   ) as table_name
              from modeling_model_spec s
              left join modeling_warehouse_plan p on p.id = s.plan_id and p.tenant_id = s.tenant_id
              left join modeling_ods_target t on t.model_spec_id = s.id and t.tenant_id = s.tenant_id
              left join modeling_model_implementation i
                on i.model_spec_id = s.id and i.tenant_id = s.tenant_id and i.import_reset_id is null
             where s.tenant_id = ?
               and upper(coalesce(s.model_type, '')) = 'SOURCE'
               and upper(coalesce(s.layer, '')) = 'ODS'
               and upper(coalesce(s.status, '')) <> 'RETIRED_TO_TEMPLATE'
               and s.import_reset_id is null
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
                    rs.getString("spec_fields_json"),
                    rs.getString("owner_dept"),
                    rs.getString("target_schema"),
                    tbl.trim().toLowerCase(Locale.ROOT)
                );
            },
            tenant
        );
    }

    private List<OdsTemplateColumn> extractLegacyColumns(LegacyOdsModel model) {
        // 1. Try dts_columns from modeling_dbt_artifact SQL
        if (tableExists("modeling_dbt_artifact")) {
            List<String> sqls = jdbc.queryForList(
                "select content from modeling_dbt_artifact where model_spec_id = ? and artifact_type = 'SQL' order by revision desc limit 1",
                String.class,
                model.id()
            );
            if (sqls != null && !sqls.isEmpty() && StringUtils.hasText(sqls.getFirst()) && sqls.getFirst().contains("dts_columns")) {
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
        }
        // 2. Try fields array directly on modeling_model_spec
        List<OdsTemplateColumn> fromSpecFields = parseFieldsJsonArray(model.specFieldsJson());
        if (!fromSpecFields.isEmpty()) {
            return fromSpecFields;
        }
        // 3. Fallback to latest modeling_model_spec_revision snapshot_json -> fields
        if (tableExists("modeling_model_spec_revision")) {
            List<String> snapshots = jdbc.queryForList(
                "select snapshot_json::text from modeling_model_spec_revision where model_spec_id = ? order by revision desc limit 1",
                String.class,
                model.id()
            );
            if (snapshots != null && !snapshots.isEmpty() && StringUtils.hasText(snapshots.getFirst())) {
                try {
                    JsonNode root = objectMapper.readTree(snapshots.getFirst());
                    List<OdsTemplateColumn> cols = parseFieldsNode(root.path("fields"));
                    if (!cols.isEmpty()) return cols;
                } catch (Exception ignored) {}
            }
        }
        return List.of();
    }

    private List<OdsTemplateColumn> parseFieldsJsonArray(String rawJson) {
        if (!StringUtils.hasText(rawJson)) {
            return List.of();
        }
        try {
            return parseFieldsNode(objectMapper.readTree(rawJson));
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static List<OdsTemplateColumn> parseFieldsNode(JsonNode fields) {
        if (fields == null || !fields.isArray()) {
            return List.of();
        }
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
        return cols;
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
               and upper(coalesce(s.status, '')) <> 'RETIRED_TO_TEMPLATE'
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
        active += countIfTableExists(
            "modeling_ods_rebuild",
            "select count(*) from modeling_ods_rebuild where tenant_id = ? and model_spec_id = any(?) and state = 'ACTIVE'",
            tenant,
            odsIds
        );
        active += countIfTableExists(
            "modeling_ods_preparation",
            "select count(*) from modeling_ods_preparation where tenant_id = ? and model_spec_id = any(?) and state = 'RUNNING'",
            tenant,
            odsIds
        );
        active += countIfTableExists(
            "modeling_pipeline_run",
            "select count(*) from modeling_pipeline_run where tenant_id = ? and model_spec_id = any(?) and status in ('PENDING','CLAIMED','QUEUED','SUBMITTED','RUNNING','UNKNOWN','CANCEL_REQUESTED')",
            tenant,
            odsIds
        );
        return active;
    }

    private boolean hasConfirmedTarget(String tenant, UUID modelSpecId) {
        return countIfTableExists(
            "modeling_ods_target",
            "select count(*) from modeling_ods_target where tenant_id = ? and model_spec_id = ? and data_state = 'READY_CONFIRMED'",
            tenant,
            modelSpecId
        ) > 0;
    }

    private int countTableRowsForOds(String tenant, String table, List<LegacyOdsModel> models) {
        if (models.isEmpty()) return 0;
        UUID[] odsIds = models.stream().map(LegacyOdsModel::id).toArray(UUID[]::new);
        return countIfTableExists(
            table,
            "select count(*) from " + table + " where tenant_id = ? and model_spec_id = any(?)",
            tenant,
            odsIds
        );
    }

    private int countScheduleEntriesForOds(String tenant, List<LegacyOdsModel> models) {
        if (models.isEmpty()) return 0;
        UUID[] odsIds = models.stream().map(LegacyOdsModel::id).toArray(UUID[]::new);
        return countIfTableExists(
            "modeling_plan_execution_binding_entry",
            "select count(*) from modeling_plan_execution_binding_entry where tenant_id = ? and model_spec_id = any(?)",
            tenant,
            odsIds
        );
    }

    private int countOdsScopedRows(String tenant, String table) {
        return countIfTableExists(
            table,
            """
            select count(*)
              from %s t
              join modeling_model_spec s on s.id = t.model_spec_id and s.tenant_id = t.tenant_id
             where t.tenant_id = ?
               and upper(coalesce(s.model_type, '')) = 'SOURCE'
               and upper(coalesce(s.layer, '')) = 'ODS'
            """.formatted(table),
            tenant
        );
    }

    private int countDanglingDownstreamRefs(String tenant) {
        return countIfTableExists(
            "modeling_model_spec",
            """
            select count(*)
              from modeling_model_spec s
             where s.tenant_id = ?
               and upper(coalesce(s.status, '')) <> 'RETIRED_TO_TEMPLATE'
               and exists (
                   select 1
                     from jsonb_array_elements(coalesce(s.depends_on, '[]'::jsonb)) elem
                    where elem->>'modelSpecId' is not null
                      and (
                          not exists (
                              select 1 from modeling_model_spec u
                               where u.tenant_id = s.tenant_id and u.id::text = elem->>'modelSpecId'
                          )
                          or exists (
                              select 1 from modeling_model_spec u
                               where u.tenant_id = s.tenant_id
                                 and u.id::text = elem->>'modelSpecId'
                                 and upper(coalesce(u.status, '')) = 'RETIRED_TO_TEMPLATE'
                          )
                      )
               )
            """,
            tenant
        );
    }

    private boolean tableExists(String tableName) {
        Boolean exists = jdbc.queryForObject(
            "select to_regclass(current_schema() || '.' || ?) is not null",
            Boolean.class,
            tableName
        );
        // When JdbcTemplate is an unstubbed Mockito mock in unit tests, queryForObject returns null.
        return exists == null || exists;
    }

    private int updateIfTableExists(String tableName, String sql, Object... args) {
        if (!tableExists(tableName)) {
            return 0;
        }
        return jdbc.update(sql, args);
    }

    private int countIfTableExists(String tableName, String sql, Object... args) {
        if (!tableExists(tableName)) {
            return 0;
        }
        Integer count = jdbc.queryForObject(sql, Integer.class, args);
        return count == null ? 0 : count;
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
        String specFieldsJson,
        String ownerDept,
        String schemaName,
        String tableName
    ) {}
}
