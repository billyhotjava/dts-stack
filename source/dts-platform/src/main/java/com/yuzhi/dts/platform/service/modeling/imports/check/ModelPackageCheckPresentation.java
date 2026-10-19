package com.yuzhi.dts.platform.service.modeling.imports.check;

import com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck.Finding;
import com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck.Report;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** The raw JSON findings remain available; text lists each distinct cause once. */
public final class ModelPackageCheckPresentation {
    private ModelPackageCheckPresentation() {}

    public record RootCause(String severity, String code, String message, String recoveryAction,
                            int occurrences, List<String> models, List<String> files) {}
    private record Key(String severity, String code, String message, String recoveryAction) {}

    static List<RootCause> group(List<Finding> findings) {
        Map<Key, List<Finding>> groups = new LinkedHashMap<>();
        for (Finding finding : findings) {
            var key = new Key(finding.severity(), finding.code(), finding.message(), finding.recoveryAction());
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(finding);
        }
        List<RootCause> result = new ArrayList<>();
        groups.forEach((key, affected) -> {
            TreeSet<String> models = new TreeSet<>(), files = new TreeSet<>();
            affected.forEach(finding -> {
                if (finding.model() != null) models.add(finding.model());
                if (finding.file() != null) files.add(finding.file());
            });
            result.add(new RootCause(key.severity(), key.code(), key.message(), key.recoveryAction(),
                affected.size(), List.copyOf(models), List.copyOf(files)));
        });
        return List.copyOf(result);
    }

    static void print(Report report, PrintStream out) {
        out.printf("规则 %s｜业务模型 %d｜技术对象（含宏等）%d｜错误 %d｜警告 %d%n",
            report.rules(), report.models(), report.technicalNodes(), report.errors(), report.warnings());
        for (RootCause cause : report.rootCauses()) {
            out.printf("%s %s（%d 项）%s%n", cause.severity(), cause.code(), cause.occurrences(), cause.message());
            if (!cause.models().isEmpty()) out.println("  模型：" + limited(cause.models()));
            if (!cause.files().isEmpty()) out.println("  文件：" + limited(cause.files()));
            if (cause.recoveryAction() != null) out.println("  修复建议：" + cause.recoveryAction());
        }
    }

    private static String limited(List<String> values) {
        return String.join("、", values.subList(0, Math.min(20, values.size())))
            + (values.size() > 20 ? "……共 " + values.size() + " 项（完整列表见 JSON）" : "");
    }
}
