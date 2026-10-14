package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.analytics.service.AnalyticsClassificationClient.ClassificationContractException;
import com.yuzhi.dts.analytics.service.AnalyticsConsumerClassificationService.ScreenSourcesUnresolvedException;
import com.yuzhi.dts.analytics.service.AnalyticsConsumerClassificationService.ScreenSqlSourceException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;

class ScreenClassificationFailureTest {

    @Test
    void invalidSqlSourceNamesTheComponentAndReason() {
        ResponseStatusException failure = ScreenResource.screenClassificationFailure(
            new ScreenSqlSourceException("components[1]「事业部/科室」", "SQL 数据来源 biz_x 在多个库中同名（public, staging）", null)
        );

        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(failure.getReason()).startsWith("大屏数据来源无法识别：").contains("事业部/科室").contains("public, staging");
    }

    @Test
    void unresolvedSourcesAreListed() {
        ResponseStatusException failure = ScreenResource.screenClassificationFailure(
            new ScreenSourcesUnresolvedException(List.of("components[0]「项目编号」:sql:未绑定有效数据库"))
        );

        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(failure.getReason()).contains("项目编号").contains("未绑定有效数据库");
    }

    @Test
    void pendingUpstreamKeepsThePropagationHint() {
        String body = "{\"detail\":\"Consumer source classification is missing or pending: ASSET/x\"}";
        ResponseStatusException failure = ScreenResource.screenClassificationFailure(
            new ClassificationContractException("call failed", serverError(HttpStatus.INTERNAL_SERVER_ERROR, body))
        );

        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(failure.getReason()).contains("等待上游密级传播");
    }

    @Test
    void unreachablePlatformIsServiceUnavailable() {
        ResponseStatusException failure = ScreenResource.screenClassificationFailure(
            new ClassificationContractException("call failed", new ResourceAccessException("Connection refused"))
        );

        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void otherPlatformErrorsSurfaceTheirDetail() {
        String body = "{\"title\":\"Internal Server Error\",\"detail\":\"Analytics database is not linked\",\"message\":\"error.http.500\"}";
        ResponseStatusException failure = ScreenResource.screenClassificationFailure(
            new ClassificationContractException("call failed", serverError(HttpStatus.INTERNAL_SERVER_ERROR, body))
        );

        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(failure.getReason()).isEqualTo("大屏密级无法确定：Analytics database is not linked");
    }

    private static HttpServerErrorException serverError(HttpStatus status, String body) {
        return HttpServerErrorException.create(
            status,
            status.getReasonPhrase(),
            HttpHeaders.EMPTY,
            body.getBytes(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8
        );
    }
}
