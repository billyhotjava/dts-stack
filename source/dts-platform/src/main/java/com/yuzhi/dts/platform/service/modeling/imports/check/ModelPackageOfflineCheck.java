package com.yuzhi.dts.platform.service.modeling.imports.check;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationSourceAvailabilityGuard.PinnedSourceDefinition;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelingSqlReadSetGuard;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ImportIssue;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SourceNode;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SqlArtifact;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.TechnicalNode;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.DbtCompatibilityView;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.ImportProjectionCompatibility;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionReportProjector;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtCompatibilityEvaluator;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService.ArchiveInspectionException;
import com.yuzhi.dts.platform.service.modeling.imports.converter.SafeZipExtractor;
import java.io.ByteArrayInputStream;
import java.io.PrintStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.web.multipart.MultipartFile;

/**
 * Offline check of a dbt package before it is zipped and imported (S106 F1-T03).
 *
 * <p>Runs the platform's own rules, not copies of them, without a Spring context, database or network:
 * archive safety and limits ({@link SafeZipExtractor}), conversion and package validation
 * ({@link DbtModelArchiveInspectService}), import projection compatibility ({@link DbtCompatibilityEvaluator})
 * and the pre-build read-set check that blocked DWD/DWS/ADS builds in the PJM trial
 * ({@link ModelingSqlReadSetGuard}). Checks that need platform state (plan sources, identities, permissions)
 * are left to the platform; the read-set check derives physical sources from the package's own source
 * declarations, so its source part is an approximation of the platform's pinned sources.
 *
 * <pre>
 * java -cp &lt;dts-platform classpath&gt; com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck \
 *     [--format text|json] &lt;project.zip | project directory&gt;
 * </pre>
 *
 * Exit code 0 when no error is found, 1 when errors are found, 2 on usage errors.
 */
public final class ModelPackageOfflineCheck {

    public static final String RULES = "dts-model-import-rules/v1";

    public record Finding(
        String severity, String code, String model, String message,
        @JsonInclude(JsonInclude.Include.NON_NULL) String file,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer line,
        @JsonInclude(JsonInclude.Include.NON_NULL) String recoveryAction
    ) {
        public Finding(String severity, String code, String model, String message) {
            this(severity, code, model, message, null, null, null);
        }
    }

    public record PackResult(Report report, String outputPath, String archiveSha256, long archiveBytes) {}

    record Evaluation(ModelPackage modelPackage, Report report) {}

    public record Report(
        String rules,
        String archive,
        String packageChecksum,
        int models,
        int technicalNodes,
        int errors,
        int warnings,
        List<Finding> findings
    ) {
        @JsonProperty("toolVersion") public String toolVersion() { return com.yuzhi.dts.platform.service.modeling.imports.contract.ModelImportToolIdentity.version(); }
        @JsonProperty("toolCommit") public String toolCommit() { return com.yuzhi.dts.platform.service.modeling.imports.contract.ModelImportToolIdentity.commit(); }

        @JsonProperty("rootCauses")
        public List<ModelPackageCheckPresentation.RootCause> rootCauses() {
            return ModelPackageCheckPresentation.group(findings);
        }
    }

    private ModelPackageOfflineCheck() {}

    public static Report check(Path input) throws IOException {
        return check(input, ModelImportLimits.defaults());
    }

    public static Report check(Path input, ModelImportLimits limits) throws IOException {
        return check(input, limits, null);
    }

    public static Report check(Path input, ModelImportLimits limits, com.fasterxml.jackson.databind.JsonNode kit) throws IOException {
        try {
            byte[] zip;
            if (Files.isDirectory(input, LinkOption.NOFOLLOW_LINKS)) {
                zip = zipDirectory(input, limits);
            } else {
                try (var stream = Files.newInputStream(input)) {
                    zip = stream.readNBytes(Math.toIntExact(limits.get(ModelImportLimits.Limit.ARCHIVE_BYTES) + 1));
                }
            }
            return withKit(evaluate(zip, input, limits), input, kit).report();
        } catch (ArchiveInspectionException rejected) {
            return failure(input, rejected);
        }
    }

