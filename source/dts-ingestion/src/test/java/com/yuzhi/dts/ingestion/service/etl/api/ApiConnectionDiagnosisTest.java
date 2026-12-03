package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ApiConnectionDiagnosisTest {

    private static final String LOGIN_SIG = "1".repeat(64);
    private static final String BIZ_SIG = "2".repeat(64);
    private static final String SECRET = "ENC_SITE_SECRET";

    private static final String LOGIN_OK =
        "event=api_jwt_login_ok method=POST endpoint=http://10.1.1.5:8081/nccloud/opm/accesstoken query_keys=[grant_type, client_id, biz_center, client_secret, signature] status=200 elapsed_ms=40 token_len=36 expires_in_path=data.expires_in expires_in_type=INTEGER expires_in_raw=3600 ttl_sec=3600 server=nginx content_type=application/json trace_id=- envelope=top_keys=[success, code, data] success=BOOLEAN:true code=1000000000";
    private static final String CALL_VALIDATION_FAILED =
        "event=api_http_call_validation_failed resource=connection_test page=1 attempt=1 method=POST endpoint=http://10.1.1.5:8081/nccloud/api/pim/bi/queryData query_keys=[] auth=jwtLogin token_source=LOGIN sent_headers=[client_id, signature, repeat_check, ucg_flag, Content-Type, access_token] req_content_type=application/json; charset=utf-8 req_body_bytes=2 has_opm_sig=true sig_source=default_headers req_body_sha8=44136fa3 status=200 mode=snapshot_stream server=nginx/1.20.1 content_type=application/json trace_id=gw-77 resp_date=\"Thu, 03 Dec 2026 09:45:00 GMT\" error_code=API_RUNTIME_BUSINESS_ERROR retryable_token_failure=false message=API 返回业务失败，成功标识与配置不符";

    @Test
    void standardOpmConnection_passesConfigChecksAndReportsPass() {
        String callOk = "event=api_http_call_ok resource=connection_test page=1 attempt=1 method=POST endpoint=http://10.1.1.5:8081/nccloud/api/pim/bi/queryData query_keys=[] auth=jwtLogin token_source=LOGIN sent_headers=[client_id, signature] req_content_type=application/json req_body_bytes=2 has_opm_sig=true sig_source=default_headers req_body_sha8=44136fa3 status=200 elapsed_ms=12 mode=snapshot_stream server=- content_type=application/json trace_id=-";

        Map<String, Object> result = ApiConnectionDiagnosis.analyze(
            opmSourceConfig(), opmResource("{}"), Map.of("connected", true, "httpStatus", 200), List.of(LOGIN_OK, callOk));

        assertThat(verdict(result)).containsEntry("code", "PASS_ALL_CHECKS").containsEntry("level", "success");
        assertThat(checks(result)).allSatisfy(check -> assertThat(check.get("status")).as(String.valueOf(check)).isEqualTo("OK"));
        assertThat(checks(result)).anySatisfy(check -> assertThat(String.valueOf(check.get("detail"))).contains("req_body_sha8=44136fa3"));
        assertThat(steps(result)).extracting(step -> step.get("name")).containsExactly("取令牌", "业务调用", "响应校验");
        assertNoSecrets(result);
    }

    @Test
    void gatewayStyleResponseWithoutSuccess_isMissingTopLevelSuccessWithSignatureAdvice() {
        String validation = "event=api_response_validation_failed check=successPath status=200 attempt=1 path=success expected_type=Boolean expected_val=true actual_type=MISSING actual_val=<MISSING> token_expired_hint=false envelope=top_keys=[code, msg] success=MISSING code=5001 msg_field=msg(len=18) msg_hint=SIGNATURE_ERROR";

        Map<String, Object> result = ApiConnectionDiagnosis.analyze(
            opmSourceConfig(),
            opmResource("{}"),
            Map.of("connected", true, "httpStatus", 200, "previewStatus", "invalid_sample", "errorCode", "API_RUNTIME_BUSINESS_ERROR"),
            List.of(LOGIN_OK, CALL_VALIDATION_FAILED, validation)
        );

        assertThat(verdict(result)).containsEntry("code", "DIAG_MISSING_TOP_LEVEL_SUCCESS");
        assertThat(String.valueOf(verdict(result).get("advice"))).contains("SIGNATURE_ERROR").contains("req_body_sha8");
        Map<String, Object> call = steps(result).stream().filter(step -> "业务调用".equals(step.get("name"))).findFirst().orElseThrow();
        assertThat((Map<String, Object>) call.get("fields"))
            .containsEntry("sig_source", "default_headers")
            .containsEntry("req_body_sha8", "44136fa3")
            .containsEntry("server", "nginx/1.20.1")
            .containsEntry("trace_id", "gw-77");
        Map<String, Object> check = steps(result).stream().filter(step -> "响应校验".equals(step.get("name"))).findFirst().orElseThrow();
        assertThat(String.valueOf(((Map<?, ?>) check.get("fields")).get("envelope"))).startsWith("top_keys=[code, msg]");
    }

    @Test
    void verdictsCoverStringTrueCodeMismatchEncryptedHtmlAndNetworkFailures() {
        Map<String, Object> invalid = Map.of("connected", true, "httpStatus", 200, "previewStatus", "invalid_sample");
        assertThat(code(invalid, LOGIN_OK, CALL_VALIDATION_FAILED,
            "event=api_response_validation_failed check=successPath status=200 attempt=1 path=success expected_type=Boolean expected_val=true actual_type=STRING(len=4) actual_val=\"true\" token_expired_hint=false envelope=top_keys=[success, code, data] success=STRING(len=4):\"true\" code=1000000000"))
            .isEqualTo("DIAG_SUCCESS_IS_STRING_TRUE");
        assertThat(code(invalid, LOGIN_OK, CALL_VALIDATION_FAILED,
            "event=api_response_validation_failed check=successPath status=200 attempt=1 path=success expected_type=Boolean expected_val=true actual_type=BOOLEAN actual_val=false token_expired_hint=false envelope=top_keys=[success, code, message] success=BOOLEAN:false code=2001 msg_field=message(len=9) msg_hint=AUTH_OR_PERMISSION_ERROR"))
            .isEqualTo("DIAG_SUCCESS_FALSE_BIZ_ERROR");
        assertThat(code(invalid, LOGIN_OK, CALL_VALIDATION_FAILED,
            "event=api_response_validation_failed check=codePath status=200 attempt=1 path=code expected_type=String expected_val=1000000000 actual_type=STRING(len=1) actual_val=\"1\" token_expired_hint=false envelope=top_keys=[success, code, data] success=BOOLEAN:true code=1"))
            .isEqualTo("DIAG_CODE_MISMATCH");
        assertThat(code(invalid, LOGIN_OK, CALL_VALIDATION_FAILED,
            "event=api_response_validation_failed check=successPath status=200 attempt=1 path=success expected_type=Boolean expected_val=true actual_type=MISSING actual_val=<MISSING> token_expired_hint=false envelope=top_keys=[data] success=MISSING data=STRING(len=512,suspected_encrypted=true) suspected_encrypted=true"))
            .isEqualTo("DIAG_ENCRYPTED_OR_STRING_RESPONSE");
        assertThat(code(invalid, LOGIN_OK, CALL_VALIDATION_FAILED.replace("content_type=application/json", "content_type=text/html"),
            "event=api_snapshot_parse_failed attempt=1 reason=invalid_json error_type=JsonParseException bytes=120 top_keys=[]"))
            .isEqualTo("DIAG_NON_JSON_HTML");
        assertThat(code(Map.of("connected", false),
            "event=api_jwt_login_io_error method=POST endpoint=http://10.1.1.5:8081/nccloud/opm/accesstoken query_keys=[grant_type] elapsed_ms=861 error_type=HttpHostConnectException"))
            .isEqualTo("NETWORK_UNREACHABLE");
        assertThat(code(Map.of("connected", false),
            "event=api_jwt_login_io_error method=POST endpoint=http://erp.site/nccloud/opm/accesstoken query_keys=[grant_type] elapsed_ms=3 error_type=UnknownHostException"))
            .isEqualTo("NETWORK_DNS_FAILED");
        assertThat(code(Map.of("connected", false),
            "event=api_jwt_login_http_error method=POST endpoint=http://10.1.1.5:8081/nccloud/opm/accesstoken query_keys=[grant_type] req_content_type=application/x-www-form-urlencoded status=403 elapsed_ms=9 server=nginx content_type=text/html trace_id=- resp_date=\"-\" resp_bytes=120 response_summary=HTML_DOCUMENT(bytes=120,content_type=text/html)"))
            .isEqualTo("LOGIN_HTTP_ERROR");
        assertThat(code(Map.of("connected", true, "httpStatus", 200, "previewStatus", "snapshot_incomplete", "message", "快照需要单页 HTTP 200 响应"),
            LOGIN_OK, "event=api_http_call_ok resource=connection_test page=1 attempt=1 method=POST endpoint=http://x/nccloud/api/pim/bi/queryData status=200"))
            .isEqualTo("DIAG_SNAPSHOT_COUNT_MISMATCH");
    }

    @Test
    void configChecksFlagMissingSecretNonStandardPolicyAndUnsignedCustomBody() {
        Map<String, Object> sourceConfig = new java.util.LinkedHashMap<>(opmSourceConfig());
        sourceConfig.put("secrets", Map.of());
        Map<String, Object> resource = new java.util.LinkedHashMap<>(opmResource("{\"year\":\"2026\"}"));
        resource.put("responsePolicy", Map.of("successPath", "success", "successValue", "true", "codePath", "data.code"));

        Map<String, Object> result = ApiConnectionDiagnosis.analyze(sourceConfig, resource, Map.of("connected", false), List.of());

        assertThat(checks(result)).anySatisfy(check -> assertThat(check).containsEntry("item", "托管密钥").containsEntry("status", "FAIL"));
        assertThat(checks(result)).anySatisfy(check -> {
            assertThat(check).containsEntry("item", "请求体").containsEntry("status", "WARN");
            assertThat(String.valueOf(check.get("detail"))).contains("req_body_sha8=461ea485").contains("连接的默认请求头");
        });
        assertThat(checks(result)).anySatisfy(check -> {
            assertThat(check).containsEntry("item", "响应校验配置").containsEntry("status", "WARN");
            assertThat(String.valueOf(check.get("detail"))).contains("codePath=data.code").contains("successValue 是字符串");
        });
        assertNoSecrets(result);
    }

    private static String code(Map<String, Object> testResponse, String... events) {
        return String.valueOf(verdict(ApiConnectionDiagnosis.analyze(opmSourceConfig(), opmResource("{}"), testResponse, List.of(events))).get("code"));
    }

    private static Map<String, Object> opmSourceConfig() {
        return Map.of(
            "baseUrl", "http://10.1.1.5:8081",
            "authProvider", "jwtLogin",
            "auth", Map.of(
                "provider", "jwtLogin",
                "loginUrl", "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=BI&biz_center=S001&client_secret={{secrets.password}}&signature=" + LOGIN_SIG,
                "tokenPath", "data.access_token",
                "tokenPlacement", "header",
                "tokenHeaderName", "access_token"
            ),
            "defaultHeaders", Map.of(
                "client_id", "BI",
                "signature", BIZ_SIG,
                "repeat_check", "Y",
                "ucg_flag", "y",
                "Content-Type", "application/json;charset=utf-8"
            ),
            "secrets", Map.of("password", SECRET)
        );
    }

    private static Map<String, Object> opmResource(String body) {
        return Map.of(
            "path", "/nccloud/api/pim/bi/queryData",
            "method", "POST",
            "bodyTemplate", body,
            "recordPath", "data.datas",
            "responsePolicy", Map.of(
                "successPath", "success", "successValue", true, "codePath", "code", "successCode", "1000000000", "totalPath", "data.total")
        );
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> verdict(Map<String, Object> result) {
        return (Map<String, Object>) result.get("verdict");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> checks(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("checks");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> steps(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("steps");
    }

    private static void assertNoSecrets(Map<String, Object> result) {
        assertThat(String.valueOf(result)).doesNotContain(LOGIN_SIG).doesNotContain(BIZ_SIG).doesNotContain(SECRET);
    }
}
