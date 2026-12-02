package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AddaxJdbcConfigNormalizerTest {

    private AddaxJdbcConfigNormalizer normalizer;

    @BeforeEach
    void setup() {
        normalizer = new AddaxJdbcConfigNormalizer(new ObjectMapper());
    }

    @Test
    void shouldNormalizeWriterDriverAndConnection() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("connection", Map.of("jdbcUrl", "[\"jdbc:postgresql://10.0.0.2:5432/biadmin\"]"));
        config.put("table", List.of("ods_demo"));

        Map<String, Object> result = normalizer.ensureDriver("rdbmswriter", config);
        normalizer.ensureWriterConnection("rdbmswriter", result);

        assertThat(result.get("driver")).isEqualTo("org.postgresql.Driver");
        assertThat(result.get("jdbcUrl")).isNull();
        assertThat(result.get("connection")).isInstanceOf(List.class);
        Map<?, ?> connection = (Map<?, ?>) ((List<?>) result.get("connection")).get(0);
        assertThat(connection.get("jdbcUrl")).isEqualTo("jdbc:postgresql://10.0.0.2:5432/biadmin?sslmode=disable");
        assertThat(connection.get("table")).isEqualTo(List.of("ods_demo"));
    }

    @Test
    void shouldFillReaderJdbcUrlFromHostParts() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("host", "10.0.0.1");
        config.put("port", "5236");
        config.put("database", "DMHR");

        Map<String, Object> result = normalizer.ensureDriver("dmreader", config);

        assertThat(result.get("driver")).isEqualTo("dm.jdbc.driver.DmDriver");
        assertThat(result.get("jdbcUrl")).isEqualTo(List.of("jdbc:dm://10.0.0.1:5236/DMHR"));
    }

    @Test
    void shouldInferKingbaseAndOpenGaussDriversAndBuildUrlsFromParts() {
        Map<String, Object> kbConfig = new LinkedHashMap<>();
        kbConfig.put("host", "10.0.0.20");
        kbConfig.put("port", "54321");
        kbConfig.put("database", "erp");
        Map<String, Object> kbResult = normalizer.ensureDriver("kingbase", kbConfig);
        assertThat(kbResult.get("driver")).isEqualTo("com.kingbase8.Driver");
        assertThat(kbResult.get("jdbcUrl")).isEqualTo(List.of("jdbc:kingbase8://10.0.0.20:54321/erp"));

        Map<String, Object> ogConfig = new LinkedHashMap<>();
        ogConfig.put("host", "10.0.0.21");
        ogConfig.put("port", "5432");
        ogConfig.put("database", "dw");
        Map<String, Object> ogResult = normalizer.ensureDriver("opengauss", ogConfig);
        assertThat(ogResult.get("driver")).isEqualTo("org.opengauss.Driver");
        assertThat(ogResult.get("jdbcUrl")).isEqualTo(List.of("jdbc:opengauss://10.0.0.21:5432/dw"));

        Map<String, Object> kbByUrl = new LinkedHashMap<>();
        kbByUrl.put("connection", List.of(Map.of("jdbcUrl", List.of("jdbc:kingbase8://10.0.0.20:54321/erp"))));
        assertThat(normalizer.ensureDriver("rdbmsreader", kbByUrl).get("driver")).isEqualTo("com.kingbase8.Driver");

        Map<String, Object> ogByUrl = new LinkedHashMap<>();
        ogByUrl.put("connection", List.of(Map.of("jdbcUrl", List.of("jdbc:opengauss://10.0.0.21:5432/dw"))));
        assertThat(normalizer.ensureDriver("rdbmsreader", ogByUrl).get("driver")).isEqualTo("org.opengauss.Driver");
    }
}
