package com.yuzhi.dts.platform.service.etl;

import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.ScopedProjectException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Platform dbt macros live in one directory, {@code macros/dts_platform/}, delivered and replaced as a whole by the
 * upgrade package. dts-platform never carries its own copy; it only checks that the directory it is about to run with
 * matches the interface version this build was written against.
 */
public final class PlatformDbtMacros {

    public static final String DIRECTORY = "macros/dts_platform";
    /** Raise together with dts_platform_contract.sql when platform code and the macros change their interface. */
    public static final int CONTRACT = 1;

    static final String CONTRACT_FILE = "dts_platform_contract.sql";
    public static final Set<String> FILES = Set.of(
        CONTRACT_FILE,
        "dts_data_run.sql",
        "dts_empty_ref.sql",
        "dts_schema_only.sql",
        "dts_structure_create.sql",
        "dts_unique_combination.sql",
        "ensure_date_helpers.sql",
        "get_custom_schema.sql",
        "nullif_placeholder.sql",
        "parse_date_safe.sql",
        "parse_numeric_safe.sql",
        "truncate_relation.sql"
    );
    /** Where releases before the dedicated directory installed the same files, directly under macros/. */
    static final Set<String> LEGACY_FILES = FILES.stream().filter(name -> !CONTRACT_FILE.equals(name))
        .collect(java.util.stream.Collectors.toUnmodifiableSet());

    private static final Pattern CONTRACT_VALUE = Pattern.compile(
        "\\{%-?\\s*macro\\s+dts_platform_contract\\s*\\(\\s*\\)\\s*-?%}\\s*\\{\\{\\s*return\\s*\\(\\s*(\\d+)\\s*\\)\\s*}}"
    );

    private PlatformDbtMacros() {}

    /** Project-relative, '/'-separated path. */
    public static boolean isPlatformPath(String relative) {
        return relative != null && relative.startsWith(DIRECTORY + "/");
    }

    /** Where older releases and packages put the public platform macros; regenerating a deployed bundle clears them. */
    public static boolean isLegacyPlatformPath(String relative) {
        return relative != null && relative.startsWith("macros/")
            && LEGACY_FILES.contains(relative.substring("macros/".length()));
    }

    /**
     * Problems that stop dbt from running this project with the platform macros this build expects; empty when ready.
     */
    public static List<String> problems(Path project) {
        List<String> problems = new ArrayList<>();
        Path macros = project.resolve("macros");
        Path directory = project.resolve(DIRECTORY);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            problems.add("缺少平台宏目录 " + DIRECTORY);
        } else {
            Set<String> present = listFiles(directory);
            for (String name : new TreeSet<>(FILES)) {
                if (!present.contains(name)) problems.add("缺少平台宏 " + DIRECTORY + "/" + name);
            }
            for (String name : present) {
                if (!FILES.contains(name)) problems.add("平台宏目录中有不属于本版本的文件 " + DIRECTORY + "/" + name);
            }
            if (present.contains(CONTRACT_FILE)) {
                Integer contract = readContract(directory.resolve(CONTRACT_FILE));
                if (contract == null || contract != CONTRACT) {
                    problems.add("平台宏版本为 " + (contract == null ? "无法识别" : contract) + "，本平台需要 " + CONTRACT);
                }
            }
        }
        if (Files.isDirectory(macros, LinkOption.NOFOLLOW_LINKS)) {
            for (String name : listFiles(macros)) {
                if (LEGACY_FILES.contains(name)) problems.add("旧位置的平台宏仍存在 macros/" + name);
            }
        }
        return List.copyOf(problems);
    }

    public static final String STALE_WORKSPACE_CODE = "MATERIALIZATION_PLATFORM_MACROS_STALE";

    public static String staleWorkspaceMessage(List<String> problems) {
        return "dbt 运行目录的平台宏与平台版本不一致（" + String.join("；", problems)
            + "），请用升级包同步 services/dts-dbt/macros/dts_platform 后重试";
    }

    /** The live dbt workspace must hold exactly this build's platform macros before anything is prepared from it. */
    public static void requireWorkspace(Path workspace) {
        List<String> problems = problems(workspace);
        if (!problems.isEmpty()) {
            throw new ScopedProjectException(STALE_WORKSPACE_CODE, staleWorkspaceMessage(problems));
        }
    }

    /** A deployed task's frozen bundle keeps the macros it was deployed with until the upgrade regenerates it. */
    public static void requireDeploymentBundle(Path bundle) {
        List<String> problems = problems(bundle);
        if (!problems.isEmpty()) {
            throw new ScopedProjectException("MATERIALIZATION_DEPLOYMENT_PLATFORM_MACROS_STALE",
                "调度任务的部署包仍使用旧版平台宏（" + String.join("；", problems)
                    + "），请重启平台以重新生成部署包，或重新部署该任务");
        }
    }

    /** Replaces the platform macros of a copied bundle with the workspace's, leaving every other file untouched. */
    static void replaceInBundle(Path bundleCopy, Path workspace) throws IOException {
        Path macros = bundleCopy.resolve("macros");
        for (String name : LEGACY_FILES) {
            Files.deleteIfExists(macros.resolve(name));
        }
        Path target = bundleCopy.resolve(DIRECTORY);
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            for (String name : listFiles(target)) Files.delete(target.resolve(name));
        }
        Files.createDirectories(target);
        Path source = workspace.resolve(DIRECTORY);
        for (String name : FILES) {
            Files.copy(source.resolve(name), target.resolve(name), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Integer readContract(Path file) {
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new ScopedProjectException("MATERIALIZATION_WORKSPACE_READ_FAILED",
                "Unable to read the platform macro contract: " + file, failure);
        }
        Matcher matcher = CONTRACT_VALUE.matcher(content);
        return matcher.find() && matcher.group(1).length() < 9 ? Integer.valueOf(matcher.group(1)) : null;
    }

    private static Set<String> listFiles(Path directory) {
        try (var entries = Files.list(directory)) {
            Set<String> names = new TreeSet<>();
            entries.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                .forEach(path -> names.add(path.getFileName().toString()));
            return names;
        } catch (IOException failure) {
            throw new ScopedProjectException("MATERIALIZATION_WORKSPACE_READ_FAILED",
                "Unable to list dbt macros: " + directory, failure);
        }
    }
}
