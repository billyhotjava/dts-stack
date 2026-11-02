package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@ExtendWith(OutputCaptureExtension.class)
class ModelingRejectionLogAdviceTest {

    private final ModelingRejectionLogAdvice advice = new ModelingRejectionLogAdvice();

    @Test
    void logsRejectedModelingRequestsWithCodeReasonAndStatus(CapturedOutput output) {
        var body = new ApiResponse<>(ResultStatus.ERROR.getCode(), "查询来源无法完整核验：函数 extract 不在建模 SQL 允许的函数清单内", "MODELING_SOURCE_READ_SET_UNVERIFIABLE", null);
        assertThat(write(body, "/api/modeling/plans/p1/materialization-plans/preview", 422)).isSameAs(body);
        assertThat(output.getOut() + output.getErr())
            .contains("event=modeling_request_rejected")
            .contains("status=422")
            .contains("code=MODELING_SOURCE_READ_SET_UNVERIFIABLE")
            .contains("函数 extract");
    }

    @Test
    void ignoresSuccessfulBodiesAndOtherModules(CapturedOutput output) {
        write(ApiResponses.ok("done"), "/api/modeling/model-specs", 200);
        write(new ApiResponse<>(ResultStatus.ERROR.getCode(), "denied", "OTHER", null), "/api/catalog/assets", 403);
        assertThat(output.getOut() + output.getErr()).doesNotContain("event=modeling_request_rejected");
    }

    private Object write(Object body, String path, int status) {
        var servletResponse = new MockHttpServletResponse();
        servletResponse.setStatus(status);
        return advice.beforeBodyWrite(body, null, null, null,
            new ServletServerHttpRequest(new MockHttpServletRequest("POST", path)), new ServletServerHttpResponse(servletResponse));
    }
}
