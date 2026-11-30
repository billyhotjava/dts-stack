package com.yuzhi.dts.platform.repository.modeling;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.etl.PlatformDbtMacros;
import com.yuzhi.dts.platform.service.modeling.RuntimeProvidedDbtMacros;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;

/** Imported models share technical SQL with other owners from the same import run. */
final class ImportedDbtTechnicalDependencies {
    private ImportedDbtTechnicalDependencies() {}

    private static final int MAX_FILES = 5000;
    private static final long MAX_BYTES = 100L * 1024L * 1024L;

    private static final String PINS = """
        jsonb_to_recordset(?::jsonb) p(id uuid, revision integer, checksum text,
            impl_revision integer, impl_checksum text, node text)
        """;

    // Gate the larger history lookup on the structured dependency artifact produced by dbt imports.
    private static final String HAS_DEPENDENCIES = """
        select exists(select 1 from %s
            join modeling_dbt_artifact a on a.model_spec_id=p.id and a.revision=p.revision
             and a.model_checksum=p.checksum and a.implementation_revision=p.impl_revision and a.dbt_unique_id=p.node
            where a.ownership='DBT_MANAGED' and a.artifact_type='DEPENDENCY' and a.node_kind='MODEL'
              and a.status in ('COMPILED','IMPORTED') and a.content <> '[]')
        """.formatted(PINS);

