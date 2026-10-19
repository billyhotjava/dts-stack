package com.yuzhi.dts.platform.service.modeling.imports.converter;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageGroupKeys;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SemanticMetadata;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService.ArchiveInspectionException;
import java.io.IOException;
import com.yuzhi.dts.platform.service.modeling.imports.contract.DtsMetaSpecification;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ImportIssue;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Declarative directory and naming conventions of a dbt package, {@code dts_project.yml} (S106 F2-T02).
 *
 * <pre>
 * version: 1
 * rules:
 *   - match: { path: "models/dwd/finance/**", namePrefix: "biz_dwd_", tag: "finance" }
 *     set: { layer: DWD, modelType: FACT, domainCode: FINANCE, businessProcessKey: BUDGET }
 * </pre>
 *
 * Match conditions combine with AND and are path globs, name prefixes and dbt tags only (no expressions or
 * regular expressions). For each field the first matching rule that sets it wins, and rules only fill
 * fields {@code meta.dts} leaves empty. Assigned values are package-local; target objects are still
 * confirmed key by key at import time (sprint-106 Q2).
 */
final class PackageConventionRules {

    static final String FILE_NAME = "dts_project.yml";
    static final PackageConventionRules NONE = new PackageConventionRules(List.of());
    private static final long MAX_FILE_BYTES = 128L * 1024;
    private static final int MAX_RULES = 200;
    private static final int MAX_PATTERN_LENGTH = 256;
    private static final int MAX_SEARCH_DEPTH = 4;
    private static final Set<String> MATCH_KEYS = Set.of("path", "namePrefix", "tag");
    static final List<String> SET_KEYS = List.of(
        "layer",
        "modelType",
        "domainCode",
        "businessProcessKey",
        "dataMartKey",
        "subjectDomainKey",
        "classificationFloor"
    );

    record Rule(int index, PathMatcher path, String namePrefix, String tag, Map<String, String> values) {
        boolean matches(String resourcePath, String name, List<String> tags) {
            if (path != null && (resourcePath == null || !path.matches(Path.of(resourcePath)))) return false;
            if (namePrefix != null && (name == null || !name.startsWith(namePrefix))) return false;
            return tag == null || (tags != null && tags.contains(tag));
        }
    }

    private final List<Rule> rules;
    private final int schemaVersion;

    private PackageConventionRules(List<Rule> rules) {
        this(rules, DtsMetaSpecification.CURRENT_VERSION);
    }

    private PackageConventionRules(List<Rule> rules, int schemaVersion) {
        this.rules = List.copyOf(rules);
        this.schemaVersion = schemaVersion;
    }

    List<ImportIssue> warnings() {
        if (schemaVersion <= DtsMetaSpecification.CURRENT_VERSION) return List.of();
        return List.of(new ImportIssue(
            "MODEL_IMPORT_META_SCHEMA_VERSION_NEWER", "WARNING", "dts_project.yml.schemaVersion", null,
            "包声明的 DTS 规范版本 " + schemaVersion + " 高于当前支持版本 " + DtsMetaSpecification.CURRENT_VERSION + "，仅按已知规则检查。",
            "核对较新版本规范；未知规则字段仍会被拒绝，必要时升级平台后重新检查。"
        ));
    }

    boolean isEmpty() {
        return rules.isEmpty();
    }

