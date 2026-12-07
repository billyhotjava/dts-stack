package com.yuzhi.dts.platform.service.mdm;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class MdmGenericObjectSourceContractTest {

    private static final Pattern OBJECT_SPECIFIC_CODE = Pattern.compile(
        "\\b(?:PROJECT_ARCHIVE|MDM_SUPPLIER|MDM_CONTRACT|resp_dept_code|cycle_start_date|cycle_end_date|signing_stage_code)\\b"
            + "|ProjectArchive|project-archive|PLATFORM_MDM_PROJECT_|PLATFORM_MDM_TEMPLATES"
    );

    @Test
    void runtimeJavaDoesNotSpecialCaseDeliveryObjectsOrKeepTheirRetiredEndpoints() throws IOException {
        List<String> violations = new ArrayList<>();
        Path module = Path.of("src/main/java");
        Path sourceRoot = Files.isDirectory(module) ? module : Path.of("source/dts-platform").resolve(module);
        try (var files = Files.walk(sourceRoot)) {
            for (Path source : files.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                var match = OBJECT_SPECIFIC_CODE.matcher(Files.readString(source));
                if (match.find()) {
                    violations.add(source + ": " + match.group());
                }
            }
        }
        assertThat(violations).isEmpty();
    }
}
