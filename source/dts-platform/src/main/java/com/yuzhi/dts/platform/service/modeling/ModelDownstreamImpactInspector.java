package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelCheckService.Issue;
import com.yuzhi.dts.platform.service.modeling.ModelCheckService.IssueCategory;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.ResolvedModel;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Precheck inspector exposing downstream model column references and ingestion task field-mapping impacts
 * when a model drops columns or adds required columns without defaults.
 */
@Component
public class ModelDownstreamImpactInspector {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JdbcTemplate jdbc;

    public ModelDownstreamImpactInspector(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<UUID, List<Issue>> inspect(
        String tenantId,
        UUID planId,
        String environment,
        List<ResolvedModel> targetModels,
        Map<UUID, OdsPreparationService.Preparation> odsByModel
    ) {
        if (targetModels == null || targetModels.isEmpty()) return Map.of();
        Map<UUID, List<Issue>> result = new LinkedHashMap<>();
        Map<UUID, Set<String>> previousColumnsByModel = loadPreviousColumns(tenantId, environment,
            targetModels.stream().map(node -> node.model().id()).toList());
        List<DownstreamConsumer> consumers = loadPlanConsumers(tenantId, planId);

        for (ResolvedModel node : targetModels) {
            UUID modelId = node.model().id();
            Set<String> declaredLower = node.model().fields() == null ? Set.of()
                : node.model().fields().stream()
                    .map(ModelField::name)
                    .filter(java.util.Objects::nonNull)
                    .map(name -> name.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toCollection(LinkedHashSet::new));

            Set<String> dropped = new LinkedHashSet<>();
            OdsPreparationService.Preparation ods = odsByModel == null ? null : odsByModel.get(modelId);
            if (ods != null && ods.actualColumns() != null) {
                for (OdsSchemaDiff.Column actual : ods.actualColumns()) {
                    if (actual.name() == null || actual.name().startsWith("_dts_")) continue;
                    if (!declaredLower.contains(actual.name().toLowerCase(Locale.ROOT))) {
                        dropped.add(actual.name());
                    }
                }
            }
            for (String prev : previousColumnsByModel.getOrDefault(modelId, Set.of())) {
                if (!declaredLower.contains(prev.toLowerCase(Locale.ROOT))) {
                    dropped.add(prev);
                }
            }

            List<Issue> modelIssues = new ArrayList<>();
            if (ods != null && ods.review() != null && ods.review().localWriters() != null) {
                for (var writer : ods.review().localWriters()) {
                    Set<String> writerColsLower = writer.columns() == null ? Set.of()
                        : writer.columns().stream().map(c -> c.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
                    for (String col : dropped) {
                        if (writerColsLower.contains(col.toLowerCase(Locale.ROOT))) {
                            modelIssues.add(new Issue(
                                IssueCategory.BEFORE_PUBLISH,
                                "INGESTION_MAPPING_COLUMN_DROPPED",
                                "删除字段 " + col + " 仍被接入任务「" + writer.name() + "」映射引用；构建后请同步调整接入映射或本次跳过",
                                false
                            ));
                        }
                    }
                    if (writer.missingRequired() != null) {
                        for (String req : writer.missingRequired()) {
                            modelIssues.add(new Issue(
                                IssueCategory.BEFORE_PUBLISH,
                                "INGESTION_REQUIRED_COLUMN_ADDED",
                                "新增无默认值必填字段 " + req + "，接入任务「" + writer.name() + "」尚未映射该字段",
                                false
                            ));
                        }
                    }
                }
            }

            if (!dropped.isEmpty()) {
                List<DownstreamConsumer> directConsumers = consumers.stream()
                    .filter(c -> !c.id().equals(modelId) && c.upstreamIds().contains(modelId))
                    .toList();
                for (String col : dropped) {
                    Pattern token = Pattern.compile("(?i)(?<![a-z0-9_])" + Pattern.quote(col) + "(?![a-z0-9_])");
                    List<String> affectedNames = directConsumers.stream()
                        .filter(c -> referencesColumn(c, token))
                        .map(DownstreamConsumer::name)
                        .distinct()
                        .toList();
                    if (!affectedNames.isEmpty()) {
                        modelIssues.add(new Issue(
                            IssueCategory.BEFORE_PUBLISH,
                            "DOWNSTREAM_COLUMN_REFERENCED",
                            "删除字段 " + col + " 仍被下游模型「" + String.join("、", affectedNames)
                                + "」引用；构建自动切换后下游可能运行失败，建议同步修改下游或本次跳过",
                            false
                        ));
                    }
                }
            }

            if (!modelIssues.isEmpty()) {
                result.put(modelId, modelIssues);
            }
        }
        return result;
    }

    private static boolean referencesColumn(DownstreamConsumer consumer, Pattern token) {
        for (String text : consumer.searchTexts()) {
            if (text != null && !text.isBlank() && token.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    private Map<UUID, Set<String>> loadPreviousColumns(String tenantId, String environment, List<UUID> modelIds) {
        if (modelIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", java.util.Collections.nCopies(modelIds.size(), "?"));
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        params.add(environment);
        params.addAll(modelIds);
        Map<UUID, Set<String>> byModel = new LinkedHashMap<>();
        jdbc.query("""
            select distinct on (o.model_spec_id) o.model_spec_id, r.snapshot_json::text as snapshot_json
              from modeling_physical_relation_observation o
              join modeling_pipeline_run p on p.tenant_id = o.tenant_id and p.id = o.pipeline_run_id
              join modeling_model_release_candidate c on c.tenant_id = o.tenant_id and c.id = o.release_candidate_id
              join modeling_model_spec_revision r
                on r.tenant_id = o.tenant_id and r.model_spec_id = o.model_spec_id
               and r.revision = o.model_revision and r.content_checksum = o.model_checksum
             where o.tenant_id = ? and c.environment = ? and o.run_purpose = 'RELEASE_BUILD'
               and o.verified = true and o.relation_exists = true
               and p.status in ('DBT_SUCCEEDED', 'BUILT', 'PUBLISHED')
               and o.model_spec_id in (%s)
             order by o.model_spec_id, o.observed_at desc, o.created_date desc, o.id desc
            """.formatted(placeholders), rs -> {
                UUID id = rs.getObject("model_spec_id", UUID.class);
                byModel.put(id, extractFieldNames(rs.getString("snapshot_json")));
            }, params.toArray());
        return byModel;
    }

    private List<DownstreamConsumer> loadPlanConsumers(String tenantId, UUID planId) {
        return jdbc.query("""
            select s.id, s.name,
                   coalesce(s.depends_on, '[]'::jsonb)::text as depends_on_json,
                   coalesce(s.dimension_refs, '[]'::jsonb)::text as dimension_refs_json,
                   i.field_mappings_json::text as field_mappings_json,
                   i.settings_json::text as settings_json,
                   i.inputs_json::text as inputs_json,
                   sql_art.content as compiled_sql
              from modeling_model_spec s
              left join modeling_model_implementation i
                on i.tenant_id = s.tenant_id and i.model_spec_id = s.id and i.status = 'ACTIVE'
              left join lateral (
                  select a.content from modeling_dbt_artifact a
                   where a.model_spec_id = s.id and a.artifact_type = 'SQL'
                     and a.status in ('COMPILED', 'IMPORTED')
                   order by a.revision desc, a.implementation_revision desc, a.id desc limit 1
              ) sql_art on true
             where s.tenant_id = ? and s.plan_id = ? and s.contract_version = 2 and s.import_reset_id is null
            """, (rs, rowNum) -> {
                Set<UUID> upstreams = new LinkedHashSet<>();
                extractModelIds(rs.getString("depends_on_json"), upstreams);
                extractModelIds(rs.getString("dimension_refs_json"), upstreams);
                List<String> texts = new ArrayList<>();
                texts.add(rs.getString("compiled_sql"));
                texts.add(rs.getString("field_mappings_json"));
                texts.add(rs.getString("settings_json"));
                texts.add(rs.getString("inputs_json"));
                return new DownstreamConsumer(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    upstreams,
                    texts
                );
            }, tenantId, planId);
    }

    private static Set<String> extractFieldNames(String snapshotJson) {
        Set<String> names = new LinkedHashSet<>();
        if (snapshotJson == null || snapshotJson.isBlank()) return names;
        try {
            JsonNode fields = JSON.readTree(snapshotJson).path("fields");
            if (fields.isArray()) {
                for (JsonNode field : fields) {
                    String name = field.path("name").asText("").trim();
                    if (!name.isEmpty()) names.add(name);
                }
            }
        } catch (IOException ignored) {
            // Ignore malformed historical snapshot
        }
        return names;
    }

    private static void extractModelIds(String arrayJson, Set<UUID> sink) {
        if (arrayJson == null || arrayJson.isBlank()) return;
        try {
            JsonNode arr = JSON.readTree(arrayJson);
            if (arr.isArray()) {
                for (JsonNode node : arr) {
                    String raw = node.path("modelSpecId").asText("").trim();
                    if (!raw.isEmpty()) {
                        try {
                            sink.add(UUID.fromString(raw));
                        } catch (IllegalArgumentException ignored) {}
                    }
                }
            }
        } catch (IOException ignored) {}
    }

    private record DownstreamConsumer(UUID id, String name, Set<UUID> upstreamIds, List<String> searchTexts) {}
}
