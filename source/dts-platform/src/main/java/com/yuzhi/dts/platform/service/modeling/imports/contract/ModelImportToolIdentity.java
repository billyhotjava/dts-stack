package com.yuzhi.dts.platform.service.modeling.imports.contract;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/** Identifies the exact platform distribution whose rule classes the offline checker executes. */
public final class ModelImportToolIdentity {
    private static final Properties BUILD = properties("/META-INF/build-info.properties");
    private static final Properties GIT = properties("/git.properties");
    private ModelImportToolIdentity() {}

    public static String version() {
        String declared = BUILD.getProperty("build.version");
        if (declared == null) declared = ModelImportToolIdentity.class.getPackage().getImplementationVersion();
        return declared == null || declared.isBlank() ? "development" : declared;
    }

    public static String commit() {
        String value = GIT.getProperty("git.commit.id", GIT.getProperty("git.commit.id.full", GIT.getProperty("git.commit.id.abbrev")));
        return value == null || value.isBlank() ? "unknown" : value;
    }

    public static Map<String, Object> checkedBy() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", "dts-model-check");
        result.put("rules", "dts-model-import-rules/v1");
        result.put("platformVersion", version());
        result.put("commit", commit());
        return result;
    }

    public static boolean differs(String version, String commit) {
        return version != null && !"development".equals(version()) && !version().equals(version)
            || commit != null && !"unknown".equals(commit()) && !"unknown".equals(commit) && !commit().startsWith(commit) && !commit.startsWith(commit());
    }

    private static Properties properties(String path) {
        Properties result = new Properties();
        try (InputStream input = ModelImportToolIdentity.class.getResourceAsStream(path)) {
            if (input != null) result.load(input);
        } catch (IOException unavailable) {
            // Source-tree execution has no distribution metadata; never invent a release identity.
        }
        return result;
    }
}
