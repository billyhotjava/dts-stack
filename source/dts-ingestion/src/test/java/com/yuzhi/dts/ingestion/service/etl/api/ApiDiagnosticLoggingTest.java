package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class ApiDiagnosticLoggingTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private HttpServer server;
    private ExecutorService serverExecutor;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
            serverExecutor = null;
        }
    }

    @Test
    void opmJwtLoginAndBusinessCall_emitsStructuredLogsForLoginCacheAndResponseMetadataWithoutLeaks() throws Exception {
        String encSecret = "ENC_CLIENT_SECRET_XYZ%2B123%3D";
        String loginSig = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String bizSig = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";
        String accessToken = "OPM_SECRET_ACCESS_TOKEN_9876543210";
        String securityKey = "OPM_SECURITY_KEY_SECRET_001";
        String secretRowCode = "SECRET_BUDGET_ROW_CODE_001";
        String secretSupplier = "CONFIDENTIAL_SUPPLIER_CORP";

        startServer(exchange -> {
            exchange.getResponseHeaders().set("Server", "nginx/1.20.1");
            exchange.getResponseHeaders().set("Via", "1.1 corp-gateway");
            exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
            exchange.getResponseHeaders().set("X-Request-Id", "req-opm-20261203-001");
            exchange.getResponseHeaders().set("Date", "Thu, 03 Dec 2026 09:45:00 GMT");
            if ("/nccloud/opm/accesstoken".equals(exchange.getRequestURI().getPath())) {
                write(
                    exchange,
                    200,
                    "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"" + accessToken
                        + "\",\"security_key\":\"" + securityKey + "\",\"expires_in\":3600}}"
                );
                return;
            }
            write(
                exchange,
                200,
                "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"total\":2,\"datas\":[{\"budget_code\":\"" + secretRowCode
                    + "\",\"supplier_name\":\"" + secretSupplier + "\"},{\"budget_code\":\"BGT-002\",\"supplier_name\":\"OTHER\"}]}}"
            );
        });

        Logger logger = (Logger) LoggerFactory.getLogger("com.yuzhi.dts.ingestion.service.etl.api");
        ListAppender<ILoggingEvent> appender = attach(logger);
        try {
            ApiHttpEngine engine = engine();
            ExecutionPlan plan = opmPlan(encSecret, loginSig, bizSig);

            List<ApiHttpEngine.ApiHttpResult> first = engine.execute(plan);
            List<ApiHttpEngine.ApiHttpResult> second = engine.execute(plan);
            assertThat(first.getFirst().records()).hasSize(2);
            assertThat(second.getFirst().records()).hasSize(2);

            List<String> messages = formattedMessages(appender);
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_jwt_login_ok")
                .contains("endpoint=http://127.0.0.1:")
                .contains("/nccloud/opm/accesstoken")
                .contains("query_keys=[grant_type, client_id, biz_center, client_secret, signature]")
                .contains("auth_len=" + accessToken.length())
                .contains("expires_in_type=INTEGER")
                .contains("expires_in_raw=3600")
                .contains("ttl_sec=3600")
                .contains("server=nginx/1.20.1")
                .contains("via=1.1 corp-gateway")
                .contains("content_length=")
                .contains("trace_id=req-opm-20261203-001")
                .contains("data=OBJECT(keys=[access_token, security_key, expires_in],expires_in=3600)"));

            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_http_call_ok")
                .contains("auth_source=LOGIN")
                .contains("req_content_type=application/json; charset=UTF-8")
                .contains("has_opm_sig=true")
                .contains("sig_source=opm_body_signature")
                // sha256('{"year":"2026"}'); OpmCredential prints the same fingerprint for the signed body.
                .contains("req_body_sha8=461ea485")
                .contains("records=2")
                .contains("declared_total=2")
                .contains("server=nginx/1.20.1")
                .contains("via=1.1 corp-gateway")
                .contains("content_length=")
                .contains("trace_id=req-opm-20261203-001")
                .contains("access_token")
                .contains("signature"));

            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_http_call_ok")
                .contains("auth_source=CACHE"));

            assertNoLeak(messages, List.of(
                encSecret,
                "client_secret=",
                loginSig,
                bizSig,
                accessToken,
                securityKey,
                secretRowCode,
                secretSupplier
            ));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void staticSignatureInDefaultHeaders_logsSignatureSourceAndBodyFingerprintWithoutSignature() throws Exception {
        String staticSig = "3333333333333333333333333333333333333333333333333333333333333333";
        startServer(exchange -> {
            if ("/nccloud/opm/accesstoken".equals(exchange.getRequestURI().getPath())) {
                write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"TOK_STATIC\",\"expires_in\":3600}}");
                return;
            }
            write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"total\":0,\"datas\":[]}}");
        });
        ExecutionPlan plan = opmPlan("ENC_STATIC", "4444444444444444444444444444444444444444444444444444444444444444", staticSig);
        @SuppressWarnings("unchecked")
        Map<String, Object> sourceConfig = (Map<String, Object>) plan.payload().get("sourceConfig");
        Map<String, Object> defaultHeaders = new LinkedHashMap<>((Map<String, Object>) sourceConfig.get("defaultHeaders"));
        defaultHeaders.put("signature", staticSig);
        sourceConfig.put("defaultHeaders", defaultHeaders);
        sourceConfig.put("resources", List.of(Map.of(
            "resourceId", "erp_project",
            "path", "/nccloud/api/pim/bi/queryProject",
            "method", "POST",
            "bodyTemplate", "{}",
            "recordPath", "data.datas"
        )));

        Logger logger = (Logger) LoggerFactory.getLogger("com.yuzhi.dts.ingestion.service.etl.api");
        ListAppender<ILoggingEvent> appender = attach(logger);
        try {
            engine().execute(plan);

            List<String> messages = formattedMessages(appender);
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_http_call_ok")
                .contains("has_opm_sig=true")
                .contains("sig_source=default_headers")
                .contains("req_body_sha8=44136fa3"));
            assertNoLeak(messages, List.of(staticSig, "TOK_STATIC"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void http200MissingSuccessGatewayError_emitsEnvelopeStructureAndMessageHintForJointDebugging() throws Exception {
        String encSecret = "ENC_SECRET_GW_01";
        String loginSig = "1111111111111111111111111111111111111111111111111111111111111111";
        String bizSig = "2222222222222222222222222222222222222222222222222222222222222222";
        String rawMsg = "签名验证失败: signature mismatch SECRET_GW_NOTE";
        String rawStack = "java.lang.SecurityException: INTERNAL_STACK_FRAME_SECRET";

        startServer(exchange -> {
            exchange.getResponseHeaders().set("Server", "openresty/1.21");
            exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
            exchange.getResponseHeaders().set("X-Trace-Id", "trace-yy-9988");
            exchange.getResponseHeaders().set("Date", "Thu, 03 Dec 2026 09:45:00 GMT");
            if ("/nccloud/opm/accesstoken".equals(exchange.getRequestURI().getPath())) {
                write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"TOK_GW_01\",\"expires_in\":3600}}");
                return;
            }
            write(exchange, 200, "{\"code\":\"5001\",\"msg\":\"" + rawMsg + "\",\"errorStack\":\"" + rawStack + "\"}");
        });

        Logger logger = (Logger) LoggerFactory.getLogger("com.yuzhi.dts.ingestion.service.etl.api");
        ListAppender<ILoggingEvent> appender = attach(logger);
        try {
            ApiHttpEngine engine = engine();
            assertThatThrownBy(() -> engine.execute(opmPlan(encSecret, loginSig, bizSig)))
                .isInstanceOf(ApiHttpException.class)
                .satisfies(ex -> assertThat(((ApiHttpException) ex).getCode()).isEqualTo("API_RUNTIME_BUSINESS_ERROR"));

            List<String> messages = formattedMessages(appender);
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_response_validation_failed")
                .contains("check=successPath")
                .contains("path=success")
                .contains("expected_type=Boolean")
                .contains("expected_val=true")
                .contains("actual_type=MISSING")
                .contains("actual_val=<MISSING>")
                .contains("top_keys=[code, msg, errorStack]")
                .contains("success=MISSING")
                .contains("code=5001")
                .contains("msg_field=msg(len=")
                .contains("msg_hint=SIGNATURE_ERROR")
                .contains("has_error_stack=true"));

            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_http_call_validation_failed")
                .contains("server=openresty/1.21")
                .contains("trace_id=trace-yy-9988")
                .contains("resp_date=\"")
                .contains(" GMT\"")
                .contains("error_code=API_RUNTIME_BUSINESS_ERROR"));

            assertNoLeak(messages, List.of(encSecret, loginSig, bizSig, "TOK_GW_01", rawMsg, "SECRET_GW_NOTE", rawStack));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void http200StringSuccessEncryptedAndHtmlResponses_emitDistinctRootCauseDiagnostics() throws Exception {
        AtomicReference<String> bizBody = new AtomicReference<>();
        AtomicReference<String> bizContentType = new AtomicReference<>("application/json");
        String cipherPayload = "U2FsdGVkX19hYmNkZWZnaGlqa2xtbm9wcXJzdHV2d3h5ejAxMjM0NTY3ODkwMTIz";
        String htmlSecret = "SSO_PORTAL_NONCE_SECRET_999";

        startServer(exchange -> {
            if ("/nccloud/opm/accesstoken".equals(exchange.getRequestURI().getPath())) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"TOK_VAR_01\",\"expires_in\":3600}}");
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", bizContentType.get());
            write(exchange, 200, bizBody.get());
        });

        Logger logger = (Logger) LoggerFactory.getLogger("com.yuzhi.dts.ingestion.service.etl.api");
        ListAppender<ILoggingEvent> appender = attach(logger);
        try {
            ApiHttpEngine engine = engine();
            ExecutionPlan plan = opmPlan(
                "ENC_VAR_01",
                "3333333333333333333333333333333333333333333333333333333333333333",
                "4444444444444444444444444444444444444444444444444444444444444444"
            );

            // 1. String "true" instead of boolean true
            bizBody.set("{\"success\":\"true\",\"code\":\"1000000000\",\"data\":{\"total\":0,\"datas\":[]}}");
            assertThatThrownBy(() -> engine.execute(plan))
                .isInstanceOf(ApiHttpException.class)
                .extracting("code").isEqualTo("API_RUNTIME_BUSINESS_ERROR");

            // 2. Suspected encrypted payload without success field
            bizBody.set("{\"data\":\"" + cipherPayload + "\"}");
            assertThatThrownBy(() -> engine.execute(plan))
                .isInstanceOf(ApiHttpException.class)
                .extracting("code").isEqualTo("API_RUNTIME_BUSINESS_ERROR");

            // 3. HTML SSO redirect/error page with HTTP 200
            bizContentType.set("text/html;charset=UTF-8");
            bizBody.set("<!DOCTYPE html><html><body>SSO Login " + htmlSecret + "</body></html>");
            assertThatThrownBy(() -> engine.execute(plan))
                .isInstanceOf(ApiHttpException.class)
                .extracting("code").isEqualTo("API_RUNTIME_RESPONSE_PARSE");

            List<String> messages = formattedMessages(appender);
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_response_validation_failed")
                .contains("actual_type=STRING(len=4)")
                .contains("actual_val=\"true\"")
                .contains("success=STRING(len=4):\"true\""));

            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_response_validation_failed")
                .contains("top_keys=[data]")
                .contains("data=STRING(len=64,suspected_encrypted=true)")
                .contains("suspected_encrypted=true"));

            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_response_parse_failed")
                .contains("reason=invalid_json")
                .contains("body_summary=HTML_DOCUMENT(bytes="));

            assertNoLeak(messages, List.of(cipherPayload, htmlSecret, "TOK_VAR_01", "ENC_VAR_01"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void jwtLoginHtmlParseErrorTokenRefreshRetryAndStreamingFailure_emitCompleteDiagnosticsWithoutLeaks() throws Exception {
        AtomicReference<String> loginMode = new AtomicReference<>("html200");
        AtomicInteger bizCalls = new AtomicInteger();
        String loginHtmlSecret = "LOGIN_HTML_PRIVATE_BODY_888";
        String encSecret = "ENC_STREAM_SECRET_01";

        startServer(exchange -> {
            if ("/nccloud/opm/accesstoken".equals(exchange.getRequestURI().getPath())) {
                if ("html200".equals(loginMode.get())) {
                    exchange.getResponseHeaders().set("Content-Type", "text/html");
                    write(exchange, 200, "<html><body>WAF Blocked " + loginHtmlSecret + "</body></html>");
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"TOK_RETRY_" + bizCalls.get() + "\",\"expires_in\":3600}}");
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            if (bizCalls.incrementAndGet() == 1) {
                write(exchange, 200, "{\"success\":false,\"code\":\"\",\"message\":\"token失效，请重新获取token\"}");
                return;
            }
            write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"total\":1,\"datas\":[{\"id\":1}]}}");
        });

        Logger logger = (Logger) LoggerFactory.getLogger("com.yuzhi.dts.ingestion.service.etl.api");
        ListAppender<ILoggingEvent> appender = attach(logger);
        try {
            ApiHttpEngine engine = engine();
            ExecutionPlan plan = opmPlan(
                encSecret,
                "5555555555555555555555555555555555555555555555555555555555555555",
                "6666666666666666666666666666666666666666666666666666666666666666"
            );

            // 1. Login returns HTTP 200 HTML -> dedicated parse error log
            assertThatThrownBy(() -> engine.execute(plan))
                .isInstanceOf(ApiHttpException.class)
                .hasMessage("JWT 登录调用失败");

            // 2. HTTP 200 token expired -> refresh retry -> success
            loginMode.set("ok");
            List<ApiHttpEngine.ApiHttpResult> recovered = engine.execute(plan);
            assertThat(recovered.getFirst().records()).hasSize(1);

            // 3. Streaming snapshot reader captures top_keys, code, msg_hint, has_error_stack without storing raw text
            Map<String, Object> responsePolicy = Map.of(
                "successPath", "success",
                "successValue", true,
                "codePath", "code",
                "successCode", "1000000000",
                "totalPath", "data.total"
            );
            ApiSnapshotBodyReader reader = ApiSnapshotBodyReader.forSnapshot(
                new ApiSnapshotConfig("budget", false, Map.of("recordPath", "data.datas", "responsePolicy", responsePolicy))
            );
            String streamRawMsg = "biz_center 数据源不存在 STREAM_RAW_MSG_SECRET";
            String streamRawStack = "java.lang.IllegalStateException: STREAM_STACK_SECRET";
            byte[] streamFailBody = ("{\"code\":\"E5001\",\"msg\":\"" + streamRawMsg + "\",\"errorStack\":\"" + streamRawStack
                + "\",\"data\":{\"total\":0,\"datas\":[]}}").getBytes(StandardCharsets.UTF_8);
            assertThatThrownBy(() -> reader.read(new ByteArrayInputStream(streamFailBody), streamFailBody.length, streamFailBody.length, 1, (r, n) -> {}))
                .isInstanceOf(ApiHttpException.class)
                .extracting("code").isEqualTo("API_RUNTIME_BUSINESS_ERROR");

            List<String> messages = formattedMessages(appender);
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_jwt_login_parse_error")
                .contains("status=200")
                .contains("body_summary=HTML_DOCUMENT(bytes="));

            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_response_validation_failed")
                .contains("auth_expired_hint=true")
                .contains("msg_hint=TOKEN_EXPIRED_OR_INVALID"));

            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_jwt_token_refresh_retry")
                .contains("reason=http200_token_expired"));

            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_response_validation_failed")
                .contains("top_keys=[code, data, msg, errorStack]")
                .contains("code=E5001")
                .contains("msg_hint=BIZ_CENTER_OR_ORG_ERROR")
                .contains("has_error_stack=true"));

            assertNoLeak(messages, List.of(loginHtmlSecret, encSecret, "TOK_RETRY_", streamRawMsg, "STREAM_RAW_MSG_SECRET", streamRawStack));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void diagnosticLogSupport_classifiesHintsAndSanitizesHeadersUrisAndScalars() throws Exception {
        URI uri = URI.create("https://user:pass@erp.example.com:8443/nccloud/opm/accesstoken?client_id=app1&client_secret=TOP_SECRET#frag");
        assertThat(ApiDiagnosticLogSupport.safeEndpoint(uri)).isEqualTo("https://erp.example.com:8443/nccloud/opm/accesstoken");
        assertThat(ApiDiagnosticLogSupport.safeQueryKeys(uri)).isEqualTo("[client_id, client_secret]");

        assertThat(ApiDiagnosticLogSupport.sanitizeHeaderValue("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3OCJ9.abcdefghijklmno"))
            .doesNotContain("eyJhbGciOiJIUzI1NiJ9")
            .doesNotContain("abcdefghijklmno");
        assertThat(ApiDiagnosticLogSupport.sanitizeHeaderValue("client_secret=MY_SECRET_123"))
            .doesNotContain("MY_SECRET_123");

        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("token失效，请重新获取token")).isEqualTo("TOKEN_EXPIRED_OR_INVALID");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("请求头 access_token 不能为空")).isEqualTo("MISSING_AUTH_HEADER");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("缺少 client_id 请求头")).isEqualTo("MISSING_AUTH_HEADER");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("验签失败 signature invalid")).isEqualTo("SIGNATURE_ERROR");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("AES decrypt error")).isEqualTo("DECRYPT_OR_ENCRYPT_ERROR");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("安全等级不匹配")).isEqualTo("DECRYPT_OR_ENCRYPT_ERROR");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("重复提交 repeat_check")).isEqualTo("REPEAT_CHECK_ERROR");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("当前应用未绑定默认用户 usercode 为空")).isEqualTo("USER_CONTEXT_ERROR");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("账套 biz_center 错误")).isEqualTo("BIZ_CENTER_OR_ORG_ERROR");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("应用未启用或已停用")).isEqualTo("APP_OR_CLIENT_DISABLED");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("接口未注册或路由不存在")).isEqualTo("ENDPOINT_OR_API_NOT_FOUND");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("无权限访问 forbidden")).isEqualTo("AUTH_OR_PERMISSION_ERROR");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("请求频率过高 rate limit")).isEqualTo("RATE_LIMIT_OR_BUSY");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("upstream gateway timeout")).isEqualTo("TIMEOUT_OR_UPSTREAM");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("未查询到符合条件的数据")).isEqualTo("EMPTY_OR_NO_DATA");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("请求体 JSON 参数格式错误")).isEqualTo("PARAM_OR_BODY_ERROR");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("查询条件不合法")).isEqualTo("PARAM_OR_BODY_ERROR");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("系统异常 NullPointerException")).isEqualTo("SYSTEM_INTERNAL_ERROR");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("   ")).isEqualTo("BLANK");
        assertThat(ApiDiagnosticLogSupport.classifyMessageHint("arbitrary opaque payload")).isEqualTo("UNKNOWN");
        assertThat(ApiDiagnosticLogSupport.classifyMessageClues("access_token为空且未授权访问接口"))
            .containsExactly("MISSING_AUTH_HEADER", "AUTH_OR_PERMISSION_ERROR");

        // Nested data.code / data.msg extraction without leaking raw text
        String nestedSummary = ApiDiagnosticLogSupport.safeEnvelopeSummary(
            OBJECT_MAPPER.readTree("{\"success\":false,\"code\":\"\",\"message\":null,\"data\":{\"code\":\"E403\",\"msg\":\"默认用户未绑定 SECRET_NESTED\"}}")
        );
        assertThat(nestedSummary)
            .contains("code=data.code:E403")
            .contains("msg_field=data.msg(len=")
            .contains("msg_hint=USER_CONTEXT_ERROR")
            .doesNotContain("SECRET_NESTED");

        assertThat(ApiDiagnosticLogSupport.safeScalarPreview(OBJECT_MAPPER.readTree("\"true\""))).isEqualTo("\"true\"");
        assertThat(ApiDiagnosticLogSupport.safeScalarPreview(OBJECT_MAPPER.readTree("\"1000000000\""))).isEqualTo("\"1000000000\"");
        assertThat(ApiDiagnosticLogSupport.safeScalarPreview(OBJECT_MAPPER.readTree("\"E401\""))).isEqualTo("\"E401\"");
        assertThat(ApiDiagnosticLogSupport.safeScalarPreview(OBJECT_MAPPER.readTree("\"SYN_RAW_BODY_PRIVATE_PAYLOAD\"")))
            .isEqualTo("<string len=28>");
    }

    @Test
    void businessCallIoError_logsPreparedRequestContextWithoutLeakingSecrets() throws Exception {
        String encSecret = "ENC_IO_SECRET_01";
        String loginSig = "7".repeat(64);
        String bizSig = "8".repeat(64);
        String accessToken = "TOK_IO_SECRET_99";

        startServer(exchange -> {
            if ("/nccloud/opm/accesstoken".equals(exchange.getRequestURI().getPath())) {
                write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"" + accessToken + "\",\"expires_in\":3600}}");
                return;
            }
            // Abruptly close socket without sending HTTP response headers -> triggers IOException on business call
            exchange.close();
        });

        Logger logger = (Logger) LoggerFactory.getLogger("com.yuzhi.dts.ingestion.service.etl.api");
        ListAppender<ILoggingEvent> appender = attach(logger);
        try {
            assertThatThrownBy(() -> engine().execute(opmPlan(encSecret, loginSig, bizSig)))
                .isInstanceOf(ApiHttpException.class)
                .extracting("code").isEqualTo("API_RUNTIME_NETWORK");

            List<String> messages = formattedMessages(appender);
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("event=api_http_call_io_error")
                .contains("auth=jwtLogin")
                .contains("auth_source=LOGIN")
                .contains("has_opm_sig=true")
                .contains("sig_source=opm_body_signature")
                .contains("req_body_sha8=461ea485")
                .contains("req_body_bytes=15")
                .contains("sent_headers=[")
                .contains("will_retry=false"));
            assertNoLeak(messages, List.of(encSecret, loginSig, bizSig, accessToken));
        } finally {
            logger.detachAppender(appender);
        }
    }

    private ExecutionPlan opmPlan(String encryptedSecret, String loginSig, String bizSig) {
        Map<String, Object> sourceConfig = new LinkedHashMap<>();
        sourceConfig.put("sourceDataSourceId", "diag-opm-ds");
        sourceConfig.put("baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
        sourceConfig.put("requestPolicy", Map.of("allowHttp", true));
        sourceConfig.put("retryPolicy", Map.of("maxRetries", 0));
        sourceConfig.put("auth", Map.of(
            "provider", "jwtLogin",
            "loginUrl", "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=OPM_APP&biz_center=01&client_secret={{secrets.password}}&signature=" + loginSig,
            "loginMethod", "POST",
            "loginContentType", "application/x-www-form-urlencoded",
            "tokenPath", "data.access_token",
            "expiresInPath", "data.expires_in",
            "tokenPlacement", "header",
            "tokenHeaderName", "access_token"
        ));
        sourceConfig.put("secrets", Map.of("password", encryptedSecret));
        sourceConfig.put("defaultHeaders", Map.of(
            "Content-Type", "application/json;charset=UTF-8",
            "client_id", "OPM_APP",
            "repeat_check", "Y",
            "ucg_flag", "y"
        ));
        sourceConfig.put("resources", List.of(Map.of(
            "resourceId", "erp_budget",
            "path", "/nccloud/api/pim/bi/queryData",
            "method", "POST",
            "bodyTemplate", "{\"year\":\"2026\"}",
            "opmBodySignature", bizSig,
            "recordPath", "data.datas",
            "responsePolicy", Map.of(
                "successPath", "success",
                "successValue", true,
                "codePath", "code",
                "successCode", "1000000000",
                "totalPath", "data.total"
            )
        )));
        return new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of("sourceConfig", sourceConfig),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
            Map.of("engine", "api-http")
        );
    }

    private ApiHttpEngine engine() {
        ApiProperties props = new ApiProperties();
        props.setAllowHttp(true);
        return new ApiHttpEngine(duration -> {}, props, InetAddress::getAllByName, true);
    }

    private void startServer(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.start();
    }

    private static void write(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static ListAppender<ILoggingEvent> attach(Logger logger) {
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private static List<String> formattedMessages(ListAppender<ILoggingEvent> appender) {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private static void assertNoLeak(List<String> messages, List<String> forbiddenTokens) {
        String combined = String.join("\n", messages);
        for (String token : forbiddenTokens) {
            assertThat(combined).as("diagnostic log leaked sensitive value").doesNotContain(token);
        }
    }
}
