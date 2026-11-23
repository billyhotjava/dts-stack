package com.yuzhi.dts.platform.service.modeling.imports;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class PjmBudgetArchiveFixture {

    public static final String BUDGET_ID = "model.pm_analytics_v3.biz_dwd_budget_v2";
    private static final String DBT_MANIFEST = "target/manifest.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PjmBudgetArchiveFixture() {}

    public static Path currentArchive() throws IOException {
        Path assets = Path.of("worklog/v2.2.4/s10/datagovernance");
        if (!Files.isDirectory(assets)) {
            assets = Path.of("../..").resolve(assets);
        }
        String archive = MAPPER.readTree(assets.resolve("06-delivery/delivery-manifest.json").toFile())
            .requiredAt("/modelPackages/pjm/package")
            .textValue();
        return assets.resolve(archive);
    }

    public static Path withoutLatestSnapshotRole(Path directory) throws IOException {
        Path fixture = directory.resolve("pjm-budget-without-latest-snapshot-role.zip");
        try (var source = new ZipFile(currentArchive().toFile());
            var output = new ZipOutputStream(Files.newOutputStream(fixture))) {
            var entries = source.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                output.putNextEntry(new ZipEntry(entry.getName()));
                try (var input = source.getInputStream(entry)) {
                    if (DBT_MANIFEST.equals(entry.getName())) {
                        var manifest = MAPPER.readTree(input);
                        var budget = manifest.required("nodes").required(BUDGET_ID);
                        // dbt repeats model metadata in the rendered and unrendered config.
                        for (String path : List.of("/meta", "/config/meta", "/unrendered_config/meta")) {
                            var roles = (ObjectNode) budget.requiredAt(path + "/dts/fieldRoles");
                            if (roles.remove("is_latest_snapshot") == null) {
                                throw new IllegalStateException("The current PJM budget archive must declare the snapshot field role");
                            }
                        }
                        output.write(MAPPER.writeValueAsBytes(manifest));
                    } else {
                        input.transferTo(output);
                    }
                }
                output.closeEntry();
            }
        }
        return fixture;
    }
}
