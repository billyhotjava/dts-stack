package com.yuzhi.dts.platform.service.modeling.imports.converter;

import com.yuzhi.dts.platform.service.modeling.PlatformDbtPackages;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ImportIssue;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService.ArchiveInspectionException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * A model package may declare only the dbt packages the platform runtime ships ({@link PlatformDbtPackages}). Sites are
 * offline and never run {@code dbt deps}, so any other declaration is reported at import, where it blocks the package,
 * instead of failing its first build. Declarations are read statically and never resolved.
 */
final class DbtPackageDependencyCheck {

    static final String CODE = "MODEL_IMPORT_DBT_PACKAGE_UNSUPPORTED";
    private static final List<String> DECLARATION_FILES = List.of("packages.yml", "dependencies.yml");
    /** Installed packages and build output carry their own project files; only the authored project declares. */
    private static final Set<String> NON_PROJECT_DIRS = Set.of("dbt_packages", "dbt_modules", "target");
    private static final long MAX_FILE_BYTES = 64L * 1024;
    private static final int MAX_SEARCH_DEPTH = 4;
    private static final Pattern CONSTRAINT = Pattern.compile("^(>=|<=|>|<|=)?\\s*(\\d{1,6})\\.(\\d{1,6})\\.(\\d{1,6})$");

    private DbtPackageDependencyCheck() {}

    static List<ImportIssue> inspect(Path archiveRoot) {
        List<ImportIssue> issues = new ArrayList<>();
        for (Path project : projectRoots(archiveRoot)) {
            for (String fileName : DECLARATION_FILES) {
                Path file = project.resolve(fileName);
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) inspect(fileName, read(file), issues);
            }
        }
        return issues;
    }

    private static void inspect(String fileName, Object document, List<ImportIssue> issues) {
        if (document == null) return;
        if (!(document instanceof Map<?, ?> root)) throw invalid(fileName + " 必须是 YAML 对象");
        if (root.get("projects") != null) {
            issues.add(issue(fileName + ".projects", fileName + " 声明了跨项目依赖（projects），平台运行时不支持",
                "删除 projects 声明，所需模型放进本包"));
        }
        Object packages = root.get("packages");
        if (packages == null) return;
        if (!(packages instanceof List<?> entries)) throw invalid(fileName + " 的 packages 必须是列表");
        for (int index = 0; index < entries.size(); index++) {
            String path = fileName + ".packages[" + index + "]";
            if (!(entries.get(index) instanceof Map<?, ?> entry)) throw invalid(path + " 必须是对象");
            String name = entry.get("package") instanceof String value ? value.trim().toLowerCase(Locale.ROOT) : null;
            if (name == null) {
                issues.add(issue(path, "通过 git、local 或 tarball 声明了 dbt 依赖包；平台运行时离线，只提供 " + PlatformDbtPackages.describe(),
                    "改为声明平台提供的依赖包，或把用到的宏复制进包内 macros/ 并加业务前缀"));
                continue;
            }
            String provided = PlatformDbtPackages.PROVIDED.get(name);
            if (provided == null) {
                issues.add(issue(path, "平台运行时不提供 dbt 依赖包 " + name + "；平台提供：" + PlatformDbtPackages.describe(),
                    "改为声明平台提供的依赖包，或把用到的宏复制进包内 macros/ 并加业务前缀"));
            } else if (!satisfies(entry.get("version"), provided)) {
                issues.add(issue(path + ".version", "dbt 依赖包 " + name + " 的版本要求 " + entry.get("version") + " 与平台提供的 " + provided + " 不兼容",
                    "把版本要求改为包含 " + provided + " 的范围，或直接写 " + provided));
            }
        }
    }

    /** dbt Hub version requirement: one X.Y.Z constraint or a list of them, all of which must hold. */
    static boolean satisfies(Object requirement, String version) {
        List<?> constraints = requirement instanceof List<?> list ? list : requirement == null ? List.of() : List.of(requirement);
        if (constraints.isEmpty()) return false;
        int[] actual = parts(version);
        for (Object constraint : constraints) {
            Matcher matcher = constraint instanceof String value ? CONSTRAINT.matcher(value.trim()) : null;
            if (matcher == null || !matcher.matches()) return false;
            int comparison = compare(actual, new int[] {
                Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3)), Integer.parseInt(matcher.group(4)) });
            String operator = matcher.group(1) == null ? "=" : matcher.group(1);
            boolean holds = switch (operator) {
                case ">=" -> comparison >= 0;
                case "<=" -> comparison <= 0;
                case ">" -> comparison > 0;
                case "<" -> comparison < 0;
                default -> comparison == 0;
            };
            if (!holds) return false;
        }
        return true;
    }

    private static int[] parts(String version) {
        String[] values = version.split("\\.");
        return new int[] { Integer.parseInt(values[0]), Integer.parseInt(values[1]), Integer.parseInt(values[2]) };
    }

    private static int compare(int[] left, int[] right) {
        for (int i = 0; i < 3; i++) if (left[i] != right[i]) return Integer.compare(left[i], right[i]);
        return 0;
    }

    private static List<Path> projectRoots(Path archiveRoot) {
        if (archiveRoot == null || !Files.isDirectory(archiveRoot, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var paths = Files.walk(archiveRoot, MAX_SEARCH_DEPTH)) {
            return paths
                .filter(path -> path.getFileName() != null && "dbt_project.yml".equals(path.getFileName().toString()))
                .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                .filter(path -> StreamSupport.stream(archiveRoot.relativize(path).spliterator(), false)
                    .noneMatch(segment -> NON_PROJECT_DIRS.contains(segment.toString().toLowerCase(Locale.ROOT))))
                .map(Path::getParent)
                .sorted()
                .toList();
        } catch (IOException exception) {
            throw invalid("无法读取 dbt 依赖包声明");
        }
    }

    private static Object read(Path file) {
        try {
            if (Files.size(file) > MAX_FILE_BYTES) throw invalid(file.getFileName() + " 超过 64 KiB");
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(10);
            return new Yaml(new SafeConstructor(options)).load(Files.readString(file, StandardCharsets.UTF_8));
        } catch (ArchiveInspectionException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw invalid(file.getFileName() + " 无法解析，请检查 YAML 格式");
        }
    }

    private static ImportIssue issue(String fieldPath, String message, String recoveryAction) {
        return new ImportIssue(CODE, "ERROR", fieldPath, null, message, recoveryAction);
    }

    private static ArchiveInspectionException invalid(String message) {
        return new ArchiveInspectionException("MODEL_IMPORT_DBT_PACKAGES_INVALID", message);
    }
}
