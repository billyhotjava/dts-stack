package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** The import whitelist, the runtime declaration and the vendored files must describe the same packages. */
class PlatformDbtPackagesContractTest {

    private static final Path DBT = repository().resolve("services/dts-dbt");

    @Test
    void theImportWhitelistIsTheRuntimeDeclaration() throws Exception {
        Map<?, ?> declaration = new Yaml().load(Files.readString(DBT.resolve("packages.yml")));
        Map<String, String> declared = new TreeMap<>();
        for (Object entry : (List<?>) declaration.get("packages")) {
            Map<?, ?> item = (Map<?, ?>) entry;
            declared.put(item.get("package").toString().toLowerCase(Locale.ROOT), item.get("version").toString());
        }
        assertThat(declared).isEqualTo(new TreeMap<>(PlatformDbtPackages.PROVIDED));
        // dbt must read the vendored directory, which is also the one the scoped project copies.
        assertThat(Files.readString(DBT.resolve("dbt_project.yml"))).doesNotContain("packages-install-path");
    }

    @Test
    void theLockPinsExactlyTheVendoredFiles() throws Exception {
        Path installed = DBT.resolve("dbt_packages");
        Set<String> locked = new TreeSet<>();
        for (String line : Files.readAllLines(DBT.resolve("dbt_packages.sha256"))) {
            String[] entry = line.split("  ", 2);
            byte[] content = Files.readAllBytes(installed.resolve(entry[1]));
            assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content))).as(entry[1]).isEqualTo(entry[0]);
            locked.add(entry[1]);
        }
        Set<String> present = new TreeSet<>();
        try (var files = Files.walk(installed)) {
            files.filter(Files::isRegularFile).forEach(file -> present.add(installed.relativize(file).toString().replace('\\', '/')));
        }
        assertThat(present).isEqualTo(locked);
        for (String name : PlatformDbtPackages.PROVIDED.keySet()) {
            String directory = name.substring(name.indexOf('/') + 1);
            assertThat(locked).contains(directory + "/dbt_project.yml", directory + "/LICENSE");
            Map<?, ?> project = new Yaml().load(Files.readString(installed.resolve(directory + "/dbt_project.yml")));
            assertThat(project.get("name")).isEqualTo(directory);
        }
    }

    private static Path repository() {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve("services/dts-dbt/packages.yml"))) root = root.getParent();
        assertThat(root).as("repository root").isNotNull();
        return root;
    }
}
