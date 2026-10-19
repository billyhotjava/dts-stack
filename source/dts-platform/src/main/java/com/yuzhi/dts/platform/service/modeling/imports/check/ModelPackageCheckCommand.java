package com.yuzhi.dts.platform.service.modeling.imports.check;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Small CLI adapter; it does not start Spring or use database/network services. */
final class ModelPackageCheckCommand {
    private ModelPackageCheckCommand() {}
    private record Arguments(String format, String input, String output, String kit) {}

    static int run(String[] args, Map<String, String> environment, InputStream in, PrintStream out, PrintStream err) {
        Path piped = null;
        try {
            Arguments arguments = parse(args);
            ModelImportLimits limits = ModelPackageOfflineCheck.limitsFrom(environment);
            Path input;
            if ("-".equals(arguments.input())) {
                if (arguments.output() != null) throw new IllegalArgumentException("--pack 需要工程目录");
                piped = ModelPackageOfflineCheck.stdinArchive(in, limits);
                input = piped;
            } else input = Path.of(arguments.input());
            if (!Files.exists(input)) throw new IOException("输入路径不存在");
            var kit = arguments.kit() == null ? null : ModelPackageKitComparison.read(Path.of(arguments.kit()));
            Object result;
            ModelPackageOfflineCheck.Report report;
            if (arguments.output() == null) {
                report = ModelPackageOfflineCheck.check(input, limits, kit);
                result = report;
            } else {
                var packed = ModelPackageOfflineCheck.pack(input, Path.of(arguments.output()), limits, kit);
                report = packed.report();
                result = packed;
            }
            if ("json".equals(arguments.format())) {
                out.println(new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValueAsString(result));
            } else if ("xlsx".equals(arguments.format())) {
                ModelPackageCheckWorkbook.write(report, result instanceof ModelPackageOfflineCheck.PackResult packed ? packed : null, out);
            } else {
                ModelPackageCheckPresentation.print(report, out);
                if (result instanceof ModelPackageOfflineCheck.PackResult packed && packed.archiveSha256() != null) {
                    out.printf("ZIP %s｜%d bytes｜SHA256 %s%n", packed.outputPath(), packed.archiveBytes(), packed.archiveSha256());
                }
            }
            return report.errors() > 0 ? 1 : 0;
        } catch (IllegalArgumentException | IOException failure) {
            err.println(failure.getMessage());
            err.println("用法：dts-model-check [--format text|json|xlsx] [--kit kit-manifest.json] [--pack 输出.zip] <工程目录、ZIP 或 -（标准输入 ZIP）>");
            return 2;
        } finally {
            if (piped != null) {
                try {
                    Files.deleteIfExists(piped);
                    Files.deleteIfExists(piped.getParent());
                } catch (IOException cleanupFailure) {
                    err.println("临时输入清理失败：" + cleanupFailure.getMessage());
                }
            }
        }
    }

    private static Arguments parse(String[] args) {
        String format = "text", input = null, output = null, kit = null;
        for (int i = 0; i < args.length; i++) {
            String value = args[i];
            if ("--format".equals(value)) {
                if (++i >= args.length) throw new IllegalArgumentException("--format 缺少值");
                format = args[i];
            } else if ("--kit".equals(value)) {
                if (kit != null || ++i >= args.length) throw new IllegalArgumentException("--kit 需要唯一清单路径");
                kit = args[i];
            } else if ("--pack".equals(value)) {
                if (output != null || ++i >= args.length) throw new IllegalArgumentException("--pack 需要唯一输出路径");
                output = args[i];
            } else if (value.startsWith("-") && !"-".equals(value)) {
                throw new IllegalArgumentException("未知参数：" + value);
            } else {
                if (input != null) throw new IllegalArgumentException("只能指定一个输入工程或 ZIP");
                input = value;
            }
        }
        if (input == null || !("text".equals(format) || "json".equals(format) || "xlsx".equals(format))) {
            throw new IllegalArgumentException("需要输入路径，format 只支持 text、json 或 xlsx");
        }
        return new Arguments(format, input, output, kit);
    }
}
