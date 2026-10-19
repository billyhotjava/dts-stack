package com.yuzhi.dts.platform.service.modeling.imports.check;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelPackageCheckCommandTest {
    @Test void keepsDifferentCausesSeparateAndListsAllAffectedModelsAndFiles() throws Exception {
        var report = new ModelPackageOfflineCheck.Report("v1", "probe", null, 3, 0, 3, 0, List.of(
            new ModelPackageOfflineCheck.Finding("ERROR", "SAME", "model.a", "same cause", "models/a.sql", null, "fix it"),
            new ModelPackageOfflineCheck.Finding("ERROR", "SAME", "model.b", "same cause", "models/b.sql", null, "fix it"),
            new ModelPackageOfflineCheck.Finding("ERROR", "SAME", "model.c", "different cause")
        ));
        assertThat(report.rootCauses()).hasSize(2);
        assertThat(report.rootCauses().getFirst().models()).containsExactly("model.a", "model.b");
        assertThat(report.rootCauses().getFirst().files()).containsExactly("models/a.sql", "models/b.sql");
        assertThat(report.rootCauses().getFirst().occurrences()).isEqualTo(2);
        var output = new ByteArrayOutputStream();
        ModelPackageCheckPresentation.print(report, new PrintStream(output, true, StandardCharsets.UTF_8));
        assertThat(output.toString(StandardCharsets.UTF_8)).containsOnlyOnce("same cause").contains("fix it", "models/a.sql");
        var json = new ObjectMapper().valueToTree(report);
        assertThat(json.path("findings").size()).isEqualTo(3);
        assertThat(json.path("rootCauses").size()).isEqualTo(2);
        assertThat(json.path("findings").get(0).has("line")).isFalse();
    }

    @Test void rejectsUnknownOptionsAndAmbiguousInputsWithoutWritingJsonToStdout() {
        for (String[] args : List.of(
            new String[] {"--unknown", "input"},
            new String[] {"first", "second"},
            new String[] {"--format"},
            new String[] {"--format", "xlsx", "input"},
            new String[] {"--pack", "output.zip", "-"}
        )) {
            var out = new ByteArrayOutputStream();
            var err = new ByteArrayOutputStream();
            assertThat(ModelPackageOfflineCheck.run(args, Map.of(), new ByteArrayInputStream(new byte[0]),
                new PrintStream(out), new PrintStream(err))).isEqualTo(2);
            assertThat(out.size()).isZero();
            assertThat(err.size()).isPositive();
        }
    }

    @Test void pipedInputIsBoundedWithoutTerminatingTheCallingProcess() {
        var limits = ModelImportLimits.fromConfigured(Map.of("archive-bytes", 1L));
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            ModelPackageOfflineCheck.stdinArchive(new ByteArrayInputStream(new byte[] {1, 2}), limits)
        ).isInstanceOf(IOException.class);
    }
}
