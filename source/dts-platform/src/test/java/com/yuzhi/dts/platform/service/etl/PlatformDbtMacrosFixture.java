package com.yuzhi.dts.platform.service.etl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Installs the repository's macros/dts_platform into a test workspace, as an upgrade would on a site. */
public final class PlatformDbtMacrosFixture {

    private static final String SOURCE = "services/dts-dbt/" + PlatformDbtMacros.DIRECTORY;

    private PlatformDbtMacrosFixture() {}

    public static Path repositoryDirectory() {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isDirectory(root.resolve(SOURCE))) root = root.getParent();
        if (root == null) throw new IllegalStateException("Repository platform macros not found: " + SOURCE);
        return root.resolve(SOURCE);
    }

    public static void install(Path workspace) throws IOException {
        Path target = Files.createDirectories(workspace.resolve(PlatformDbtMacros.DIRECTORY));
        for (String name : PlatformDbtMacros.FILES) {
            Files.copy(repositoryDirectory().resolve(name), target.resolve(name), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static String content(String name) throws IOException {
        return Files.readString(repositoryDirectory().resolve(name));
    }
}