    // UNION on (root, run, node) visits a diamond just once and terminates even for a corrupted cycle.
    // Only technical declarations are traversed: business models, sources and ODS bridges retain their
    // existing version selection. A skipped consumer in a later import cannot redefine an old root.
    private static final String SHARED_NODES = """
        with recursive roots as (
            select p.*, impl.tenant_id, impl.plan_id, deps.project_key, deps.content as dependencies,
                   coalesce(encode(sha256(convert_to(deps.content,'UTF8')),'hex')=deps.content_checksum,false) as dependencies_verified,
                   coalesce(deps.content is json array,false) as dependencies_json_array,
                   ver.inputs_json->0->'config'->>'technicalClosureChecksum' as closure_checksum
              from %s
              join modeling_model_implementation impl on impl.tenant_id=? and impl.plan_id=? and impl.model_spec_id=p.id
              join modeling_model_implementation_revision ver on ver.tenant_id=impl.tenant_id and ver.implementation_id=impl.id
               and ver.revision=p.impl_revision and ver.content_checksum=p.impl_checksum and ver.ownership='DBT_MANAGED'
              join modeling_dbt_artifact deps on deps.plan_id=impl.plan_id and deps.model_spec_id=p.id
               and deps.revision=p.revision and deps.model_checksum=p.checksum and deps.implementation_revision=p.impl_revision
               and deps.dbt_unique_id=p.node and deps.artifact_type='DEPENDENCY' and deps.node_kind='MODEL'
               and deps.ownership=ver.ownership and deps.status in ('COMPILED','IMPORTED')
             where deps.content <> '[]'
        ), origins as (
            select distinct roots.id, roots.project_key, roots.plan_id, roots.tenant_id, r.run_id
              from roots join modeling_model_spec_import_apply_result r on r.model_spec_id=roots.id
               and r.model_revision=roots.revision and r.model_checksum=roots.checksum
               and r.implementation_revision=roots.impl_revision and r.implementation_checksum=roots.impl_checksum
               and r.dbt_unique_id=roots.node and (r.project_key=roots.project_key or r.project_key is null)
               and (r.status in ('CREATED','UPDATED') or (r.status='SKIPPED' and r.artifact_count>0))
              join modeling_model_spec_import_apply_attempt a on a.id=r.attempt_id and a.run_id=r.run_id
               and a.tenant_id=roots.tenant_id and a.plan_id=roots.plan_id and a.operation_type='APPLY'
        ), owners as (
            select distinct 'run:' || o.run_id as scope, o.project_key, o.plan_id, r.model_spec_id, r.model_revision,
                   r.model_checksum, r.implementation_revision
              from (select distinct run_id,project_key,plan_id,tenant_id from origins) o
              join modeling_model_spec_import_apply_result r on r.run_id=o.run_id
               and (r.project_key=o.project_key or (r.project_key is null and exists (
                     select 1 from modeling_dbt_artifact business
                      where business.plan_id=o.plan_id and business.project_key=o.project_key and business.model_spec_id=r.model_spec_id
                        and business.revision=r.model_revision and business.model_checksum=r.model_checksum
                        and business.implementation_revision=r.implementation_revision and business.dbt_unique_id=r.dbt_unique_id
                        and business.ownership='DBT_MANAGED' and business.artifact_type='SQL' and business.node_kind='MODEL')))
               and (r.status in ('CREATED','UPDATED') or (r.status='SKIPPED' and r.artifact_count>0))
              join modeling_model_spec_import_apply_attempt a on a.id=r.attempt_id and a.run_id=r.run_id
               and a.tenant_id=o.tenant_id and a.plan_id=o.plan_id and a.operation_type='APPLY'
              join modeling_model_implementation i on i.tenant_id=o.tenant_id and i.plan_id=o.plan_id and i.model_spec_id=r.model_spec_id
              join modeling_model_implementation_revision v on v.tenant_id=i.tenant_id and v.implementation_id=i.id
               and v.revision=r.implementation_revision and v.content_checksum=r.implementation_checksum and v.ownership='DBT_MANAGED'
            union all
            select 'root:' || r.id,r.project_key,r.plan_id,r.id,r.revision,r.checksum,r.impl_revision from roots r
             where not exists(select 1 from origins o where o.id=r.id)
        ), technical as not materialized (
            select o.scope,a.*
              from owners o join modeling_dbt_artifact a on a.plan_id=o.plan_id and a.project_key=o.project_key
               and a.model_spec_id=o.model_spec_id and a.revision=o.model_revision and a.model_checksum=o.model_checksum
               and a.implementation_revision=o.implementation_revision and a.ownership='DBT_MANAGED'
               and a.status='IMPORTED' and a.node_kind in ('STG','EPHEMERAL')
        ), walk(id,scope,project_key,node,invalid_dependency) as (
            select r.id,coalesce('run:' || o.run_id,'root:' || r.id),r.project_key,
                   case when r.dependencies_verified and r.dependencies_json_array then elem.value else '' end,
                   not (r.dependencies_verified and r.dependencies_json_array)
              from roots r left join origins o using (id)
              left join lateral jsonb_array_elements_text(
                   case when r.dependencies_verified and r.dependencies_json_array then r.dependencies::jsonb else '[]'::jsonb end
              ) elem(value) on true
             where not (r.dependencies_verified and r.dependencies_json_array) or elem.value is not null
            union
            select w.id,w.scope,w.project_key,
                   case when coalesce(d.content is json array,false) then elem.value else w.node end,
                   not coalesce(d.content is json array,false)
              from walk w
              join technical d on not w.invalid_dependency
               and d.scope=w.scope and d.project_key=w.project_key
               and d.dbt_unique_id=w.node and d.artifact_type='DEPENDENCY'
              left join lateral jsonb_array_elements_text(
                   case when coalesce(d.content is json array,false) then d.content::jsonb else '[]'::jsonb end
              ) elem(value) on true
             where not coalesce(d.content is json array,false) or elem.value is not null
        )
        select w.id,w.scope,w.node,w.invalid_dependency,r.closure_checksum,
               a.id as file_id,a.artifact_type,a.node_kind,a.path,a.materialization,a.content_checksum,octet_length(a.content) as bytes,
               count(a.id) over(partition by w.id,w.scope,w.node,a.model_spec_id,a.revision,a.implementation_revision) as file_count
          from walk w join roots r on r.id=w.id
          left join technical a on not w.invalid_dependency
           and a.scope=w.scope and a.project_key=w.project_key and a.dbt_unique_id=w.node
           and a.artifact_type in ('SQL','CONFIG','DEPENDENCY')
        """.formatted(PINS);