    public static PackResult pack(Path project, Path output, ModelImportLimits limits) throws IOException {
        return pack(project, output, limits, null);
    }

    public static PackResult pack(Path project, Path output, ModelImportLimits limits, com.fasterxml.jackson.databind.JsonNode kit) throws IOException {
        try {
            return ModelPackageOfflinePacker.pack(project, output, limits, kit);
        } catch (ArchiveInspectionException rejected) {
            return new PackResult(failure(project, rejected), output.toString(), null, 0);
        }
    }

    static Evaluation withKit(Evaluation evaluated, Path input, com.fasterxml.jackson.databind.JsonNode kit) {
        if (kit == null || evaluated.modelPackage() == null) return evaluated;
        List<Finding> findings = new ArrayList<>(evaluated.report().findings());
        findings.addAll(ModelPackageKitComparison.check(evaluated.modelPackage(), kit));
        return new Evaluation(evaluated.modelPackage(), report(input, evaluated.modelPackage(), findings));
    }

    static Evaluation evaluate(byte[] zip, Path input, ModelImportLimits limits) {
        List<Finding> findings = new ArrayList<>();
        ModelPackage modelPackage;
        try {
            modelPackage = new DbtModelArchiveInspectService(new ObjectMapper(), new SafeZipExtractor(limits), limits).inspect(
                new BytesMultipartFile(input.getFileName() + ".zip", zip)
            );
        } catch (ArchiveInspectionException rejected) {
            return new Evaluation(null, failure(input, rejected));
        }
        Map<String, String> paths = new java.util.HashMap<>();
        modelPackage.models().forEach(model -> {
            if (model.resourcePath() != null) paths.put(model.dbtUniqueId(), model.resourcePath());
        });
        modelPackage.technicalNodes().forEach(node -> {
            if (node.resourcePath() != null) paths.put(node.dbtUniqueId(), node.resourcePath());
        });
        for (ImportIssue issue : modelPackage.issues() == null ? List.<ImportIssue>of() : modelPackage.issues()) {
            findings.add(new Finding(issue.severity(), issue.code(), issue.modelUniqueId(), issue.message(),
                paths.get(issue.modelUniqueId()), null, issue.recoveryAction()));
        }
        DbtCompatibilityView compatibility = new DbtCompatibilityEvaluator().evaluate(modelPackage);
        if (compatibility.importProjection() == ImportProjectionCompatibility.BLOCKED) {
            findings.add(new Finding("ERROR", "MODEL_IMPORT_PROJECTION_BLOCKED", null, "包整体无法投影为可导入模型"));
        }
        // Compatibility notes (e.g. an uncertified materialization profile) inform; the blocked projection above decides.
        compatibility.issues().forEach(issue -> findings.add(new Finding("INFO", issue.code(), null, "[" + issue.stage() + "] " + issue.message())));
        var inspection = new DbtArchiveInspectionReportProjector().project(modelPackage, compatibility);
        for (var diagnostic : inspection.diagnostics()) {
            if ("FIELD_ROLE_MISSING".equals(diagnostic.code())) {
                findings.add(new Finding(diagnostic.severity().name(), diagnostic.code(), diagnostic.modelUniqueId(),
                    diagnostic.message(), paths.get(diagnostic.modelUniqueId()), null, diagnostic.recoveryAction()));
            }
        }
        readSetFindings(modelPackage, findings);
        return new Evaluation(modelPackage, report(input, modelPackage, findings));
    }

    static Report failure(Path input, ArchiveInspectionException rejected) {
        return report(input, null, List.of(new Finding(
            "ERROR", rejected.code(), rejected.modelUniqueId(), rejected.getMessage(), rejected.resourcePath(), null,
            "修正所列文件后重新生成 dbt 产物并校验；涉及平台状态的检查以导入预览为准"
        )));
    }

