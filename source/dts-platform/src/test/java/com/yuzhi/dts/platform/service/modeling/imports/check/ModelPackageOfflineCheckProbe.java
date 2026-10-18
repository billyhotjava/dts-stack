package com.yuzhi.dts.platform.service.modeling.imports.check;

import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * Runs the offline check on real packages and prints the reports (not part of the default suite):
 * mvn -pl dts-platform -Dtest=ModelPackageOfflineCheckProbe -Dsurefire.failIfNoSpecifiedTests=false -Dcheck.archives=a.zip,b.zip test
 */
class ModelPackageOfflineCheckProbe {

    @Test
    void printsReports() throws Exception {
        for (String archive : Arrays.stream(System.getProperty("check.archives", "").split(",")).map(String::trim).filter(value -> !value.isEmpty()).toList()) {
            var report = ModelPackageOfflineCheck.check(Path.of(archive));
            System.out.printf("CHECK| %s | models %d | technical %d | errors %d | warnings %d%n", Path.of(archive).getFileName(), report.models(), report.technicalNodes(), report.errors(), report.warnings());
            report.findings().stream().filter(finding -> !"INFO".equals(finding.severity())).limit(15).forEach(finding ->
                System.out.printf("CHECK|   %s %s %s %s%n", finding.severity(), finding.code(), finding.model(), finding.message())
            );
        }
    }
}