    static List<CandidateArtifactEntry> attach(JdbcTemplate jdbc, String tenant, UUID plan,
        List<CandidateArtifactEntry> entries, Function<String, ? extends RuntimeException> unavailable) {
        if (entries.isEmpty()) return entries;
        ArrayNode pins = JsonNodeFactory.instance.arrayNode();
        Map<UUID, String> names = new HashMap<>();
        for (var entry : entries) {
            pins.addObject().put("id", entry.modelSpecId().toString()).put("node", entry.dbtUniqueId())
                .put("revision", entry.modelRevision()).put("checksum", entry.modelChecksum())
                .put("impl_revision", entry.implementationRevision()).put("impl_checksum", entry.implementationChecksum());
            names.put(entry.modelSpecId(), entry.dbtUniqueId());
        }
        String parameters = pins.toString();
        if (!Boolean.TRUE.equals(jdbc.queryForObject(HAS_DEPENDENCIES, Boolean.class, parameters))) return entries;

        Map<UUID, Map<String, Closure>> histories = new HashMap<>();
        Map<UUID, File> filesById = new HashMap<>();
        jdbc.query(SHARED_NODES, row -> {
            UUID id = row.getObject("id", UUID.class);
            String root = names.get(id);
            String node = row.getString("node");
            if (row.getBoolean("invalid_dependency")) {
                throw conflict(root, node == null || node.isBlank() ? root : node, unavailable);
            }
            var history = histories.computeIfAbsent(id, ignored -> new HashMap<>());
            String expected = row.getString("closure_checksum");
            var closure = history.computeIfAbsent(row.getString("scope"), ignored -> new Closure(expected));
            var files = closure.nodes.computeIfAbsent(node, ignored -> new HashMap<>());
            UUID fileId = row.getObject("file_id", UUID.class);
            if (fileId != null) {
                if ((node.startsWith("model.") || node.startsWith("macro.")) && row.getInt("file_count") != 3) {
                    throw conflict(root, node, unavailable);
                }
                var file = new File(fileId, root, node, row.getString("path"), row.getString("content_checksum"),
                    row.getString("node_kind"), row.getString("materialization"), row.getInt("bytes"));
                filesById.put(fileId, file);
                var previous = files.putIfAbsent(row.getString("artifact_type"), file);
                if (previous != null && !previous.sameDeclaration(file)) throw conflict(root, node, unavailable);
            }
        }, parameters, tenant, plan);

        if (histories.isEmpty()) return entries;
        var contents = loadContents(jdbc, filesById, unavailable);
        List<CandidateArtifactEntry> result = new ArrayList<>(entries.size());
        boolean expanded = false;
        Map<String, CandidateArtifact> shared = new HashMap<>();
        for (var entry : entries) {
            var historiesForRoot = histories.get(entry.modelSpecId());
            if (historiesForRoot == null) {
                result.add(entry);
                continue;
            }
            Map<String, CandidateArtifact> selected = null;
            for (Closure closure : historiesForRoot.values()) {
                var resolved = closure.artifacts(entry.dbtUniqueId(), contents, unavailable);
                if (selected != null && !selected.equals(resolved)) {
                    throw conflict(entry.dbtUniqueId(), String.join("、", closure.nodes.keySet()), unavailable);
                }
                selected = resolved;
            }
            for (var file : selected.values()) {
                var prior = shared.putIfAbsent(file.path(), file);
                if (prior != null && !prior.equals(file)) throw conflict(entry.dbtUniqueId(), file.path(), unavailable);
            }
            var complete = attachFiles(entry, selected, unavailable);
            result.add(complete);
            expanded |= complete != entry;
        }
        if (!expanded) return entries;
        Set<String> files = new HashSet<>();
        long bytes = 0;
        for (var entry : result) {
            for (var file : entry.artifacts()) {
                if (files.add(file.path() + ":" + file.contentChecksum())) {
                    bytes += file.content().getBytes(StandardCharsets.UTF_8).length;
                    if (files.size() > MAX_FILES || bytes > MAX_BYTES) {
                        throw unavailable.apply("模型 " + entry.dbtUniqueId() + " 的技术依赖超过运行包读取上限");
                    }
                }
            }
        }
        return List.copyOf(result);
    }

    /** Read each pinned SQL/CONFIG/DEPENDENCY file only once even for many independent consumers. */
    private static Map<UUID, String> loadContents(JdbcTemplate jdbc, Map<UUID, File> files,
        Function<String, ? extends RuntimeException> unavailable) {
        if (files.isEmpty()) return Map.of();
        long sqlFiles = files.values().stream().filter(file -> file.path().endsWith(".sql")).count();
        long bytes = files.values().stream().mapToLong(File::bytes).sum();
        if (sqlFiles > MAX_FILES || bytes > MAX_BYTES) throw unavailable.apply("共享技术依赖超过运行包读取上限");
        String ids = files.keySet().stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
        Map<UUID, String> contents = new HashMap<>();
        jdbc.query("select id,content from modeling_dbt_artifact where id=any(?::uuid[])", row -> {
            var file = files.get(row.getObject("id", UUID.class));
            String content = row.getString("content");
            if (content == null || !ModelPackageChecksum.sha256Text(content).equals(file.checksum())) {
                throw conflict(file.root(), file.node(), unavailable);
            }
            contents.put(file.id(), content);
        }, ids);
        if (contents.size() != files.size()) {
            var missing = files.values().stream().filter(file -> !contents.containsKey(file.id())).findFirst().orElseThrow();
            throw conflict(missing.root(), missing.node(), unavailable);
        }
        return contents;
    }

