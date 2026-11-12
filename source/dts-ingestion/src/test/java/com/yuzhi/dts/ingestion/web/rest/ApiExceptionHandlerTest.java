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
    void shouldNotExposeResponseStatusReasonOrUnreadableBodyDetail() {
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
    void shouldExplainExistingFileTargetWithoutSuggestingDataReplacement() {
        var response = handler.handleStatus(new ResponseStatusException(HttpStatus.CONFLICT,
            "目标表 public.ods_patent_register 已存在，且不是本任务建的；“新建目标表”不会覆盖已有表。"
                + "请换一个表名，或改用“全量重建原表”并确认"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("INGESTION_FILE_TARGET_EXISTS");
        assertThat(response.getBody().getMessage())
            .isEqualTo("目标表已存在，新建模式不会覆盖已有表。请选择已有模型表或更换新表名。");
        assertThat(response.getBody().getMessage()).doesNotContain("ods_patent_register", "全量重建");
    }

    @Test
    void shouldExplainFileTargetWrittenByAnotherTaskWithoutNamingIt() {
        var response = handler.handleStatus(new ResponseStatusException(HttpStatus.CONFLICT,
            "目标表 public.ods_budget_v2 已被入湖任务“项目预算1”（ID 33）使用；"
                + "一张落地表只能由一个任务写入，请换一个表名，或先删除原任务"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("INGESTION_FILE_TARGET_IN_USE");
        assertThat(response.getBody().getMessage()).isEqualTo(
            "目标表已被其他接入任务使用，一张落地表只能由一个任务写入。请更换新表名；如果这张表是模型贴源表，可把写入目标改为“追加写入已有模型表”。");
        assertThat(response.getBody().getMessage()).doesNotContain("ods_budget_v2", "项目预算1", "33");
    }

    @Test
    void shouldKeepTamperedTargetInUseReasonsGeneric() {
        String knownReason = "目标表 public.ods_budget_v2 已被入湖任务“项目预算1”（ID 33）使用；"
            + "一张落地表只能由一个任务写入，请换一个表名，或先删除原任务";
        for (String reason : java.util.List.of(
            knownReason + "; password=opaque-password",
            knownReason.replace("public.ods_budget_v2", "public.ods_budget_v2;token=opaque-token"),
            knownReason.replace("ID 33", "ID 33 token=opaque-token")
        )) {
            var response = handler.handleStatus(new ResponseStatusException(HttpStatus.CONFLICT, reason));
            assertThat(response.getBody()).isNotNull();
            assertThat(response.getBody().getCode()).isEqualTo("HTTP_409");
            assertThat(response.getBody().getMessage()).isEqualTo("请求状态冲突");
        }
    }

    @Test
    void shouldKeepUnknownAndTamperedConflictReasonsGeneric() {
        String knownReason = "目标表 public.ods_patent_register 已存在，且不是本任务建的；“新建目标表”不会覆盖已有表。"
            + "请换一个表名，或改用“全量重建原表”并确认";
        for (String reason : java.util.List.of(
            "unknown-conflict-detail",
            knownReason + "; password=opaque-password",
            knownReason.replace("public.ods_patent_register", "public.ods_patent_register;token=opaque-token")
        )) {
            var response = handler.handleStatus(new ResponseStatusException(HttpStatus.CONFLICT, reason));
            assertThat(response.getBody()).isNotNull();
            assertThat(response.getBody().getCode()).isEqualTo("HTTP_409");
            assertThat(response.getBody().getMessage()).isEqualTo("请求状态冲突");
            assertThat(response.getBody().getMessage()).doesNotContain("opaque-", "unknown-", "ods_patent_register");
        }
    }
}
