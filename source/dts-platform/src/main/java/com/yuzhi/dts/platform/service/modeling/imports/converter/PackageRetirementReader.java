package com.yuzhi.dts.platform.service.modeling.imports.converter;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageRetirement;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService.ArchiveInspectionException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Reads the explicit retirement declaration {@code dts_retire.yml} of a dbt package (S106 F5-T03, Q4 = A).
 *
 * <pre>
 * version: 1
 * retire:
 *   - unique_id: model.pjm.biz_dwd_old   # or: model: model.pjm.biz_dwd_old
 *     reason: 已合并到 biz_dwd_budget_v2
 * </pre>
 *
 * A model missing from a package is never retired implicitly; only entries declared here are offered for
 * retirement, and the operator still confirms them separately from apply.
 */
final class PackageRetirementReader {

    static final String FILE_NAME = "dts_retire.yml";
    private static final long MAX_FILE_BYTES = 256L * 1024;
    private static final int MAX_ENTRIES = 5_000;
    private static final int MAX_UNIQUE_ID_LENGTH = 512;
    private static final int MAX_REASON_LENGTH = 500;
    private static final int MAX_SEARCH_DEPTH = 4;

    private PackageRetirementReader() {}

    static List<PackageRetirement> read(Path archiveRoot) {
        Path file = locate(archiveRoot);
        if (file == null) {
            return List.of();
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw invalid(FILE_NAME + " 超过 256 KiB");
            }
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(10);
            Object document = new Yaml(new SafeConstructor(options)).load(Files.readString(file, StandardCharsets.UTF_8));
            return parse(document);
        } catch (ArchiveInspectionException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw invalid(FILE_NAME + " 无法解析，请检查 YAML 格式");
        }
    }

    static List<PackageRetirement> parse(Object document) {
        if (document == null) {
            return List.of();
        }
        if (!(document instanceof Map<?, ?> root) || !(root.get("retire") instanceof List<?> entries)) {
            throw invalid(FILE_NAME + " 必须包含 retire 列表");
        }
        if (entries.size() > MAX_ENTRIES) {
            throw invalid(FILE_NAME + " 声明的模型超过 " + MAX_ENTRIES + " 个");
        }
        Map<String, PackageRetirement> result = new LinkedHashMap<>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> item)) {
                throw invalid(FILE_NAME + " 的每一项必须是对象");
            }
            Object rawId = item.get("unique_id") != null ? item.get("unique_id") : item.get("model");
            String uniqueId = rawId == null ? "" : rawId.toString().trim();
            if (!uniqueId.startsWith("model.") || uniqueId.length() > MAX_UNIQUE_ID_LENGTH) {
                throw invalid(FILE_NAME + " 中的 unique_id 必须是 dbt 模型标识（model.项目.模型名）：" + abbreviate(uniqueId));
            }
            String reason = item.get("reason") == null ? null : item.get("reason").toString().trim();
            if (reason != null && reason.length() > MAX_REASON_LENGTH) {
                throw invalid(FILE_NAME + " 中 " + uniqueId + " 的 reason 超过 500 字");
            }
            result.putIfAbsent(uniqueId, new PackageRetirement(uniqueId, reason == null || reason.isEmpty() ? null : reason));
        }
        return new ArrayList<>(result.values());
    }

    /** The declaration sits at the dbt project root; the archive may wrap the project in a few directories. */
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

    private static String abbreviate(String value) {
        return value.length() <= 80 ? value : value.substring(0, 80) + "…";
    }

    private static ArchiveInspectionException invalid(String message) {
        return new ArchiveInspectionException("MODEL_IMPORT_ARCHIVE_RETIREMENT_INVALID", message);
    }
}
