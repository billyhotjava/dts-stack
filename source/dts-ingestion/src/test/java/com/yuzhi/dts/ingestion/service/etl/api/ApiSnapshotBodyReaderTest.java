package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ApiSnapshotBodyReaderTest {
    private final ApiSnapshotBodyReader reader = ApiSnapshotBodyReader.forSnapshot(new ApiSnapshotConfig("budget", false, Map.of(
        "recordPath", "$.data.rows",
        "responsePolicy", Map.of("successPath", "$.ok", "successValue", true, "codePath", "code", "successCode", "100", "totalPath", "data.total")
    )));

    @Test void consumesRowsInOrderAcrossBatchesAndValidatesTheTrailingEnvelope() throws Exception {
        String json = """
            {"data":{"rows":[{"amount":1234567890.123456789},{"amount":1234567890.123456789}],"other":{"rows":[0]},"total":2},
             "ok":true,"unrelated":[{"ok":false}],"code":100}
            """;
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        List<String> amounts = new ArrayList<>();
        var counts = reader.read(new ByteArrayInputStream(bytes), bytes.length, bytes.length, 1, (row, n) -> {
            assertThat(n).isEqualTo(amounts.size() + 1);
            amounts.add(row.get("amount").decimalValue().toPlainString());
        });
        assertThat(counts.rows()).isEqualTo(2);
        assertThat(counts.bytes()).isEqualTo(bytes.length);
        assertThat(amounts).containsExactly("1234567890.123456789", "1234567890.123456789");
    }

    @Test void partialRowsDoNotMakeBusinessFailureTruncationOrMismatchedTotalSuccessful() {
        String prefix = "{\"data\":{\"rows\":[{\"id\":1}],\"total\":";
        checkError(prefix + "1},\"ok\":false,\"code\":100}", "API_RUNTIME_BUSINESS_ERROR");
        checkError(prefix + "2},\"ok\":true,\"code\":100}", "API_SNAPSHOT_INCOMPLETE");
        checkError(prefix + "1},\"ok\":true,\"code\":100", "API_RUNTIME_RESPONSE_PARSE");
        checkError(prefix + "1},\"ok\":true,\"code\":100} {}", "API_RUNTIME_RESPONSE_PARSE");
        checkError("{\"ok\":true,\"code\":100,\"data\":{\"rows\":[{}],\"rows\":[],\"total\":0}}", "API_RUNTIME_RESPONSE_PARSE");
        checkError("{\"ok\":false,\"code\":1,\"data\":null}", "API_RUNTIME_BUSINESS_ERROR");
    }

    private void checkError(String json, String code) {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> reader.read(new ByteArrayInputStream(bytes), bytes.length, bytes.length, 1, (row, n) -> {}))
            .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo(code);
    }

    @Test void businessFailureReportsOnlyConfiguredStandardEnvelopeFields() {
        var opm = ApiSnapshotBodyReader.forSnapshot(new ApiSnapshotConfig("budget", false, Map.of(
            "recordPath", "data.rows", "responsePolicy", Map.of(
                "successPath", "success", "successValue", true, "codePath", "code", "successCode", "100", "totalPath", "data.total"
            )
        )));
        byte[] body = "{\"success\":false,\"ok\":false,\"message\":\"private-reply\",\"code\":\"0001\",\"data\":null}"
            .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> opm.read(new ByteArrayInputStream(body), body.length, body.length, 1, (row, n) -> {}))
            .isInstanceOf(ApiHttpException.class)
            .hasMessage("API 返回业务失败，成功标识与配置不符，success 为布尔值 false，code=0001")
            .extracting("code").isEqualTo("API_RUNTIME_BUSINESS_ERROR");
        assertThatThrownBy(() -> reader.read(new ByteArrayInputStream(body), body.length, body.length, 1, (row, n) -> {}))
            .isInstanceOf(ApiHttpException.class).hasMessage("API 返回业务失败，成功标识与配置不符");
    }

    @Test void tokenExpiredEnvelopeRaisesRetryableAuthFailureWithoutLeakingRawMessage() {
        var opm = ApiSnapshotBodyReader.forSnapshot(new ApiSnapshotConfig("budget", false, Map.of(
            "recordPath", "data.datas", "responsePolicy", Map.of(
                "successPath", "success", "successValue", true, "codePath", "code", "successCode", "1000000000", "totalPath", "data.total"
            )
        )));
        byte[] body = "{\"success\":false,\"code\":\"\",\"message\":\"token失效，请重新获取token\",\"data\":null}"
            .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> opm.read(new ByteArrayInputStream(body), body.length, body.length, 1, (row, n) -> {}))
            .isInstanceOf(ApiHttpException.class)
            .hasMessage("API 访问令牌已失效，请重新获取令牌")
            .satisfies(ex -> {
                ApiHttpException apiEx = (ApiHttpException) ex;
                assertThat(apiEx.getCode()).isEqualTo("API_RUNTIME_AUTH");
                assertThat(apiEx.isRetryableTokenFailure()).isTrue();
            });
    }

    @Test void enforcesResponseAndStageByteLimitsOnTheWireIncludingWhitespace() {
        byte[] bytes = ("{\"ok\":true,\"code\":100,\"data\":{\"rows\":[],\"total\":0}}" + " ".repeat(16000)).getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> reader.read(new ByteArrayInputStream(bytes), bytes.length - 1, bytes.length, 1, (row, n) -> {}))
            .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_RESPONSE_TOO_LARGE");
        assertThatThrownBy(() -> reader.read(new ByteArrayInputStream(bytes), bytes.length, bytes.length - 1, 1, (row, n) -> {}))
            .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_STAGE_LIMIT");
    }

    @Test void indexedRecordPathsRetainTheExistingReader() {
        var snapshot = new ApiSnapshotConfig("budget", false, Map.of("recordPath", "data[0].rows",
            "responsePolicy", Map.of("successPath","ok", "codePath","code", "totalPath","total")));
        assertThat(ApiSnapshotBodyReader.forSnapshot(snapshot)).isNull();
    }
}