    /** Preserve all original artifacts, including duplicate paths which the existing packager validates. */
    private static CandidateArtifactEntry attachFiles(CandidateArtifactEntry entry, Map<String, CandidateArtifact> selected,
        Function<String, ? extends RuntimeException> unavailable) {
        if (selected.isEmpty()) return entry;
        var missing = new LinkedHashMap<>(selected);
        for (var existing : entry.artifacts()) {
            var imported = selected.get(existing.path());
            if (imported != null && !imported.equals(existing)) throw conflict(entry.dbtUniqueId(), existing.path(), unavailable);
            missing.remove(existing.path());
        }
        if (missing.isEmpty()) return entry;
        List<CandidateArtifact> complete = new ArrayList<>(entry.artifacts());
        complete.addAll(missing.values());
        return new CandidateArtifactEntry(entry.modelSpecId(), entry.modelRevision(), entry.modelChecksum(),
            entry.implementationRevision(), entry.implementationChecksum(), entry.dbtUniqueId(), complete, entry.reviewedTable());
    }

    private record File(UUID id, String root, String node, String path, String checksum, String kind,
                        String materialization, int bytes) {
        boolean sameDeclaration(File other) {
            return path.equals(other.path) && checksum.equals(other.checksum) && kind.equals(other.kind)
                && Objects.equals(materialization, other.materialization);
        }
    }

    private static final class Closure {
        final String expected;
        final Map<String, Map<String, File>> nodes = new TreeMap<>();

        Closure(String expected) { this.expected = expected; }

        Map<String, CandidateArtifact> artifacts(String root, Map<UUID, String> contents,
            Function<String, ? extends RuntimeException> unavailable) {
            Map<String, CandidateArtifact> result = new LinkedHashMap<>();
            StringBuilder digest = new StringBuilder();
            for (var node : nodes.entrySet()) {
                var files = node.getValue();
                if (files.isEmpty()) continue;  // source, ODS, or independently pinned business model
                var sql = files.get("SQL");
                digest.append(node.getKey()).append('=').append(sql == null ? "" : sql.checksum()).append('\n');
                // Platform/runtime macro copies still contribute to technicalClosureChecksum, while package-defined
                // business macros (macros/*.sql) travel with every consumer model so partial runs stay self-contained.
                if (node.getKey().startsWith("macro.")) {
                    var config = files.get("CONFIG");
                    var dependencies = files.get("DEPENDENCY");
                    if (sql == null || config == null || dependencies == null || !sql.path().startsWith("macros/")
                        || !sql.path().endsWith(".sql") || !config.path().equals(sql.path() + "#config")
                        || !dependencies.path().equals(sql.path() + "#dependency")) {
                        throw conflict(root, node.getKey(), unavailable);
                    }
                    String sqlContent = contents.get(sql.id());
                    if (RuntimeProvidedDbtMacros.contains(sql.path(), sqlContent)
                        || PlatformDbtMacros.isLegacyPlatformPath(sql.path())) {
                        continue;
                    }
                    if (PlatformDbtMacros.isPlatformPath(sql.path())) {
                        throw conflict(root, node.getKey(), unavailable);
                    }
                    var file = new CandidateArtifact(sql.path(), sql.checksum(), sqlContent, sql.kind(), sql.materialization());
                    var prior = result.putIfAbsent(file.path(), file);
                    if (prior != null && !prior.equals(file)) throw conflict(root, node.getKey(), unavailable);
                    continue;
                }
                if (!node.getKey().startsWith("model.")) continue;
                var config = files.get("CONFIG");
                var dependencies = files.get("DEPENDENCY");
                if (sql == null || config == null || dependencies == null || !sql.path().startsWith("models/")
                    || !sql.path().endsWith(".sql") || !config.path().equals(sql.path() + "#config")
                    || !dependencies.path().equals(sql.path() + "#dependency")) {
                    throw conflict(root, node.getKey(), unavailable);
                }
                var sqlContent = contents.get(sql.id());
                var configContent = contents.get(config.id());
                var file = new CandidateArtifact(sql.path(), sql.checksum(), sqlContent, sql.kind(), sql.materialization(),
                    DbtArtifactExecutionSettings.read(configContent, sql.path()));
                var prior = result.putIfAbsent(file.path(), file);
                if (prior != null && !prior.equals(file)) throw conflict(root, node.getKey(), unavailable);
            }
            if (expected != null && !expected.equals(ModelPackageChecksum.sha256Text(digest.toString()))) {
                throw conflict(root, String.join("、", nodes.keySet()), unavailable);
            }
            return result;
        }
    }

    private static RuntimeException conflict(String root, String node, Function<String, ? extends RuntimeException> unavailable) {
        return unavailable.apply("模型 " + root + " 的技术依赖 " + node + " 缺少完整且一致的固定版本产物");
    }
}
