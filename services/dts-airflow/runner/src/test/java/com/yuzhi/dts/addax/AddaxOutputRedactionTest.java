package com.yuzhi.dts.addax;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public final class AddaxOutputRedactionTest {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("addax-log-test-");
        Path job = dir.resolve("job.json");
        Files.writeString(job, "{}");
        Path engine = dir.resolve("engine.sh");
        Files.writeString(engine, """
            #!/bin/sh
            echo '{"password":"json-private","token":"token-private"}'
            printf '%s\n' '{"password":"escaped\\\"json-private"}'
            echo 'postgresql://user:uri-private@db/test'
            echo 'Authorization: Bearer bearer-private' >&2
            echo 'runtime value env-private'
            echo 'read=100 write=100 errors=0'
            exit 13
            """);
        if (!engine.toFile().setExecutable(true)) throw new AssertionError("executable fixture");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int exit = AddaxEnvRunner.run(new String[]{job.toString()}, Map.of(
            "ADDAX_BIN", engine.toString(), "TMPDIR", dir.toString(), "DTS_TARGET_DB_PASSWORD", "env-private"
        ), new PrintStream(bytes, true, StandardCharsets.UTF_8));
        String logs = bytes.toString(StandardCharsets.UTF_8);
        if (exit != 13) throw new AssertionError("engine exit code was lost");
        for (String secret : new String[]{"json-private", "token-private", "uri-private", "bearer-private", "env-private"}) {
            if (logs.contains(secret)) throw new AssertionError("credential leaked: " + secret.split("-")[0]);
        }
        if (!logs.contains("read=100 write=100 errors=0") || !logs.contains("event=addax_process_finished exit_code=13")) {
            throw new AssertionError("missing execution diagnostics");
        }
        try (var paths = Files.list(dir)) {
            if (paths.anyMatch(path -> path.getFileName().toString().startsWith("addax-job-"))) {
                throw new AssertionError("plaintext job was retained");
            }
        }
        System.out.println("AddaxOutputRedactionTest: passed");
    }
}
