package com.yuzhi.dts.ingestion.web.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.ingestion.service.etl.api.ApiHttpException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.server.ResponseStatusException;

class ApiExceptionHandlerTest {

    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void shouldExposeOnlyStableApiHttpCodeAndGenericMessage() {
        ApiHttpException exception = new ApiHttpException(
            "API_RUNTIME_AUTH",
            "upstream body {\"token\":\"secret-token\"}",
            401,
            1
        );

        var response = handler.handleApiHttp(exception);
        ApiResponse<Object> body = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(body).isNotNull();
        assertThat(body.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY.value());
        assertThat(body.getCode()).isEqualTo("API_RUNTIME_AUTH");
        assertThat(body.getMessage()).isEqualTo("外部 API 调用失败");
        assertThat(body.getMessage()).doesNotContain("secret-token", "upstream body");
    }

    @Test
    void shouldNotExposeUncodedResponseStatusReasonOrUnreadableBodyDetail() {
        var statusResponse = handler.handleStatus(
            new ResponseStatusException(HttpStatus.BAD_REQUEST, "client_secret=line-secret")
        );
        var readableResponse = handler.handleReadable(
            new HttpMessageNotReadableException("{\"token\":\"json-secret\"}")
        );
        ApiResponse<Object> statusBody = statusResponse.getBody();
        ApiResponse<Object> readableBody = readableResponse.getBody();

        assertThat(statusResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(readableResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusBody).isNotNull();
        assertThat(statusBody.getCode()).isEqualTo("HTTP_400");
        assertThat(statusBody.getMessage()).isEqualTo("请求参数错误");
        assertThat(readableBody).isNotNull();
        assertThat(readableBody.getCode()).isEqualTo("INVALID_REQUEST_BODY");
        assertThat(readableBody.getMessage()).isEqualTo("请求体解析失败");
        assertThat(statusBody.getMessage() + readableBody.getMessage())
            .doesNotContain("line-secret", "json-secret", "client_secret", "token");
    }

    @Test
    void shouldReturnSafeActionableBadRequestForRawTaskCredentials() {
        var response = handler.handleStatus(
            new ResponseStatusException(HttpStatus.BAD_REQUEST, "INGESTION_RAW_CREDENTIALS_FORBIDDEN")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(400);
        assertThat(response.getBody().getCode()).isEqualTo("INGESTION_RAW_CREDENTIALS_FORBIDDEN");
        assertThat(response.getBody().getMessage()).isEqualTo("接入配置不能包含明文凭据，请使用托管连接或密钥引用");
    }

    @Test
    void shouldPreserveClearTargetConflictMessageWithTableAndTaskWhileSanitizingSecrets() {
        var response = handler.handleStatus(new ResponseStatusException(
            HttpStatus.CONFLICT,
            "INGESTION_SHARED_TARGET_ACTIVE：目标表 public.ods_budget_v2 正由任务“项目预算1”（#33，执行 #108）写入，请等该执行结束后重试，或选择排队执行"
        ));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("INGESTION_SHARED_TARGET_ACTIVE");
        assertThat(response.getBody().getMessage())
            .contains("public.ods_budget_v2", "项目预算1", "#33", "#108")
            .doesNotContain("追加写入已有模型表");
    }

    @Test
    void shouldSanitizeCredentialsInsideCodedReasons() {
        var response = handler.handleStatus(new ResponseStatusException(
            HttpStatus.CONFLICT,
            "INGESTION_TARGET_FORBIDDEN_DERIVED：目标表 dwd.dwd_orders 禁止写入; password=opaque-password token=opaque-token"
        ));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("INGESTION_TARGET_FORBIDDEN_DERIVED");
        assertThat(response.getBody().getMessage())
            .contains("dwd.dwd_orders")
            .doesNotContain("opaque-password", "opaque-token");
    }

    @Test
    void shouldReturnFixedSafeConflictForStaleClassificationSealWithoutLeakingDetail() {
        var response = handler.handleStatus(new ResponseStatusException(
            HttpStatus.CONFLICT,
            "CLASSIFICATION_SEAL_STALE: draft classification evidence changed; password=opaque-secret"
        ));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(409);
        assertThat(response.getBody().getCode()).isEqualTo("CLASSIFICATION_SEAL_STALE");
        assertThat(response.getBody().getMessage())
            .isEqualTo("CLASSIFICATION_SEAL_STALE: 数据密级封存已变化，请刷新页面后重试")
            .doesNotContain("opaque-secret", "draft classification evidence");
    }

    @Test
    void shouldKeepUnknownUncodedConflictReasonsGeneric() {
        var response = handler.handleStatus(new ResponseStatusException(HttpStatus.CONFLICT, "unknown-conflict-detail"));
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("HTTP_409");
        assertThat(response.getBody().getMessage()).isEqualTo("请求状态冲突");
    }
}