    /**
     * One guard run per model so a rejection points at the model (or STG node) that causes it. Like the
     * platform's build scope, each run sees the model's effective SQL plus only the macros in its dependency
     * closure (macro technical nodes of the package), never every macro file in the archive.
     */
    static void readSetFindings(ModelPackage modelPackage, List<Finding> findings) {
        List<PinnedSourceDefinition> sources = new ArrayList<>();
        for (SourceNode source : modelPackage.sources() == null ? List.<SourceNode>of() : modelPackage.sources()) {
            String[] parts = source.dbtUniqueId() == null ? new String[0] : source.dbtUniqueId().split("\\.");
            String schema = parts.length >= 4 ? parts[2] : "public";
            sources.add(new PinnedSourceDefinition(UUID.randomUUID(), "offline", schema, schema, source.name()));
        }
        Map<String, List<String>> dependencies = new java.util.HashMap<>();
        Map<String, TechnicalNode> macros = new java.util.HashMap<>();
        Map<String, String[]> checked = new TreeMap<>();
        modelPackage.models().forEach(model -> {
            dependencies.put(model.dbtUniqueId(), model.dependencies() == null ? List.of() : model.dependencies());
            checked.put(model.dbtUniqueId(), new String[] { model.resourcePath(), effective(model.sql()) });
        });
        for (TechnicalNode node : modelPackage.technicalNodes() == null ? List.<TechnicalNode>of() : modelPackage.technicalNodes()) {
            dependencies.put(node.dbtUniqueId(), node.dependencies() == null ? List.of() : node.dependencies());
            if ("macro".equalsIgnoreCase(node.resourceType())) {
                macros.put(node.dbtUniqueId(), node);
            } else if (node.dbtUniqueId() != null && node.dbtUniqueId().startsWith("model.")) {
                checked.put(node.dbtUniqueId(), new String[] { node.resourcePath(), effective(node.sql()) });
            }
        }
        checked.forEach((id, pathAndSql) -> {
            String sql = pathAndSql[1];
            if (sql == null || sql.isBlank()) return;
            List<CandidateArtifact> artifacts = new ArrayList<>();
            artifacts.add(new CandidateArtifact(pathAndSql[0], ModelPackageChecksum.sha256Text(sql), sql));
            for (TechnicalNode macro : macroClosure(id, dependencies, macros)) {
                String content = effective(macro.sql());
                if (content != null) {
                    artifacts.add(new CandidateArtifact(macro.resourcePath(), ModelPackageChecksum.sha256Text(content), content));
                }
            }
            try {
                ModelingSqlReadSetGuard.requireArtifacts(
                    List.of(new CandidateArtifactEntry(UUID.randomUUID(), 1, "offline", 1, "offline", id, artifacts)),
                    sources
                );
            } catch (ModelSpecException rejected) {
                findings.add(
                    new Finding(
                        "ERROR",
                        rejected.code(),
                        id,
                        rejected.getMessage() + "（构建前读表核验：只允许 ref/source/config、平台安全宏与建模函数白名单；来源以平台为准）",
                        pathAndSql[0], null, "检查该模型及其调用的宏，使用平台允许的模板和函数后重新生成 dbt 产物"
                    )
                );
            }
        });
    }

    /** Macros the model reaches through its own SQL and the macros those call; upstream models are checked on their own. */
    private static List<TechnicalNode> macroClosure(String id, Map<String, List<String>> dependencies, Map<String, TechnicalNode> macros) {
        List<TechnicalNode> result = new ArrayList<>();
        java.util.Set<String> visited = new java.util.HashSet<>();
        java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>(dependencies.getOrDefault(id, List.of()));
        while (!pending.isEmpty()) {
            String next = pending.pop();
            if (!macros.containsKey(next) || !visited.add(next)) continue;
            result.add(macros.get(next));
            pending.addAll(dependencies.getOrDefault(next, List.of()));
        }
        return result;
    }

    private static String effective(SqlArtifact sql) {
        // The platform imports and builds the effective SQL (raw or compiled per effectiveSource), so check that.
        return sql == null ? null : sql.effectiveSql();
    }

