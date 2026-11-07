package com.yuzhi.dts.addax;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

public final class AddaxShortSecretRedactionTest {
    public static void main(String[] args) throws Exception {
        var dir = Files.createTempDirectory("addax-short-secret-");
        var job = dir.resolve("job.json"); Files.writeString(job, "{}");
        var engine = dir.resolve("engine.sh");
        Files.writeString(engine, """
            #!/bin/sh
            echo 'Number of rec : 100'
            echo 'Failed record : 1'
            echo '{"password":"100","token":"dts"}'
            echo 'postgresql://user:1@db/test'
            echo '100'
            echo 'dts'
            exit 0
            """);
        if (!engine.toFile().setExecutable(true)) throw new AssertionError("executable fixture");
        var bytes = new ByteArrayOutputStream();
        int exit = AddaxEnvRunner.run(new String[]{job.toString()}, Map.of(
            "ADDAX_BIN", engine.toString(), "TMPDIR", dir.toString(),
            "SOURCE_PASSWORD", "1", "TARGET_PASSWORD", "100", "SERVICE_TOKEN", "dts"),
            new PrintStream(bytes, true, StandardCharsets.UTF_8));
        String logs = bytes.toString(StandardCharsets.UTF_8);
        if (exit != 0 || !logs.contains("Number of rec : 100") || !logs.contains("Failed record : 1")) {
            throw new AssertionError("short secrets damaged record counts");
        }
        for (String secret : new String[]{"\"100\"", "\"dts\"", "user:1@", "addax | 100\n", "addax | dts\n"}) {
            if (logs.contains(secret)) throw new AssertionError("short credential context leaked");
        }
        System.out.println("AddaxShortSecretRedactionTest: passed");
    }
}
