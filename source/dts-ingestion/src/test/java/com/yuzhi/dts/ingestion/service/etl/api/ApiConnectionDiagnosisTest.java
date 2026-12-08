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
            .containsEntry("auth_source", "LOGIN")
            .doesNotContainKey("token_source")
            .containsEntry("sig_source", "default_headers")
            .containsEntry("req_body_sha8", "44136fa3")
            .containsEntry("req_content_type", "application/json; charset=utf-8")
            .containsEntry("server", "nginx/1.20.1")
            .containsEntry("trace_id", "gw-77");
        Map<String, Object> check = steps(result).stream().filter(step -> "响应校验".equals(step.get("name"))).findFirst().orElseThrow();
        assertThat(String.valueOf(((Map<?, ?>) check.get("fields")).get("envelope"))).startsWith("top_keys=[code, msg]");
    }

    @Test
    void redirectRefreshRetryEmptySnapshotCiphertextAndSpacedFieldsAreDiagnosedAccurately() {
        // 3xx redirect emits api_http_call_redirect (not api_http_call_http_error)
        String redirectEvent =
            "event=api_http_call_redirect resource=connection_test page=1 attempt=1 method=POST endpoint=http://10.1.1.5:8081/nccloud/api/pim/bi/queryData query_keys=[] status=302 elapsed_ms=8 follow_redirects=false location_target=https://10.1.1.5:8443/nccloud/api/pim/bi/queryData server=Apache Tomcat/9.0 trace_id=gw-302";
        Map<String, Object> redirectResult = ApiConnectionDiagnosis.analyze(
            opmSourceConfig(),
            opmResource("{}"),
            Map.of("connected", false, "httpStatus", 302, "errorCode", "API_RUNTIME_REDIRECT"),
            List.of(LOGIN_OK, redirectEvent)
        );
        assertThat(verdict(redirectResult)).containsEntry("code", "DIAG_REDIRECT_NOT_ALLOWED");
        assertThat(String.valueOf(verdict(redirectResult).get("advice"))).contains("https://10.1.1.5:8443/nccloud/api/pim/bi/queryData");
        Map<String, Object> redirectStep = steps(redirectResult).stream().filter(step -> "业务调用".equals(step.get("name"))).findFirst().orElseThrow();
        assertThat(redirectStep).containsEntry("status", "FAIL");
        assertThat((Map<String, Object>) redirectStep.get("fields"))
            .containsEntry("status", "302")
            .containsEntry("location_target", "https://10.1.1.5:8443/nccloud/api/pim/bi/queryData")
            .containsEntry("server", "Apache Tomcat/9.0");

        // Cached token expired on attempt 1, auto-refreshed and succeeded on attempt 2 -> PASS_ALL_CHECKS
        String refreshRetry =
            "event=api_jwt_token_refresh_retry resource=connection_test page=1 attempt=1 method=POST endpoint=http://10.1.1.5:8081/nccloud/api/pim/bi/queryData trigger_status=200 elapsed_ms=10 reason=http200_token_expired";
        String callOk =
            "event=api_http_call_ok resource=connection_test page=1 attempt=2 method=POST endpoint=http://10.1.1.5:8081/nccloud/api/pim/bi/queryData query_keys=[] auth=jwtLogin token_source=LOGIN sent_headers=[client_id, signature] req_content_type=application/json; charset=utf-8 req_body_bytes=2 has_opm_sig=true sig_source=default_headers req_body_sha8=44136fa3 status=200 elapsed_ms=12 resp_bytes=120 records=2 declared_total=2 server=nginx content_type=application/json; charset=utf-8 trace_id=-";
        Map<String, Object> retriedSuccess = ApiConnectionDiagnosis.analyze(
            opmSourceConfig(),
            opmResource("{}"),
            Map.of("connected", true, "httpStatus", 200, "sampleCount", 2),
            List.of(
                "event=api_response_validation_failed check=successPath status=200 attempt=1 path=success expected_type=Boolean expected_val=true actual_type=BOOLEAN actual_val=false token_expired_hint=true envelope=top_keys=[success, msg] success=BOOLEAN:false msg_hint=TOKEN_EXPIRED_OR_INVALID",
                CALL_VALIDATION_FAILED,
                refreshRetry,
                LOGIN_OK,
                callOk
            )
        );
        assertThat(verdict(retriedSuccess)).containsEntry("code", "PASS_ALL_CHECKS");
        assertThat(steps(retriedSuccess)).anySatisfy(step -> assertThat(step).containsEntry("name", "响应校验").containsEntry("status", "OK"));

        // snapshot_incomplete marks 响应校验 as WARN instead of OK and distinguishes empty snapshot from count mismatch
        Map<String, Object> emptySnap = ApiConnectionDiagnosis.analyze(
            opmSourceConfig(),
            opmResource("{}"),
            Map.of("connected", true, "httpStatus", 200, "previewStatus", "snapshot_incomplete", "sampleCount", 0, "message", "当前任务禁止用空快照覆盖目标表。"),
            List.of(LOGIN_OK, callOk)
        );
        assertThat(verdict(emptySnap)).containsEntry("code", "DIAG_EMPTY_SNAPSHOT");
        assertThat(steps(emptySnap)).anySatisfy(step -> assertThat(step).containsEntry("name", "响应校验").containsEntry("status", "WARN"));

        Map<String, Object> mismatchSnap = ApiConnectionDiagnosis.analyze(
            opmSourceConfig(),
            opmResource("{}"),
            Map.of("connected", true, "httpStatus", 200, "previewStatus", "snapshot_incomplete", "sampleCount", 10, "message", "快照需要单页 HTTP 200 响应，且实际记录数必须与源端声明的总数一致。"),
            List.of(LOGIN_OK, callOk)
        );
        assertThat(verdict(mismatchSnap)).containsEntry("code", "DIAG_SNAPSHOT_COUNT_MISMATCH");
        assertThat(steps(mismatchSnap)).anySatisfy(step -> assertThat(step).containsEntry("name", "响应校验").containsEntry("status", "WARN"));

        // Non-JSON raw ciphertext (no JSON quotes) and spaced angle-bracket/content-type values
        String rawCipherParse =
            "event=api_response_parse_failed status=200 attempt=1 reason=invalid_json error_type=JsonParseException body_summary=SUSPECTED_CIPHERTEXT(bytes=512,content_type=text/plain; charset=utf-8)";
        Map<String, Object> cipherResult = ApiConnectionDiagnosis.analyze(
            opmSourceConfig(),
            opmResource("{}"),
            Map.of("connected", true, "httpStatus", 200, "previewStatus", "invalid_sample"),
            List.of(LOGIN_OK, CALL_VALIDATION_FAILED, rawCipherParse)
        );
        assertThat(verdict(cipherResult)).containsEntry("code", "DIAG_ENCRYPTED_OR_STRING_RESPONSE");
        Map<String, Object> cipherStep = steps(cipherResult).stream().filter(step -> "响应校验".equals(step.get("name"))).findFirst().orElseThrow();
        assertThat((Map<String, Object>) cipherStep.get("fields"))
            .containsEntry("body_summary", "SUSPECTED_CIPHERTEXT(bytes=512,content_type=text/plain; charset=utf-8)");

        // Spaced actual_val (<string len=512,...>) and unknown msg_hint must not point users at browser DevTools
        String unknownBizError =
            "event=api_response_validation_failed check=successPath status=200 attempt=1 path=success expected_type=Boolean expected_val=true actual_type=STRING(len=40) actual_val=<string len=40> token_expired_hint=false envelope=top_keys=[success, msg] success=STRING(len=40):<string len=40> msg_hint=UNKNOWN";
        Map<String, Object> spacedValResult = ApiConnectionDiagnosis.analyze(
            opmSourceConfig(),
            opmResource("{}"),
            Map.of("connected", true, "httpStatus", 200, "previewStatus", "invalid_sample"),
            List.of(LOGIN_OK, CALL_VALIDATION_FAILED, unknownBizError)
        );
        Map<String, Object> valStep = steps(spacedValResult).stream().filter(step -> "响应校验".equals(step.get("name"))).findFirst().orElseThrow();
        assertThat((Map<String, Object>) valStep.get("fields")).containsEntry("actual_val", "<string len=40>");
        assertThat(String.valueOf(verdict(spacedValResult).get("advice"))).doesNotContain("浏览器开发者工具");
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

        // Blank query parameter values (e.g. client_secret=&signature=) must also be flagged as FAIL
        Map<String, Object> blankSecretSource = new java.util.LinkedHashMap<>(opmSourceConfig());
        blankSecretSource.put("auth", Map.of(
            "provider", "jwtLogin",
            "loginUrl", "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=BI&biz_center=S001&client_secret=&signature=",
            "tokenPath", "data.access_token",
            "tokenPlacement", "header",
            "tokenHeaderName", "access_token"
        ));
        Map<String, Object> blankResult = ApiConnectionDiagnosis.analyze(blankSecretSource, opmResource("{}"), Map.of("connected", false), List.of());
        assertThat(checks(blankResult)).anySatisfy(check ->
            assertThat(check).containsEntry("item", "登录参数").containsEntry("status", "FAIL"));
        assertThat(checks(blankResult)).anySatisfy(check ->
            assertThat(check).containsEntry("item", "托管密钥").containsEntry("status", "FAIL"));
    }

    @Test
    void genericRestApiTasksUseGenericChecksAndOAuth2StepsWithoutOpmWording() {
        Map<String, Object> bearerSource = Map.of(
            "baseUrl", "https://api.example.test",
            "authProvider", "bearerToken",
            "auth", Map.of("provider", "bearerToken", "tokenRef", "accessToken"),
            "secrets", Map.of("accessToken", "bearer-secret-xyz")
        );
        Map<String, Object> getResource = Map.of(
            "path", "/v1/orders",
            "method", "GET",
            "recordPath", "data.items",
            "landing", Map.of("writeMode", "append_dedup")
        );
        assertThat(ApiConnectionDiagnosis.isYonbipOpm(bearerSource, getResource)).isFalse();

        Map<String, Object> okResult = ApiConnectionDiagnosis.analyze(
            bearerSource,
            getResource,
            Map.of("connected", true, "httpStatus", 200, "sampleCount", 5),
            List.of("event=api_http_call_ok method=GET path=/v1/orders status=200 elapsed_ms=42 bytes=512 content_type=application/json auth_source=NONE sig_source=none req_body_bytes=0 req_body_sha8=e3b0c442 server=nginx")
        );
        assertThat(verdict(okResult)).containsEntry("code", "PASS_ALL_CHECKS");
        assertThat(checks(okResult))
            .extracting(check -> check.get("item"))
            .contains("API 地址", "接口路径", "认证方式", "响应与落地配置")
            .doesNotContain("业务签名", "登录参数");
        assertThat(String.valueOf(okResult)).doesNotContain("bearer-secret-xyz");

        Map<String, Object> oauthSource = Map.of(
            "baseUrl", "https://api.example.test",
            "authProvider", "oauth2ClientCredentials",
            "auth", Map.of("provider", "oauth2ClientCredentials", "tokenUrl", "https://auth.example.test/oauth/token", "clientId", "dts", "clientSecretRef", "clientSecret"),
            "secrets", Map.of("clientSecret", "oauth-secret-xyz")
        );
        Map<String, Object> oauthFail = ApiConnectionDiagnosis.analyze(
            oauthSource,
            getResource,
            Map.of("connected", false, "httpStatus", 401, "errorCode", "API_RUNTIME_AUTH"),
            List.of("event=api_oauth2_token_http_error status=401 elapsed_ms=30 content_type=application/json")
        );
        assertThat(verdict(oauthFail)).containsEntry("code", "LOGIN_HTTP_ERROR");
        assertThat(String.valueOf(verdict(oauthFail).get("advice"))).doesNotContain("用友");
        assertThat(steps(oauthFail)).anySatisfy(step ->
            assertThat(step).containsEntry("name", "取令牌").containsEntry("status", "FAIL").containsEntry("event", "api_oauth2_token_http_error"));
        assertThat(String.valueOf(oauthFail)).doesNotContain("oauth-secret-xyz");

        Map<String, Object> oauthNoToken = ApiConnectionDiagnosis.analyze(
            oauthSource,
            getResource,
            Map.of("connected", false, "httpStatus", 200, "errorCode", "API_RUNTIME_AUTH"),
            List.of("event=api_oauth2_token_missing_token status=200 elapsed_ms=25 content_type=application/json")
        );
        assertThat(verdict(oauthNoToken)).containsEntry("code", "LOGIN_NO_TOKEN");
        assertThat(String.valueOf(verdict(oauthNoToken).get("advice"))).doesNotContain("用友");

        Map<String, Object> missingSecretBearer = Map.of(
            "baseUrl", "https://api.example.test",
            "authProvider", "bearerToken",
            "auth", Map.of("provider", "bearerToken", "tokenRef", "accessToken"),
            "secrets", Map.of()
        );
        Map<String, Object> missingCheck = ApiConnectionDiagnosis.analyze(missingSecretBearer, getResource, Map.of("connected", false), List.of());
        assertThat(checks(missingCheck)).anySatisfy(check ->
            assertThat(check).containsEntry("item", "认证方式").containsEntry("status", "FAIL"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void enhancedDiagnosticsSurfaceCodeHintsProxyHeadersAndNewAuthMetadataKeys() {
        String loginOkNew =
            "event=api_jwt_login_ok method=POST endpoint=http://10.1.1.5:8081/nccloud/opm/accesstoken query_keys=[grant_type, client_id] status=200 elapsed_ms=35 auth_len=36 expires_in_path=data.expires_in expires_in_type=INTEGER expires_in_raw=1000000 ttl_sec=1000 server=nginx/1.30.8 via=1.1 edge-gw content_type=application/json;charset=utf-8 content_encoding=gzip content_length=180 trace_id=- envelope=top_keys=[success, code, data] success=BOOLEAN:true code=1000000000";
        String callFailNew =
            "event=api_http_call_validation_failed resource=task_101 page=1 attempt=1 method=POST endpoint=http://10.1.1.5:8081/nccloud/api/pim/bi/queryData query_keys=[] auth=jwtLogin auth_source=LOGIN sent_headers=[client_id, signature, repeat_check, ucg_flag, Content-Type, access_token] req_content_type=application/json;charset=utf-8 req_body_bytes=2 has_opm_sig=true sig_source=default_headers req_body_sha8=44136fa3 status=200 elapsed_ms=25 resp_bytes=92 server=nginx/1.30.8 via=1.1 edge-gw content_type=application/json content_encoding=- content_length=92 trace_id=- resp_date=\"Fri, 04 Dec 2026 09:10:00 GMT\" error_code=API_RUNTIME_BUSINESS_ERROR retryable_auth_failure=false message=API 返回业务失败，成功标识与配置不符，success 为布尔值 false，code=4001";
        String validationMissingHeader =
            "event=api_response_validation_failed check=successPath status=200 attempt=1 path=success expected_type=Boolean expected_val=true actual_type=BOOLEAN actual_val=false auth_expired_hint=false envelope=top_keys=[success, code, message, errorStack] success=BOOLEAN:false code=4001 msg_field=message(len=18) msg_hint=MISSING_AUTH_HEADER msg_clues=[MISSING_AUTH_HEADER, AUTH_OR_PERMISSION_ERROR] has_error_stack=true";

        Map<String, Object> result = ApiConnectionDiagnosis.analyze(
            opmSourceConfig(),
            opmResource("{}"),
            Map.of("connected", true, "httpStatus", 200, "previewStatus", "invalid_sample", "errorCode", "API_RUNTIME_BUSINESS_ERROR"),
            List.of(loginOkNew, callFailNew, validationMissingHeader)
        );

        assertThat(verdict(result)).containsEntry("code", "DIAG_SUCCESS_FALSE_BIZ_ERROR");
        assertThat(String.valueOf(verdict(result).get("title")))
            .contains("success=false")
            .contains("code=4001")
            .contains("MISSING_AUTH_HEADER");
        assertThat(String.valueOf(verdict(result).get("advice")))
            .contains("underscores_in_headers on")
            .contains("nginx/1.30.8")
            .contains("errorStack")
            .contains("[MISSING_AUTH_HEADER, AUTH_OR_PERMISSION_ERROR]");

        Map<String, Object> loginStep = steps(result).stream().filter(s -> "取令牌".equals(s.get("name"))).findFirst().orElseThrow();
        assertThat((Map<String, Object>) loginStep.get("fields"))
            .containsEntry("auth_len", "36")
            .containsEntry("via", "1.1 edge-gw")
            .containsEntry("content_encoding", "gzip")
            .containsEntry("content_length", "180");

        Map<String, Object> callStep = steps(result).stream().filter(s -> "业务调用".equals(s.get("name"))).findFirst().orElseThrow();
        assertThat((Map<String, Object>) callStep.get("fields"))
            .containsEntry("auth_source", "LOGIN")
            .containsEntry("retryable_auth_failure", "false")
            .containsEntry("via", "1.1 edge-gw")
            .containsEntry("content_length", "92")
            .doesNotContainKey("content_encoding");

        Map<String, Object> valStep = steps(result).stream().filter(s -> "响应校验".equals(s.get("name"))).findFirst().orElseThrow();
        assertThat((Map<String, Object>) valStep.get("fields"))
            .containsEntry("auth_expired_hint", "false")
            .containsEntry("code", "4001")
            .containsEntry("msg_hint", "MISSING_AUTH_HEADER")
            .containsEntry("msg_clues", "[MISSING_AUTH_HEADER, AUTH_OR_PERMISSION_ERROR]");

        // Verify new OPM hints produce targeted guidance
        Map<String, String> newHints = Map.of(
            "USER_CONTEXT_ERROR", "默认 NCC 用户",
            "APP_OR_CLIENT_DISABLED", "应用状态",
            "ENDPOINT_OR_API_NOT_FOUND", "接口路径",
            "EMPTY_OR_NO_DATA", "无数据"
        );
        newHints.forEach((hint, expectedPhrase) -> {
            String ev = "event=api_response_validation_failed check=successPath status=200 attempt=1 path=success expected_type=Boolean expected_val=true actual_type=BOOLEAN actual_val=false auth_expired_hint=false envelope=top_keys=[success, code, message] success=BOOLEAN:false code=5002 msg_field=message(len=12) msg_hint=" + hint;
            Map<String, Object> diag = ApiConnectionDiagnosis.analyze(
                opmSourceConfig(),
                opmResource("{}"),
                Map.of("connected", true, "httpStatus", 200, "previewStatus", "invalid_sample"),
                List.of(loginOkNew, callFailNew, ev)
            );
            assertThat(String.valueOf(verdict(diag).get("title"))).contains("code=5002").contains(hint);
            assertThat(String.valueOf(verdict(diag).get("advice"))).contains(expectedPhrase);
        });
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
