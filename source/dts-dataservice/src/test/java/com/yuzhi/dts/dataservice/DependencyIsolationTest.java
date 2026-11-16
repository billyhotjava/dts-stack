package com.yuzhi.dts.dataservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** F2/T01 / ADR-2: dataservice must not depend on dts-admin or dts-platform code. */
class DependencyIsolationTest {

    @Test
    void adminAndPlatformClassesAreNotOnTheClasspath() {
        for (String probe : List.of(
            "com.yuzhi.dts.admin.DtsAdminApp",
            "com.yuzhi.dts.platform.DtsPlatformApp",
            "com.yuzhi.dts.admin.domain.OrganizationNode",
            "com.yuzhi.dts.platform.domain.service.SvcToken"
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
