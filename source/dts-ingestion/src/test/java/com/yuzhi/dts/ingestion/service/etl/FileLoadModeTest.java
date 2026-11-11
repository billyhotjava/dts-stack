package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FileLoadModeTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void missingModeKeepsTheLatestBatchOnly() {
        assertThat(FileLoadMode.from(null)).isEqualTo(FileLoadMode.REPLACE);
        assertThat(FileLoadMode.from(" ")).isEqualTo(FileLoadMode.REPLACE);
        assertThat(FileLoadMode.of(null)).isEqualTo(FileLoadMode.REPLACE);
        assertThat(FileLoadMode.of(json.valueToTree(Map.of("_fileLanding", Map.of("landingMode", "create_new")))))
            .isEqualTo(FileLoadMode.REPLACE);
    }

    @Test
    void readsTheSavedMode() {
        assertThat(FileLoadMode.from("Append")).isEqualTo(FileLoadMode.APPEND);
        assertThat(FileLoadMode.of(json.valueToTree(Map.of("_fileLanding", Map.of("loadMode", "append")))))
            .isEqualTo(FileLoadMode.APPEND);
        assertThat(FileLoadMode.of(json.valueToTree(Map.of("_fileLanding", Map.of("loadMode", "replace")))))
            .isEqualTo(FileLoadMode.REPLACE);
    }

    @Test
    void rejectsUnknownModes() {
        assertThatThrownBy(() -> FileLoadMode.from("upsert")).hasMessage("文件写入方式无效");
    }
}
