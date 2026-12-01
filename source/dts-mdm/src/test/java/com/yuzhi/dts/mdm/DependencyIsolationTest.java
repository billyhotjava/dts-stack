package com.yuzhi.dts.mdm;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** M-1 / ADR-9: dts-mdm must depend only on dts-common and never reference dts-admin or dts-platform. */
class DependencyIsolationTest {

    @Test
    void adminAndPlatformClassesAreNotOnTheClasspath() {
        for (String probe : List.of(
            "com.yuzhi.dts.admin.DtsAdminApp",
            "com.yuzhi.dts.platform.DtsPlatformApp",
            "com.yuzhi.dts.admin.domain.OrganizationNode",
            "com.yuzhi.dts.admin.domain.AdminKeycloakUser"
        )) {
            assertThat(isLoadable(probe)).as(probe).isFalse();
        }
    }

    @Test
    void sourcesDoNotImportAdminOrPlatformPackages() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            List<Path> offenders = files
                .filter(p -> p.toString().endsWith(".java"))
                .filter(p -> {
                    try {
                        String text = Files.readString(p);
                        return text.contains("com.yuzhi.dts.admin") || text.contains("com.yuzhi.dts.platform");
                    } catch (IOException ex) {
                        throw new IllegalStateException(ex);
                    }
                })
                .toList();
            assertThat(offenders).isEmpty();
        }
    }

    private static boolean isLoadable(String className) {
        try {
            Class.forName(className, false, DependencyIsolationTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException ex) {
            return false;
        }
    }
}