    static Report report(Path input, ModelPackage modelPackage, List<Finding> findings) {
        int errors = (int) findings.stream().filter(finding -> "ERROR".equalsIgnoreCase(finding.severity())).count();
        int warnings = (int) findings.stream().filter(finding -> "WARNING".equalsIgnoreCase(finding.severity())).count();
        return new Report(
            RULES,
            input.toString(),
            modelPackage == null ? null : modelPackage.packageChecksum(),
            modelPackage == null ? 0 : modelPackage.models().size(),
            modelPackage == null || modelPackage.technicalNodes() == null ? 0 : modelPackage.technicalNodes().size(),
            errors,
            warnings,
            List.copyOf(findings)
        );
    }

    private static byte[] zipDirectory(Path directory, ModelImportLimits limits) throws IOException {
        return ModelPackageDirectorySnapshot.capture(directory, limits).zip();
    }

    public static int run(String[] args, Map<String, String> environment, InputStream in, PrintStream out, PrintStream err) {
        return ModelPackageCheckCommand.run(args, environment, in, out, err);
    }

    public static void main(String[] args) {
        if (System.getProperty("logback.configurationFile") == null) {
            System.setProperty("logback.configurationFile", "modeling/offline-check-logback.xml");
        }
        System.exit(run(args, System.getenv(), System.in, System.out, System.err));
    }

    /**
     * The deployed platform's limits, so a check inside its container agrees with its import: the same
     * {@code DTS_MODEL_IMPORT_*} variables that configure {@code dts.modeling.import.limits.*}.
     */
    static ModelImportLimits limitsFrom(Map<String, String> environment) {
        Map<String, Long> configured = new TreeMap<>();
        for (ModelImportLimits.Limit limit : ModelImportLimits.Limit.values()) {
            String value = environment.get("DTS_MODEL_IMPORT_" + limit.key().toUpperCase(Locale.ROOT).replace('-', '_'));
            if (value == null || value.isBlank()) continue;
            try {
                configured.put(limit.key(), Long.parseLong(value.trim()));
            } catch (NumberFormatException ignored) {
                // the platform ignores it the same way and keeps the default
            }
        }
        return ModelImportLimits.fromConfigured(configured);
    }

    /** {@code -}: the ZIP arrives on standard input, e.g. piped into the platform container; capped like an upload. */
    static Path stdinArchive(InputStream in, ModelImportLimits limits) throws IOException {
        long max = limits.get(ModelImportLimits.Limit.ARCHIVE_BYTES);
        Path directory = Files.createTempDirectory("dts-model-check");
        Path archive = directory.resolve("stdin.zip");
        directory.toFile().deleteOnExit();
        archive.toFile().deleteOnExit();
        try (var out = Files.newOutputStream(archive)) {
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            for (int read; (read = in.read(buffer)) > 0; ) {
                total += read;
                if (total > max) {
                    throw new IOException("标准输入的 ZIP " + ModelImportLimits.Limit.ARCHIVE_BYTES.key() + " 超过 " + max + " 字节");
                }
                out.write(buffer, 0, read);
            }
        } catch (IOException failure) {
            Files.deleteIfExists(archive);
            Files.deleteIfExists(directory);
            throw failure;
        }
        return archive;
    }

    /** Minimal in-memory upload so the platform's archive path runs unchanged. */
    record BytesMultipartFile(String name, byte[] bytes) implements MultipartFile {
        @Override public String getName() { return "archive"; }
        @Override public String getOriginalFilename() { return name.toLowerCase(Locale.ROOT).endsWith(".zip") ? name : name + ".zip"; }
        @Override public String getContentType() { return "application/zip"; }
        @Override public boolean isEmpty() { return bytes.length == 0; }
        @Override public long getSize() { return bytes.length; }
        @Override public byte[] getBytes() { return bytes.clone(); }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
        @Override public void transferTo(java.io.File destination) throws IOException { Files.write(destination.toPath(), bytes); }
    }
}