    static PackageConventionRules read(Path archiveRoot) {
        Path file = locate(archiveRoot);
        if (file == null) {
            return NONE;
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw invalid(FILE_NAME + " 超过 128 KiB");
            }
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(10);
            return parse(new Yaml(new SafeConstructor(options)).load(Files.readString(file, StandardCharsets.UTF_8)));
        } catch (ArchiveInspectionException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw invalid(FILE_NAME + " 无法解析，请检查 YAML 格式");
        }
    }

    static PackageConventionRules parse(Object document) {
        if (document == null) {
            return NONE;
        }
        if (!(document instanceof Map<?, ?> root) || !(root.get("rules") instanceof List<?> entries)) {
            throw invalid(FILE_NAME + " 必须包含 rules 列表");
        }
        if (entries.size() > MAX_RULES) {
            throw invalid(FILE_NAME + " 的规则超过 " + MAX_RULES + " 条");
        }
        int schemaVersion = DtsMetaSpecification.CURRENT_VERSION;
        Object declaredVersion = root.get("schemaVersion");
        if (declaredVersion != null) {
            if (!(declaredVersion instanceof Number number) || number.intValue() < 1 || number.doubleValue() != number.intValue()) {
                throw invalid(FILE_NAME + " 的 schemaVersion 必须为正整数");
            }
            schemaVersion = ((Number) declaredVersion).intValue();
        }
        List<Rule> parsed = new ArrayList<>();
        for (int index = 0; index < entries.size(); index++) {
            String at = FILE_NAME + " 第 " + (index + 1) + " 条规则";
            if (!(entries.get(index) instanceof Map<?, ?> entry) || !(entry.get("match") instanceof Map<?, ?> match) || !(entry.get("set") instanceof Map<?, ?> set)) {
                throw invalid(at + "必须包含 match 和 set 对象");
            }
            for (Object key : match.keySet()) {
                if (!MATCH_KEYS.contains(String.valueOf(key))) {
                    throw invalid(at + "不支持匹配条件 " + key + "（只支持 path、namePrefix、tag）");
                }
            }
            String pathGlob = text(match.get("path"), at + " 的 path");
            String namePrefix = text(match.get("namePrefix"), at + " 的 namePrefix");
            String tag = text(match.get("tag"), at + " 的 tag");
            if (pathGlob == null && namePrefix == null && tag == null) {
                throw invalid(at + "至少需要一个匹配条件");
            }
            Map<String, String> values = new LinkedHashMap<>();
            for (Map.Entry<?, ?> value : set.entrySet()) {
                String key = String.valueOf(value.getKey());
                if (!SET_KEYS.contains(key)) {
                    throw invalid(at + "不支持设置字段 " + key + "（只支持 " + String.join("、", SET_KEYS) + "）");
                }
                String text = text(value.getValue(), at + " 的 " + key);
                if ("classificationFloor".equals(key) && (text == null || !(value.getValue() instanceof String)
                    || com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel.parse(text) == null)) {
                    throw invalid(at + " 的 classificationFloor 不是有效的数据密级");
                }
                if ("classificationFloor".equals(key)) text = com.yuzhi.dts.common.security.SecurityLevelCatalog.requireDataLevel(text).code();
                if (text != null) {
                    values.put(key, key.equals("layer") || key.equals("modelType") ? text.toUpperCase(Locale.ROOT) : text);
                }
            }
            if (values.isEmpty()) {
                throw invalid(at + "的 set 不能为空");
            }
            PathMatcher matcher;
            try {
                matcher = pathGlob == null ? null : FileSystems.getDefault().getPathMatcher("glob:" + pathGlob);
            } catch (RuntimeException exception) {
                throw invalid(at + "的 path 不是有效的 glob");
            }
            parsed.add(new Rule(index + 1, matcher, namePrefix, tag, Map.copyOf(values)));
        }
        return new PackageConventionRules(parsed, schemaVersion);
    }

    /** Fills only fields the package's own meta.dts leaves empty; returns {@code current} when nothing applies. */
    SemanticMetadata apply(SemanticMetadata current, String resourcePath, String name, List<String> tags) {
        if (rules.isEmpty()) {
            return current;
        }
        Map<String, String> filled = new LinkedHashMap<>();
        List<Integer> applied = new ArrayList<>();
        for (String key : SET_KEYS) {
            if (present(current, key)) continue;
            for (Rule rule : rules) {
                if (rule.values().containsKey(key) && rule.matches(resourcePath, name, tags)) {
                    filled.put(key, rule.values().get(key));
                    if (!applied.contains(rule.index())) applied.add(rule.index());
                    break;
                }
            }
        }
        if (filled.isEmpty()) {
            return current;
        }
        PackageGroupKeys keys = current == null ? null : current.groupKeys();
        String evidence = FILE_NAME + "#rules" + applied;
        Map<String, String> sources = new LinkedHashMap<>(current == null ? Map.of() : current.valueSource());
        for (String key : SET_KEYS) {
            if (present(current, key)) sources.putIfAbsent(key, "PACKAGE_META");
        }
        filled.keySet().forEach(key -> sources.put(key, "DIRECTORY_RULE"));
        return new SemanticMetadata(
            filled.getOrDefault("modelType", current == null ? null : current.modelType()),
            filled.getOrDefault("layer", current == null ? null : current.layer()),
            current == null ? null : current.grain(),
            current == null ? null : current.factShape(),
            current == null ? null : current.timeSemantics(),
            filled.getOrDefault("domainCode", current == null ? null : current.domainCode()),
            current == null ? List.of() : current.sourceRefs(),
            current == null ? List.of() : current.consumptionScenarios(),
            current == null ? Map.of() : current.fieldRoles(),
            current == null ? null : current.dimensionStrategy(),
            current == null ? null : current.dimensionDefinitionCode(),
            current == null ? null : current.dimensionDefinition(),
            current == null || current.overrideSource() == null ? evidence : current.overrideSource() + ";" + evidence,
            current != null && current.technicalOnly(),
            PackageGroupKeys.of(
                filled.getOrDefault("businessProcessKey", keys == null ? null : keys.businessProcessKey()),
                filled.getOrDefault("dataMartKey", keys == null ? null : keys.dataMartKey()),
                filled.getOrDefault("subjectDomainKey", keys == null ? null : keys.subjectDomainKey())
            ),
            current == null ? List.of() : current.previousKeys(),
            sources,
            current == null ? null : current.displayName(),
            filled.getOrDefault("classificationFloor", current == null ? null : current.classificationFloor())
        );
    }

    private static boolean present(SemanticMetadata current, String key) {
        if (current == null) return false;
        String value = switch (key) {
            case "classificationFloor" -> current.classificationFloor();
            case "layer" -> current.layer();
            case "modelType" -> current.modelType();
            case "domainCode" -> current.domainCode();
            case "businessProcessKey" -> current.groupKeys() == null ? null : current.groupKeys().businessProcessKey();
            case "dataMartKey" -> current.groupKeys() == null ? null : current.groupKeys().dataMartKey();
            case "subjectDomainKey" -> current.groupKeys() == null ? null : current.groupKeys().subjectDomainKey();
            default -> null;
        };
        return value != null && !value.isBlank();
    }

    private static String text(Object value, String label) {
        if (value == null) return null;
        String text = value.toString().trim();
        if (text.isEmpty()) return null;
        if (text.length() > MAX_PATTERN_LENGTH) {
            throw invalid(label + " 超过 " + MAX_PATTERN_LENGTH + " 个字符");
        }
        return text;
    }

    private static Path locate(Path archiveRoot) {
        if (archiveRoot == null || !Files.isDirectory(archiveRoot, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        List<Path> found;
        try (var paths = Files.walk(archiveRoot, MAX_SEARCH_DEPTH)) {
            found = paths
                .filter(path -> path.getFileName() != null && FILE_NAME.equals(path.getFileName().toString()))
                .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                .toList();
        } catch (IOException exception) {
            throw invalid("无法读取 " + FILE_NAME);
        }
        if (found.size() > 1) {
            throw invalid("ZIP 中包含多个 " + FILE_NAME + "，请只在 dbt 项目根目录保留一个");
        }
        return found.isEmpty() ? null : found.getFirst();
    }

    private static ArchiveInspectionException invalid(String message) {
        return new ArchiveInspectionException("MODEL_IMPORT_ARCHIVE_CONVENTION_INVALID", message);
    }
}
