package com.yuzhi.dts.platform.service.modeling.imports.kit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.SourceBindingSnapshot;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * Offline development kit of a warehouse plan (S106 F1-T01).
 *
 * <p>Gives offline dbt developers the plan's confirmed ODS sources as dbt {@code sources.yml} with the
 * columns as they landed in the platform (not the customer's source DDL), matching empty-table DDL for a
 * local build, project templates, the published schemas and a manifest. Structure only, never data; the
 * export is limited to plan maintainers and audited.
 */
@Service
public class ModelImportOfflineKitService {

    public static final String EXPORT_ACTION = "MODELING_OFFLINE_KIT_EXPORT";
    private static final String KIT_VERSION = "1";
    private static final List<String> SCHEMAS = List.of(
        "dts-meta-v1.schema.json",
        "dts-project-v1.schema.json",
        "dts-retire-v1.schema.json",
        "dts-model-package-v1.schema.json",
        "dts-dbt-schema-v1.schema.json"
    );

    private final ModelSpecImportPreviewRepository previewRepository;
    private final CatalogDatasetRepository datasets;
    private final CatalogTableSchemaRepository tables;
    private final CatalogColumnSchemaRepository columns;
    private final ModelSpecPlanWriteAccessPort planAccess;
    private final WarehousePlanActorProvider actorProvider;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final String tenantId;
    private final Clock clock;

    @Autowired
    public ModelImportOfflineKitService(
        ModelSpecImportPreviewRepository previewRepository,
        CatalogDatasetRepository datasets,
        CatalogTableSchemaRepository tables,
        CatalogColumnSchemaRepository columns,
        ModelSpecPlanWriteAccessPort planAccess,
        WarehousePlanActorProvider actorProvider,
        AuditService auditService,
        ObjectMapper objectMapper,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenantId
    ) {
        this(previewRepository, datasets, tables, columns, planAccess, actorProvider, auditService, objectMapper, tenantId, Clock.systemUTC());
    }

    ModelImportOfflineKitService(
        ModelSpecImportPreviewRepository previewRepository,
        CatalogDatasetRepository datasets,
        CatalogTableSchemaRepository tables,
        CatalogColumnSchemaRepository columns,
        ModelSpecPlanWriteAccessPort planAccess,
        WarehousePlanActorProvider actorProvider,
        AuditService auditService,
        ObjectMapper objectMapper,
        String tenantId,
        Clock clock
    ) {
        this.actorProvider = actorProvider;
        this.previewRepository = previewRepository;
        this.datasets = datasets;
        this.tables = tables;
        this.columns = columns;
        this.planAccess = planAccess;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.tenantId = tenantId;
        this.clock = clock;
    }

    public record Kit(String fileName, byte[] content, int sources) {}

    record KitTable(String namespace, String name, String description, UUID assetId, String classification, List<KitColumn> columns) {}

    record KitColumn(String name, String dataType, String description, boolean technical) {}

    /** A source of an imported package that came from an offline kit, with the columns the package declares. */
    public record KitSourceRef(String assetKey, String name, List<String> columns) {}

    public record FreshnessFinding(String severity, String code, String source, List<String> columns, String message) {}

    public record Freshness(int checkedSources, List<FreshnessFinding> findings) {}

    static final int MAX_FRESHNESS_SOURCES = 2_000;
    static final int MAX_FRESHNESS_COLUMNS = 5_000;

    @Transactional(readOnly = true)
    public Kit export(UUID planId) {
        String actorId = requireMaintainer(planId);
        List<KitTable> kitTables = confirmedTables(planId);
        byte[] content = zip(planId, kitTables);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("actor", actorId);
        payload.put("tenantId", tenantId);
        payload.put("planId", planId);
        payload.put("sources", kitTables.size());
        auditService.auditAction(EXPORT_ACTION, AuditStage.SUCCESS, planId.toString(), payload);
        return new Kit("dts-offline-kit-" + planId + ".zip", content, kitTables.size());
    }

    /**
     * S106: compares the sources a package took from an offline kit with the plan's current confirmed sources, so an
     * operator learns before building that a kit went stale. Column names only (order and comments do not matter);
     * only advisory, the import itself still matches sources explicitly.
     */
    @Transactional(readOnly = true)
    public Freshness freshness(UUID planId, List<KitSourceRef> sources) {
        requireMaintainer(planId);
        List<KitSourceRef> refs = sources == null ? List.of() : sources;
        if (refs.size() > MAX_FRESHNESS_SOURCES || refs.stream().anyMatch(ref -> ref != null && ref.columns() != null && ref.columns().size() > MAX_FRESHNESS_COLUMNS)) {
            throw new ModelSpecException("MODEL_OFFLINE_KIT_FRESHNESS_TOO_LARGE", "Too many sources or columns to compare", ModelSpecException.Kind.BAD_REQUEST);
        }
        Map<UUID, KitTable> current = new LinkedHashMap<>();
        for (KitTable table : confirmedTables(planId)) {
            if (table.assetId() != null) current.putIfAbsent(table.assetId(), table);
        }
        List<FreshnessFinding> findings = new ArrayList<>();
        int checked = 0;
        for (KitSourceRef ref : refs) {
            UUID assetId = ref == null ? null : uuid(ref.assetKey());
            if (assetId == null) continue;
            checked++;
            String label = ref.name() == null || ref.name().isBlank() ? ref.assetKey() : ref.name();
            KitTable table = current.get(assetId);
            if (table == null) {
                findings.add(new FreshnessFinding("WARNING", "MODEL_OFFLINE_KIT_SOURCE_NOT_CONFIRMED", label, List.of(),
                    "来源 " + label + " 在当前规划中不是已确认来源（可能已撤销确认、已移除，或开发包来自其他规划）；请先确认来源，或重新导出开发包"));
                continue;
            }
            // Columns not harvested yet: nothing to compare against, and reporting them all as removed would mislead.
            if (table.columns().isEmpty() || ref.columns() == null) continue;
            // API-landed ODS tables hold only technical columns (e.g. _dts_raw_record); business columns written
            // offline cannot be checked against them (S106 F3-T03), so say so instead of reporting them as removed.
            if (table.columns().stream().allMatch(KitColumn::technical)) {
                findings.add(new FreshnessFinding("INFO", "MODEL_OFFLINE_KIT_COLUMNS_UNVERIFIABLE", label, List.of(),
                    "来源 " + label + " 在平台上只有技术字段（接口接入落地），包中声明的字段无法核对，以构建结果为准"));
                continue;
            }
            Set<String> platform = new TreeSet<>();
            Set<String> platformBusiness = new TreeSet<>();
            for (KitColumn column : table.columns()) {
                platform.add(column.name().toLowerCase(Locale.ROOT));
                if (!column.technical()) platformBusiness.add(column.name().toLowerCase(Locale.ROOT));
            }
            Set<String> declared = new TreeSet<>();
            ref.columns().stream().filter(name -> name != null && !name.isBlank()).forEach(name -> declared.add(name.trim().toLowerCase(Locale.ROOT)));
            List<String> removed = declared.stream().filter(name -> !platform.contains(name)).toList();
            List<String> added = platformBusiness.stream().filter(name -> !declared.contains(name)).toList();
            if (!removed.isEmpty()) {
                findings.add(new FreshnessFinding("WARNING", "MODEL_OFFLINE_KIT_COLUMNS_REMOVED", label, removed,
                    "来源 " + label + " 的字段 " + String.join("、", removed) + " 在平台上已不存在（可能已删除或改名），引用它们的模型构建会失败；请重新导出开发包并调整模型"));
            }
            if (!added.isEmpty()) {
                findings.add(new FreshnessFinding("INFO", "MODEL_OFFLINE_KIT_COLUMNS_ADDED", label, added,
                    "来源 " + label + " 在平台上有包中未声明的字段 " + String.join("、", added) + "；如需使用请重新导出开发包"));
            }
        }
        return new Freshness(checked, List.copyOf(findings));
    }

    private String requireMaintainer(UUID planId) {
        var actor = actorProvider.currentActor();
        String actorId = actor == null ? null : actor.ownerId();
        if (planId == null || actorId == null || actorId.isBlank() || !planAccess.canMaintain(tenantId, planId, actorId)) {
            // Same answer as a missing plan, so the endpoint does not reveal other departments' plans.
            throw new ModelSpecException("MODEL_OFFLINE_KIT_PLAN_NOT_FOUND", "Warehouse plan not found", ModelSpecException.Kind.NOT_FOUND);
        }
        return actorId;
    }

    /** Confirmed TABLE sources of the plan with the columns the catalog harvested from the landed table. */
    List<KitTable> confirmedTables(UUID planId) {
        Map<String, KitTable> result = new TreeMap<>();
        for (SourceBindingSnapshot binding : previewRepository.findSourceBindings(tenantId, planId)) {
            boolean catalogTable = "CATALOG_TABLE".equals(binding.sourceType());
            if (!(catalogTable || "CONNECTION_TABLE".equals(binding.sourceType())) || !"CONFIRMED".equals(binding.confirmationStatus())) {
                continue;
            }
            JsonNode locator = locator(binding.locatorJson());
            // A CATALOG_TABLE locator names the catalog table (catalog_table_schema.id), as the source resolver reads it.
            UUID assetId = catalogTable ? uuid(firstText(locator.path("assetId").asText(null), binding.sourceId(), null)) : null;
            Optional<CatalogTableSchema> catalogEntry = assetId == null ? Optional.empty() : tables.findById(assetId);
            Optional<CatalogDataset> dataset = catalogEntry.map(CatalogTableSchema::getDataset);
            if (catalogEntry.isEmpty() && assetId != null) {
                // Older locators carried the dataset id; keep reading them.
                dataset = datasets.findById(assetId);
            }
            String namespace = firstText(locator.path("namespace").asText(null), dataset.map(CatalogDataset::getHiveDatabase).orElse(null), "ods");
            String name = firstText(
                locator.path("objectName").asText(null),
                firstText(catalogEntry.map(CatalogTableSchema::getName).orElse(null), dataset.map(CatalogDataset::getHiveTable).orElse(null), null),
                null
            );
            if (name == null) {
                continue;
            }
            Optional<CatalogTableSchema> columnTable = catalogEntry.isPresent() ? catalogEntry : dataset.flatMap(value -> table(value, name));
            List<KitColumn> kitColumns = columnTable.map(this::kitColumns).orElse(List.of());
            String classification = firstText(
                catalogEntry.map(CatalogTableSchema::getClassification).orElse(null),
                dataset.map(CatalogDataset::getClassification).orElse(null),
                null
            );
            result.putIfAbsent(
                namespace.toLowerCase(Locale.ROOT) + "." + name.toLowerCase(Locale.ROOT),
                new KitTable(namespace, name, dataset.map(CatalogDataset::getDescription).orElse(null), assetId, classification, kitColumns)
            );
        }
        return List.copyOf(result.values());
    }

    private Optional<CatalogTableSchema> table(CatalogDataset dataset, String name) {
        Optional<CatalogTableSchema> byName = tables.findFirstByDatasetAndNameIgnoreCase(dataset, name);
        if (byName != null && byName.isPresent()) return byName;
        List<CatalogTableSchema> all = tables.findByDataset(dataset);
        return all == null || all.size() != 1 ? Optional.empty() : Optional.of(all.getFirst());
    }

    private List<KitColumn> kitColumns(CatalogTableSchema table) {
        List<KitColumn> result = new ArrayList<>();
        for (CatalogColumnSchema column : columns.findByTable(table)) {
            if (column == null || column.getName() == null || column.getName().isBlank()) continue;
            result.add(new KitColumn(column.getName(), column.getDataType(), column.getComment(), column.getName().startsWith("_dts_")));
        }
        return result;
    }

    private byte[] zip(UUID planId, List<KitTable> kitTables) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            String sources = sourcesYaml(kitTables);
            String ddl = ddl(kitTables);
            write(zip, "dbt_project.yml", DBT_PROJECT_TEMPLATE);
            write(zip, "dts_project.yml", DTS_PROJECT_TEMPLATE);
            write(zip, "models/sources/dts_sources.yml", sources);
            write(zip, "ods_ddl/create_ods_tables.sql", ddl);
            write(zip, "README_DTS.md", README);
            write(zip, ".vscode/settings.json", objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(
                Map.of("yaml.schemas", Map.of(
                    "./schemas/dts-dbt-schema-v1.schema.json", List.of("models/**/*.yml", "models/**/*.yaml"),
                    "./schemas/dts-project-v1.schema.json", List.of("dts_project.yml"),
                    "./schemas/dts-retire-v1.schema.json", List.of("dts_retire.yml")
                ))
            ));
            for (String schema : SCHEMAS) {
                write(zip, "schemas/" + schema, classpath("/modeling/" + schema));
            }
            ObjectNode manifest = objectMapper.createObjectNode();
            manifest.put("kitVersion", KIT_VERSION);
            manifest.put("platformVersion", com.yuzhi.dts.platform.service.modeling.imports.contract.ModelImportToolIdentity.version());
            manifest.put("platformCommit", com.yuzhi.dts.platform.service.modeling.imports.contract.ModelImportToolIdentity.commit());
            manifest.set("sources", ModelImportKitSnapshot.sources(objectMapper, kitTables));

            manifest.put("schemaVersion", com.yuzhi.dts.platform.service.modeling.imports.contract.DtsMetaSpecification.CURRENT_VERSION);
            manifest.put("planId", planId.toString());
            manifest.put("exportedAt", clock.instant().toString());
            manifest.put("sourceCount", kitTables.size());
            manifest.put("sourcesChecksum", ModelPackageChecksum.sha256Text(sources));
            ArrayNode schemaVersions = manifest.putArray("schemas");
            SCHEMAS.forEach(schemaVersions::add);
            write(zip, "kit-manifest.json", objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(manifest));
            zip.finish();
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Offline kit could not be assembled", exception);
        }
    }

    String sourcesYaml(List<KitTable> kitTables) {
        Map<String, List<Map<String, Object>>> byNamespace = new TreeMap<>();
        for (KitTable table : kitTables) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", table.name());
            if (table.description() != null && !table.description().isBlank()) entry.put("description", table.description());
            Map<String, Object> dts = new LinkedHashMap<>();
            if (table.assetId() != null) dts.put("asset_key", table.assetId().toString());
            if (table.classification() != null) dts.put("classification", table.classification());
            if (!dts.isEmpty()) entry.put("meta", Map.of("dts", dts));
            List<Map<String, Object>> cols = new ArrayList<>();
            for (KitColumn column : table.columns()) {
                Map<String, Object> col = new LinkedHashMap<>();
                col.put("name", column.name());
                if (column.dataType() != null) col.put("data_type", column.dataType());
                if (column.description() != null && !column.description().isBlank()) col.put("description", column.description());
                if (column.technical()) col.put("meta", Map.of("dts_technical", true));
                cols.add(col);
            }
            if (!cols.isEmpty()) entry.put("columns", cols);
            byNamespace.computeIfAbsent(table.namespace(), ignored -> new ArrayList<>()).add(entry);
        }
        List<Map<String, Object>> sources = new ArrayList<>();
        byNamespace.forEach((namespace, entries) -> {
            Map<String, Object> source = new LinkedHashMap<>();
            source.put("name", namespace);
            source.put("schema", namespace);
            source.put("tables", entries);
            sources.add(source);
        });
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", 2);
        root.put("sources", sources);
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setAllowUnicode(true);
        return "# 由平台导出：规划内已确认的 ODS 来源，字段为平台落地后的实际结构。请勿手工修改，重新导出即可更新。\n" +
            new Yaml(options).dump(root);
    }

    /** Empty-table DDL in landed types, for building and generating docs against an isolated database. */
    String ddl(List<KitTable> kitTables) {
        StringBuilder sql = new StringBuilder(
            "-- 由平台导出：仅结构、不含数据。在隔离库中执行后即可 dbt build / dbt docs generate。\n" +
            "-- 字段类型为平台落地后的实际类型（接入层业务字段多为字符串），STG 中请显式转换类型。\n" +
            "-- 目标环境前提：平台运行时提供 public.dts_try_to_date(text)。\n\n"
        );
        for (KitTable table : kitTables) {
            sql.append("CREATE SCHEMA IF NOT EXISTS ").append(identifier(table.namespace())).append(";\n");
            sql.append("CREATE TABLE IF NOT EXISTS ").append(identifier(table.namespace())).append('.').append(identifier(table.name())).append(" (\n");
            List<String> definitions = new ArrayList<>();
            for (KitColumn column : table.columns()) {
                definitions.add("    " + identifier(column.name()) + " " + dataType(column.dataType()));
            }
            if (definitions.isEmpty()) definitions.add("    -- 平台资产目录未采集到字段结构");
            sql.append(String.join(",\n", definitions)).append("\n);\n\n");
        }
        return sql.toString();
    }

    private static String identifier(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    /** Catalog types are harvested from the warehouse; anything unexpected degrades to text instead of injecting SQL. */
    private static String dataType(String value) {
        if (value == null || value.isBlank()) return "text";
        String normalized = value.trim();
        return normalized.matches("[A-Za-z][A-Za-z0-9_ ]{0,40}(\\(\\s*\\d{1,4}\\s*(,\\s*\\d{1,4}\\s*)?\\))?(\\[\\])?") ? normalized : "text";
    }

    private JsonNode locator(String json) {
        try {
            return json == null ? objectMapper.createObjectNode() : objectMapper.readTree(json);
        } catch (IOException exception) {
            return objectMapper.createObjectNode();
        }
    }

    private static UUID uuid(String value) {
        try {
            return value == null || value.isBlank() ? null : UUID.fromString(value.trim());
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static String firstText(String first, String second, String fallback) {
        if (first != null && !first.isBlank()) return first.trim();
        if (second != null && !second.isBlank()) return second.trim();
        return fallback;
    }

    private static String classpath(String path) throws IOException {
        try (InputStream input = ModelImportOfflineKitService.class.getResourceAsStream(path)) {
            if (input == null) throw new IOException("Missing kit resource " + path);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void write(ZipOutputStream zip, String path, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static final String DBT_PROJECT_TEMPLATE = """
        # 将 my_project 改为实际项目名（导入后作为 dbt 项目标识，重导时保持不变）。
        name: my_project
        version: "1.0.0"
        config-version: 2
        profile: dts
        model-paths: ["models"]
        macro-paths: ["macros"]
        test-paths: ["tests"]
        target-path: target
        clean-targets: ["target"]
        """;

    private static final String DTS_PROJECT_TEMPLATE = """
        # yaml-language-server: $schema=schemas/dts-project-v1.schema.json
        # 目录与命名约定：只填写模型 meta.dts 未声明的字段；包内键在导入时逐键确认目标对象。
        version: 1
        schemaVersion: 1
        rules:
          - match: { namePrefix: "stg_" }
            set: { layer: STG }
          - match: { namePrefix: "dim_" }
            set: { modelType: DIMENSION, layer: DWD }
          - match: { namePrefix: "dwd_" }
            set: { modelType: FACT, layer: DWD }
          - match: { namePrefix: "dws_" }
            set: { modelType: SUMMARY, layer: DWS }
          - match: { namePrefix: "ads_" }
            set: { modelType: APPLICATION, layer: ADS }
        """;

    private static final String README = """
        # DTS 离线开发包

        - `models/sources/dts_sources.yml`：规划内已确认的 ODS 来源，字段为平台落地后的实际结构；`meta.dts.asset_key` 用于导入时自动匹配来源。
        - `ods_ddl/create_ods_tables.sql`：同结构的空表 DDL，在隔离库中执行后可 `dbt build`、`dbt docs generate`（生成导入所需的 manifest 与 catalog）。
        - `dts_project.yml`：目录与命名约定示例；`dts_retire.yml`（如需下线）放在项目根目录。
        - `schemas/`：meta.dts、dts_project.yml、dts_retire.yml 与平台模型包的 JSON Schema；.vscode/settings.json 已配置本地补全，不需要访问外网。
        - 完整规范见平台文档《离线 dbt 工程导入规范》。打包时排除 profiles.yml、logs/、run_results.json 等文件。
        """;
}
