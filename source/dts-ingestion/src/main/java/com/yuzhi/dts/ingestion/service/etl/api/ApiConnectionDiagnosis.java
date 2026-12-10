package com.yuzhi.dts.ingestion.service.etl.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns one connection diagnosis run into a page-friendly result: configuration checks for a YonBIP OPM connection,
 * the login / business-call / validation steps read from the run's sanitized {@code event=api_*} lines, and a verdict
 * that follows the site troubleshooting manual. Never returns secrets, tokens, signatures or response content.
 */
public final class ApiConnectionDiagnosis {

    static final String OPM_TOKEN_PATH = "/nccloud/opm/accesstoken";
    private static final Pattern HEX64 = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Pattern EVENT_NAME = Pattern.compile("^event=(\\S+)");
    private static final Pattern SECRET_PLACEHOLDER = Pattern.compile("^\\{\\{(?:secrets|secretRefs)\\.([A-Za-z0-9_.-]+)}}$");
    private static final List<String> OPM_LOGIN_QUERY_KEYS = List.of("grant_type", "client_id", "biz_center", "client_secret", "signature");
    private static final List<String> OPM_HEADERS = List.of("client_id", "repeat_check", "ucg_flag", "Content-Type");
    private static final Map<String, Object> STANDARD_POLICY = orderedMap(
        "successPath", "success",
        "successValue", Boolean.TRUE,
        "codePath", "code",
        "successCode", "1000000000",
        "totalPath", "data.total"
    );

    private ApiConnectionDiagnosis() {}

    public static Map<String, Object> analyze(
        Map<String, Object> sourceConfig,
        Map<String, Object> resource,
        Map<String, Object> testResponse,
        List<String> runEvents
    ) {
        Map<String, Object> safeResource = resource == null ? Map.of() : resource;
        Map<String, Object> safeTest = testResponse == null ? Map.of() : testResponse;
        boolean opm = isYonbipOpm(sourceConfig, safeResource);
        List<Map<String, Object>> checks = sourceConfig == null ? List.of() : configChecks(sourceConfig, safeResource, opm);
        List<ParsedEvent> events = runEvents.stream().map(ParsedEvent::parse).filter(Objects::nonNull).toList();
        List<ParsedEvent> finalAttempt = eventsAfterLastRefreshRetry(events);
        ParsedEvent login = last(finalAttempt, "api_jwt_login_", "api_oauth2_token_");
        if (login == null) {
            login = last(events, "api_jwt_login_", "api_oauth2_token_");
        }
        ParsedEvent call = lastCall(finalAttempt);
        ParsedEvent validation = lastValidation(finalAttempt);
        if (call != null && "api_http_call_ok".equals(call.name())
            && validation != null
            && (validation.name().equals("api_response_validation_failed") || validation.name().equals("api_response_parse_failed"))) {
            validation = null;
        }
        ParsedEvent blocked = last(finalAttempt, "api_url_blocked", "api_target_resolve_failed", "api_tls_blocked");
        if (blocked == null) {
            blocked = last(events, "api_url_blocked", "api_target_resolve_failed", "api_tls_blocked");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("verdict", verdict(login, call, validation, blocked, safeTest, checks, opm));
        result.put("checks", checks);
        result.put("steps", steps(login, call, validation, blocked, safeTest));
        return result;
    }

    public static boolean isYonbipOpm(Map<String, Object> sourceConfig, Map<String, Object> resource) {
        if (sourceConfig != null) {
            Map<String, Object> auth = new LinkedHashMap<>(map(sourceConfig.get("auth")));
            map(auth.get("config")).forEach(auth::putIfAbsent);
            String loginUrl = text(auth.get("loginUrl"));
            if (!loginUrl.isEmpty() && loginUrl.split("\\?", 2)[0].endsWith(OPM_TOKEN_PATH)) {
                return true;
            }
        }
        if (resource != null) {
            String path = text(resource.get("path"));
            if (path.startsWith("/nccloud/")) {
                return true;
            }
        }
        return false;
    }

    /** Returns configuration checks without calling the remote API when the connection fails OPM eligibility rules. */
    public static Map<String, Object> configRejected(
        Map<String, Object> sourceConfig,
        Map<String, Object> resource,
        String reason
    ) {
        List<Map<String, Object>> checks = sourceConfig == null ? List.of() : configChecks(sourceConfig, resource == null ? Map.of() : resource, true);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("verdict", verdictOf(
            "CONFIG_NOT_OPM_CONNECTION",
            "error",
            "连接配置不符合用友 OPM 规范，未发起接口调用",
            "DTS 实施",
            "用友 OPM 只读 POST 诊断要求认证方式为 jwtLogin、登录方式为 POST、登录地址路径为 " + OPM_TOKEN_PATH
                + " 且与 API Base URL 同源。请先按下方标红的配置检查项修正连接配置。"
                + (text(reason).isEmpty() ? "" : "（原因：" + text(reason) + "）")
        ));
        result.put("checks", checks);
        result.put("steps", List.of());
        return result;
    }

    // ---------------------------------------------------------------- configuration checks

    private static List<Map<String, Object>> configChecks(Map<String, Object> sourceConfig, Map<String, Object> resource, boolean opm) {
        return opm ? opmConfigChecks(sourceConfig, resource) : genericConfigChecks(sourceConfig, resource);
    }

    private static List<Map<String, Object>> genericConfigChecks(Map<String, Object> sourceConfig, Map<String, Object> resource) {
        List<Map<String, Object>> checks = new ArrayList<>();
        String baseUrl = text(sourceConfig.get("baseUrl"));
        boolean httpBase = baseUrl.toLowerCase(java.util.Locale.ROOT).startsWith("http://");
        Map<String, Object> requestPolicy = map(sourceConfig.get("requestPolicy"));
        boolean allowHttp = Boolean.TRUE.equals(requestPolicy.get("allowHttp"))
            || "true".equalsIgnoreCase(text(requestPolicy.get("allowHttp")));
        if (baseUrl.isEmpty()) {
            checks.add(check("API 地址", "FAIL", "连接未配置 API Base URL"));
        } else if (httpBase && !allowHttp) {
            checks.add(check("API 地址", "WARN", baseUrl + " 使用明文 HTTP，连接未显式开启 allowHttp，运行时可能被拦截"));
        } else {
            checks.add(check("API 地址", "OK", baseUrl + (httpBase ? "（已开启允许 HTTP）" : "")));
        }

        String method = text(resource.get("method")).isEmpty() ? "GET" : text(resource.get("method")).toUpperCase(java.util.Locale.ROOT);
        String path = text(resource.get("path"));
        checks.add(check("接口路径", path.startsWith("/") ? "OK" : "FAIL",
            path.isEmpty() ? "任务未配置接口路径" : method + " " + path));

        Map<String, Object> auth = new LinkedHashMap<>(map(sourceConfig.get("auth")));
        map(auth.get("config")).forEach(auth::putIfAbsent);
        String provider = text(auth.getOrDefault("provider", sourceConfig.get("authProvider")));
        if (provider.isEmpty()) {
            provider = "none";
        }
        Map<String, Object> secrets = map(sourceConfig.get("secrets"));
        if ("none".equalsIgnoreCase(provider)) {
            checks.add(check("认证方式", "INFO", "无认证（none）"));
        } else if ("bearerToken".equalsIgnoreCase(provider)) {
            String ref = text(auth.get("tokenRef")).isEmpty() ? "token" : text(auth.get("tokenRef"));
            boolean ok = !text(secrets.get(ref)).isEmpty() || !text(secrets.get("token")).isEmpty();
            checks.add(check("认证方式", ok ? "OK" : "FAIL",
                ok ? "bearerToken，托管密钥已保存" : "bearerToken 缺少托管密钥（" + ref + "）"));
        } else if ("apiKey".equalsIgnoreCase(provider)) {
            String name = text(auth.get("name"));
            String ref = text(auth.get("valueRef")).isEmpty() ? "value" : text(auth.get("valueRef"));
            boolean ok = !name.isEmpty() && (!text(secrets.get(ref)).isEmpty() || !text(secrets.get("value")).isEmpty());
            checks.add(check("认证方式", ok ? "OK" : "FAIL",
                ok ? "apiKey（字段 " + name + "），托管密钥已保存" : "apiKey 配置不完整（缺少字段名或托管密钥）"));
        } else if ("basic".equalsIgnoreCase(provider)) {
            String username = text(auth.get("username"));
            String ref = text(auth.get("passwordRef")).isEmpty() ? "password" : text(auth.get("passwordRef"));
            boolean ok = !username.isEmpty() && (!text(secrets.get(ref)).isEmpty() || !text(secrets.get("password")).isEmpty());
            checks.add(check("认证方式", ok ? "OK" : "FAIL",
                ok ? "basic（用户 " + username + "），托管密码已保存" : "basic 认证缺少用户名或托管密码"));
        } else if ("oauth2ClientCredentials".equalsIgnoreCase(provider)) {
            String tokenUrl = text(auth.get("tokenUrl"));
            String clientId = text(auth.get("clientId"));
            String ref = text(auth.get("clientSecretRef")).isEmpty() ? "clientSecret" : text(auth.get("clientSecretRef"));
            boolean ok = !tokenUrl.isEmpty() && !clientId.isEmpty()
                && (!text(secrets.get(ref)).isEmpty() || !text(secrets.get("clientSecret")).isEmpty());
            checks.add(check("认证方式", ok ? "OK" : "FAIL",
                ok ? "oauth2ClientCredentials（令牌地址 " + tokenUrl.split("\\?", 2)[0] + "）" : "OAuth2 配置缺少 tokenUrl、clientId 或托管密钥"));
        } else if ("jwtLogin".equalsIgnoreCase(provider)) {
            String loginUrl = text(auth.get("loginUrl"));
            String tokenPath = text(auth.get("tokenPath"));
            boolean ok = !loginUrl.isEmpty() && !tokenPath.isEmpty();
            checks.add(check("认证方式", ok ? "OK" : "FAIL",
                ok ? "jwtLogin（登录地址 " + loginUrl.split("\\?", 2)[0] + "，令牌路径 " + tokenPath + "）" : "jwtLogin 缺少 loginUrl 或 tokenPath"));
        } else {
            checks.add(check("认证方式", "WARN", "当前为 " + provider));
        }

        if (!"GET".equalsIgnoreCase(method)) {
            Object bodyTemplate = resource.get("bodyTemplate");
            String body = bodyTemplate instanceof String value ? value : "";
            checks.add(check("请求体", "OK",
                "原文 " + body.getBytes(StandardCharsets.UTF_8).length + " 字节，指纹 req_body_sha8=" + sha8(body)));
        }

        String recordPath = text(resource.get("recordPath"));
        Map<String, Object> policy = map(resource.get("responsePolicy"));
        Map<String, Object> landing = map(resource.get("landing"));
        String writeMode = text(landing.get("writeMode")).isEmpty() ? "append_dedup" : text(landing.get("writeMode"));
        if ("replace_snapshot".equals(writeMode)) {
            boolean snapshotReady = !recordPath.isEmpty() && !text(policy.get("successPath")).isEmpty() && !text(policy.get("totalPath")).isEmpty();
            checks.add(check("响应与落地配置", snapshotReady ? "OK" : "WARN",
                snapshotReady
                    ? "全量快照替换（recordPath=" + recordPath + "，已配置成功标识和总数路径）"
                    : "全量快照替换建议完整配置 recordPath、successPath 和 totalPath"));
        } else {
            checks.add(check("响应与落地配置", "OK",
                "写入方式 " + writeMode + "，记录路径 " + (recordPath.isEmpty() ? "（根数组）" : recordPath)
                    + (policy.isEmpty() ? "，未配置响应校验策略" : "，已配置响应校验策略")));
        }
        return checks;
    }

    private static List<Map<String, Object>> opmConfigChecks(Map<String, Object> sourceConfig, Map<String, Object> resource) {
        List<Map<String, Object>> checks = new ArrayList<>();
        String method = text(resource.get("method")).isEmpty() ? "GET" : text(resource.get("method")).toUpperCase(java.util.Locale.ROOT);
        String path = text(resource.get("path"));
        if (!path.isEmpty()) {
            checks.add(check("接口路径", path.startsWith("/") ? "OK" : "FAIL", method + " " + path));
        }
        Map<String, Object> auth = new LinkedHashMap<>(map(sourceConfig.get("auth")));
        map(auth.get("config")).forEach(auth::putIfAbsent);
        String provider = text(auth.getOrDefault("provider", sourceConfig.get("authProvider")));
        checks.add(check("认证方式", "jwtLogin".equalsIgnoreCase(provider) ? "OK" : "FAIL",
            "jwtLogin".equalsIgnoreCase(provider) ? "jwtLogin（用友 OPM 取令牌）" : "当前为 " + (provider.isEmpty() ? "未配置" : provider) + "，用友 OPM 应为 jwtLogin"));

        String loginUrl = text(auth.get("loginUrl"));
        String[] loginParts = loginUrl.split("\\?", 2);
        String loginPath = loginParts[0];
        Map<String, String> query = queryParams(loginParts.length > 1 ? loginParts[1] : "");
        boolean opmPath = loginPath.endsWith(OPM_TOKEN_PATH);
        checks.add(check("登录地址", opmPath ? "OK" : "WARN",
            opmPath ? "路径为 " + OPM_TOKEN_PATH : "路径不是 " + OPM_TOKEN_PATH + "，请核对登录地址"));
        List<String> missingKeys = OPM_LOGIN_QUERY_KEYS.stream().filter(key -> text(query.get(key)).isEmpty()).toList();
        checks.add(check("登录参数", missingKeys.isEmpty() ? "OK" : "FAIL",
            missingKeys.isEmpty() ? "含 " + String.join("、", OPM_LOGIN_QUERY_KEYS) : "缺少或为空：" + String.join("、", missingKeys)));
        if (query.containsKey("signature")) {
            String loginSig = text(query.get("signature"));
            boolean ok = HEX64.matcher(loginSig).matches();
            checks.add(check("登录签名格式", ok ? "OK" : "FAIL", ok ? "64 位十六进制" : "为空或不是 64 位十六进制，请用 OPM 凭据工具重新生成"));
        }

        String secretValue = text(query.get("client_secret"));
        Matcher placeholder = SECRET_PLACEHOLDER.matcher(secretValue);
        Map<String, Object> secrets = map(sourceConfig.get("secrets"));
        if (placeholder.matches()) {
            String name = placeholder.group(1);
            boolean present = !text(secrets.get(name)).isEmpty();
            checks.add(check("托管密钥", present ? "OK" : "FAIL",
                present ? "client_secret 引用托管密钥 " + name + "，已保存" : "client_secret 引用托管密钥 " + name + "，但连接里没有保存该密钥"));
        } else if (secretValue.isEmpty()) {
            checks.add(check("托管密钥", "FAIL", "登录地址缺少 client_secret 值，建议配置为 {{secrets.password}} 并把密文保存为托管密钥"));
        } else {
            checks.add(check("托管密钥", "WARN", "client_secret 直接写在登录地址里，建议改为 {{secrets.password}} 并把密文保存为托管密钥"));
        }

        Map<String, Object> defaultHeaders = map(sourceConfig.get("defaultHeaders"));
        Map<String, Object> resourceHeaders = map(resource.get("headers"));
        Set<String> headerNames = new LinkedHashSet<>();
        defaultHeaders.keySet().forEach(headerNames::add);
        resourceHeaders.keySet().forEach(headerNames::add);
        List<String> missingHeaders = OPM_HEADERS.stream().filter(name -> !containsIgnoreCase(headerNames, name)).toList();
        checks.add(check("默认请求头", missingHeaders.isEmpty() ? "OK" : "WARN",
            missingHeaders.isEmpty() ? "含 " + String.join("、", OPM_HEADERS) : "缺少 " + String.join("、", missingHeaders)));
        String headerClientId = headerValue(defaultHeaders, "client_id");
        if (!headerClientId.isEmpty() && query.containsKey("client_id") && !headerClientId.equals(query.get("client_id"))) {
            checks.add(check("client_id 一致性", "FAIL", "默认请求头的 client_id 与登录地址里的 client_id 不一致"));
        }

        String sigSource = predictedSigSource(defaultHeaders, resourceHeaders, resource);
        String signature = switch (sigSource) {
            case "opm_body_signature" -> text(resource.get("opmBodySignature"));
            case "resource_headers" -> headerValue(resourceHeaders, "signature");
            case "default_headers" -> headerValue(defaultHeaders, "signature");
            default -> "";
        };
        checks.add(check("业务签名", sigSource.equals("none") ? "FAIL" : HEX64.matcher(signature).matches() ? "OK" : "FAIL",
            sigSource.equals("none") ? "没有配置 signature 请求头，用友验签一定失败"
                : "来源 " + sigSourceLabel(sigSource) + (HEX64.matcher(signature).matches() ? "，64 位十六进制" : "，格式不是 64 位十六进制")));

        Object bodyTemplate = resource.get("bodyTemplate");
        String body = bodyTemplate instanceof String value ? value : "";
        if ("POST".equalsIgnoreCase(method)) {
            String fingerprint = sha8(body);
            boolean standardBody = "{}".equals(body);
            boolean warn = !standardBody && !"opm_body_signature".equals(sigSource);
            checks.add(check("请求体", warn ? "WARN" : "OK",
                "原文 " + body.getBytes(StandardCharsets.UTF_8).length + " 字节，指纹 req_body_sha8=" + fingerprint
                    + (warn ? "；请求体不是 {}，" + sigSourceLabel(sigSource) + "里的签名必须按这份请求体重算" : "")));
        }

        String tokenHeader = text(auth.get("tokenHeaderName"));
        boolean tokenOk = "header".equalsIgnoreCase(text(auth.get("tokenPlacement"))) && "access_token".equals(tokenHeader);
        checks.add(check("令牌放置", tokenOk ? "OK" : "WARN",
            tokenOk ? "请求头 access_token" : "用友 OPM 要求令牌放在请求头 access_token，当前为 "
                + (text(auth.get("tokenPlacement")).isEmpty() ? "未配置" : text(auth.get("tokenPlacement"))) + (tokenHeader.isEmpty() ? "" : " / " + tokenHeader)));

        Map<String, Object> policy = map(resource.get("responsePolicy"));
        List<String> diffs = new ArrayList<>();
        STANDARD_POLICY.forEach((key, expected) -> {
            Object actual = policy.get(key);
            if (actual == null || !String.valueOf(expected).equals(String.valueOf(actual).trim())) {
                diffs.add(key + "=" + (actual == null ? "未配置" : actual));
            }
        });
        if (policy.get("successValue") instanceof String) {
            diffs.add("successValue 是字符串（应为布尔值 true）");
        }
        if (!"data.datas".equals(text(resource.get("recordPath")))) {
            diffs.add("recordPath=" + (text(resource.get("recordPath")).isEmpty() ? "未配置" : text(resource.get("recordPath"))));
        }
        checks.add(check("响应校验配置", diffs.isEmpty() ? "OK" : "WARN",
            diffs.isEmpty() ? "标准写法（success=true、code=1000000000、data.total、data.datas）"
                : "与用友 OPM 标准写法不同：" + String.join("；", diffs) + "。非标准写法时报错不带 success/code 后缀"));
        return checks;
    }

    private static String predictedSigSource(Map<String, Object> defaultHeaders, Map<String, Object> resourceHeaders, Map<String, Object> resource) {
        if (resource.get("opmBodySignature") != null) {
            return "opm_body_signature";
        }
        if (!headerValue(resourceHeaders, "signature").isEmpty()) {
            return "resource_headers";
        }
        return headerValue(defaultHeaders, "signature").isEmpty() ? "none" : "default_headers";
    }

    static String sigSourceLabel(String source) {
        return switch (source) {
            case "opm_body_signature" -> "任务里的用友 OPM 业务签名";
            case "resource_headers" -> "资源请求头";
            case "default_headers" -> "连接的默认请求头";
            default -> "未配置";
        };
    }

    // ---------------------------------------------------------------- steps

    private static List<Map<String, Object>> steps(
        ParsedEvent login,
        ParsedEvent call,
        ParsedEvent validation,
        ParsedEvent blocked,
        Map<String, Object> testResponse
    ) {
        List<Map<String, Object>> steps = new ArrayList<>();
        if (blocked != null) {
            steps.add(step("地址检查", "FAIL", blocked, "endpoint", "host", "reason", "error_code"));
        }
        if (login != null) {
            boolean loginOk = login.name().equals("api_jwt_login_ok") || login.name().equals("api_oauth2_token_ok");
            Map<String, Object> loginStep = step("取令牌", loginOk ? "OK" : "FAIL", login,
                "status", "elapsed_ms", "auth_len", "ttl_sec", "expires_in_type", "expires_in_raw", "server", "content_type",
                "trace_id", "error_type", "envelope", "response_summary", "body_summary");
            @SuppressWarnings("unchecked")
            Map<String, Object> loginFields = (Map<String, Object>) loginStep.get("fields");
            if (!loginFields.containsKey("auth_len")) {
                putIfPresent(loginFields, "auth_len", login.field("token_len"));
            }
            putIfInformative(loginFields, "via", login.field("via"));
            putIfInformative(loginFields, "content_encoding", login.field("content_encoding"));
            putIfInformative(loginFields, "content_length", login.field("content_length"));
            steps.add(loginStep);
        } else if (call != null && "CACHE".equals(authSourceField(call))) {
            // Use auth_source rather than token_source so the platform response sanitizer does not drop this non-secret flag.
            steps.add(orderedMap("name", "取令牌", "status", "INFO", "event", "-", "fields", orderedMap("auth_source", "CACHE"),
                "note", "本次使用缓存的令牌，没有重新登录"));
        }
        if (call != null) {
            Map<String, Object> callStep = step("业务调用", call.name().equals("api_http_call_ok") ? "OK" : "FAIL", call,
                "status", "elapsed_ms", "sent_headers", "has_opm_sig", "sig_source", "req_body_sha8", "req_content_type",
                "req_body_bytes", "resp_bytes", "records", "declared_total", "location_target", "follow_redirects",
                "server", "content_type", "trace_id", "error_type", "error_code", "retryable_auth_failure", "response_summary");
            @SuppressWarnings("unchecked")
            Map<String, Object> fields = (Map<String, Object>) callStep.get("fields");
            putIfPresent(fields, "auth_source", authSourceField(call));
            putIfInformative(fields, "via", call.field("via"));
            putIfInformative(fields, "content_encoding", call.field("content_encoding"));
            putIfInformative(fields, "content_length", call.field("content_length"));
            steps.add(callStep);
        }
        if (validation != null) {
            Map<String, Object> validationStep = step("响应校验", "FAIL", validation,
                "check", "path", "expected_type", "expected_val", "actual_type", "actual_val", "auth_expired_hint",
                "reason", "record_path", "total_path", "actual_rows", "declared_total", "body_summary", "envelope");
            @SuppressWarnings("unchecked")
            Map<String, Object> valFields = (Map<String, Object>) validationStep.get("fields");
            if (!valFields.containsKey("auth_expired_hint")) {
                putIfPresent(valFields, "auth_expired_hint", validation.field("token_expired_hint"));
            }
            String envelope = text(validation.field("envelope"));
            putIfInformative(valFields, "code", envelopeField(envelope, "code"));
            putIfInformative(valFields, "msg_hint", envelopeField(envelope, "msg_hint"));
            putIfInformative(valFields, "msg_clues", envelopeField(envelope, "msg_clues"));
            steps.add(validationStep);
        } else if (call != null && call.name().equals("api_http_call_ok")) {
            if ("snapshot_incomplete".equals(text(testResponse.get("previewStatus")))) {
                Map<String, Object> fields = new LinkedHashMap<>();
                if (testResponse.get("sampleCount") != null) {
                    fields.put("sample_count", String.valueOf(testResponse.get("sampleCount")));
                }
                String note = text(testResponse.get("message"));
                steps.add(orderedMap("name", "响应校验", "status", "WARN", "event", "-", "fields", fields,
                    "note", note.isEmpty() ? "快照完整性检查未通过" : note));
            } else {
                steps.add(orderedMap("name", "响应校验", "status", "OK", "event", "-", "fields", Map.of(),
                    "note", "成功标识、业务状态码、总数和记录路径均通过"));
            }
        }
        return steps;
    }

    private static Map<String, Object> step(String name, String status, ParsedEvent event, String... keys) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String key : keys) {
            String value = event.field(key);
            if (value != null) {
                fields.put(key, value);
            }
        }
        return orderedMap("name", name, "status", status, "event", event.name(), "fields", fields);
    }

    // ---------------------------------------------------------------- verdict

    private static Map<String, Object> verdict(
        ParsedEvent login,
        ParsedEvent call,
        ParsedEvent validation,
        ParsedEvent blocked,
        Map<String, Object> testResponse,
        List<Map<String, Object>> checks,
        boolean opm
    ) {
        String upstreamOwner = opm ? "用友 ERP / DTS 实施" : "目标接口方 / DTS 实施";
        String gatewayOwner = opm ? "用友 ERP / 现场代理" : "目标接口方 / 现场代理";
        boolean configFailed = checks.stream().anyMatch(check -> "FAIL".equals(check.get("status")));
        String configNote = configFailed ? " 另外，配置检查里有标红项，请先修正。" : "";
        if (blocked != null) {
            return verdictOf("URL_BLOCKED", "error", "DTS 不允许访问该地址", "DTS 实施",
                "核对 API 的协议、主机和端口；访问内网时使用托管连接的同源地址，并确认现场目标名单已登记该主机和端口。" + configNote);
        }
        ParsedEvent ioError = login != null && (login.name().equals("api_jwt_login_io_error") || login.name().equals("api_oauth2_token_io_error")) ? login
            : call != null && call.name().equals("api_http_call_io_error") ? call : null;
        if (ioError != null) {
            return networkVerdict(text(ioError.field("error_type")), ioError == login ? "取令牌" : "业务调用", opm);
        }
        if (login != null && (login.name().equals("api_jwt_login_http_error") || login.name().equals("api_oauth2_token_http_error"))) {
            String loginStatus = text(login.field("status"));
            String redirectHint = loginStatus.startsWith("3")
                ? " 返回 3xx 说明登录地址发生了重定向（例如 http 跳 https），DTS 不会跟随重定向，请把连接 Base URL 或登录地址改为最终地址。"
                : "";
            String advice = opm
                ? "用友登录接口拒绝了请求。核对登录地址里的 client_id、biz_center、登录签名和托管密钥是否是现场这套用友的；签名可用 OPM 凭据工具重算。"
                : "令牌接口拒绝了请求。核对连接的登录/令牌地址、客户端凭据和托管密钥是否正确。";
            return verdictOf("LOGIN_HTTP_ERROR", "error", "取令牌返回 HTTP " + loginStatus, upstreamOwner,
                advice + redirectHint + configNote);
        }
        if (login != null && (login.name().equals("api_jwt_login_missing_token") || login.name().equals("api_jwt_login_parse_error")
            || login.name().equals("api_oauth2_token_missing_token") || login.name().equals("api_oauth2_token_parse_error"))) {
            String advice = opm
                ? "登录接口返回了内容但取不到令牌。查看“取令牌”步骤的返回结构：若 success=false 或带签名/鉴权提示，按提示核对凭据；若结构不同，核对令牌路径 data.access_token。"
                : "令牌接口返回了内容但未提取到访问令牌。查看“取令牌”步骤的返回结构，核对凭据或连接中的令牌字段路径配置。";
            return verdictOf("LOGIN_NO_TOKEN", "error", "取令牌没有拿到 access_token", upstreamOwner, advice + configNote);
        }
        if (call != null && call.name().equals("api_http_call_redirect")) {
            String status = text(call.field("status"));
            String target = text(call.field("location_target"));
            String targetHint = target.isEmpty() || "-".equals(target) ? "" : "（目标地址：" + target + "）";
            return verdictOf("DIAG_REDIRECT_NOT_ALLOWED", "error", "业务接口返回重定向 HTTP " + status, "DTS 实施 / 现场代理",
                "DTS 为防止令牌泄露不跟随重定向。把连接的 API Base URL 改成重定向指向的最终地址" + targetHint + "（例如 http 改 https）。");
        }
        if (call != null && call.name().equals("api_http_call_http_error")) {
            String status = text(call.field("status"));
            if (status.startsWith("3")) {
                return verdictOf("DIAG_REDIRECT_NOT_ALLOWED", "error", "业务接口返回重定向 HTTP " + status, "DTS 实施 / 现场代理",
                    "DTS 为防止令牌泄露不跟随重定向。把连接的 API Base URL 改成重定向指向的最终地址（例如 http 改 https）。");
            }
            if (status.equals("401") || status.equals("403")) {
                String advice = opm
                    ? "令牌或请求头没有被认可。确认前置 Nginx 配置了 underscores_in_headers on（否则 access_token、client_id 等带下划线的请求头会被丢弃），并请用友核对 client_id 的接口授权。"
                    : "目标接口拒绝了当前认证凭据或权限不足。核对连接中的认证方式、托管密钥和接口授权；若使用带下划线的自定义请求头，请确认前置 Nginx 已配置 underscores_in_headers on。";
                return verdictOf("BUSINESS_AUTH_REJECTED", "error", "业务接口拒绝访问 HTTP " + status, gatewayOwner, advice + configNote);
            }
            return verdictOf("BUSINESS_HTTP_ERROR", "error", "业务接口返回 HTTP " + status, gatewayOwner,
                "404 多为接口路径或网关路由不对；5xx 为目标系统或网关内部错误，可把 trace_id 和诊断时间交给接口提供方查网关日志。");
        }
        if ("API_RUNTIME_REDIRECT".equals(text(testResponse.get("errorCode")))) {
            return verdictOf("DIAG_REDIRECT_NOT_ALLOWED", "error", "业务接口返回重定向", "DTS 实施 / 现场代理",
                "DTS 为防止令牌泄露不跟随重定向。把连接的 API Base URL 改成重定向指向的最终地址（例如 http 改 https）。");
        }
        if (validation != null) {
            Map<String, Object> verdict = validationVerdict(validation, call, testResponse, opm);
            if (verdict != null) {
                return verdict;
            }
        }
        String previewStatus = text(testResponse.get("previewStatus"));
        if ("snapshot_incomplete".equals(previewStatus)) {
            String message = text(testResponse.get("message"));
            if (message.contains("空快照") || (Integer.valueOf(0).equals(testResponse.get("sampleCount")) && message.contains("禁止"))) {
                return verdictOf("DIAG_EMPTY_SNAPSHOT", "warning", "接口返回 0 条记录（当前任务禁止空快照覆盖）", upstreamOwner,
                    message + " 接口连通和格式校验本身已通过；若该接口当前确实无数据且业务允许空覆盖，可在任务里开启“允许空快照”，否则请核对查询条件和源端数据。");
            }
            if (message.contains("JSON 对象")) {
                return verdictOf("DIAG_RECORD_NOT_OBJECT", "error", "记录数组中的元素不是 JSON 对象", upstreamOwner,
                    message + " 请核对任务中记录路径指向的元素结构。");
            }
            return verdictOf("DIAG_SNAPSHOT_COUNT_MISMATCH", "warning", "快照完整性检查未通过", upstreamOwner,
                message + " 全量快照要求单页一次返回全部记录，且声明总数等于实际记录数。");
        }
        if ("timeout".equals(previewStatus)) {
            return networkVerdict("SocketTimeoutException", "业务调用", opm);
        }
        if ("response_limit".equals(previewStatus)) {
            return verdictOf("RESPONSE_TOO_LARGE", "warning", "响应超过预览容量", "—",
                "接口已返回数据，但超过预览上限（1 MiB），未验证完整样本。连通性本身没有问题，可直接运行采集任务验证。");
        }
        if (Boolean.TRUE.equals(testResponse.get("connected")) && call != null && call.name().equals("api_http_call_ok")) {
            return verdictOf("PASS_ALL_CHECKS", "success", "接口连通，响应校验全部通过", "—",
                "鉴权、业务调用和响应校验均已通过。若正式执行仍异常，请结合运行历史和目标表结构进一步排查。");
        }
        String errorCode = text(testResponse.get("errorCode"));
        return verdictOf("UNKNOWN", "error", "未能归类的失败" + (errorCode.isEmpty() ? "" : "（" + errorCode + "）"), "DTS 研发",
            text(testResponse.get("message")) + " 请下载诊断报告和 API 日志发回研发。" + configNote);
    }

    private static Map<String, Object> validationVerdict(ParsedEvent validation, ParsedEvent call, Map<String, Object> testResponse, boolean opm) {
        String upstreamOwner = opm ? "用友 ERP / DTS 实施" : "目标接口方 / DTS 实施";
        String gatewayOwner = opm ? "现场代理 / 用友 ERP" : "现场代理 / 目标接口方";
        String name = validation.name();
        String envelope = text(validation.field("envelope"));
        String hint = envelopeField(envelope, "msg_hint");
        boolean html = text(validation.field("body_summary")).startsWith("HTML_DOCUMENT")
            || (call != null && text(call.field("content_type")).toLowerCase(java.util.Locale.ROOT).contains("text/html"));
        if (name.equals("api_response_validation_failed")) {
            if ("codePath".equals(validation.field("check"))) {
                String advice = opm
                    ? "与用友确认该环境的正式成功码；若与 1000000000 不同，修改任务里的「业务成功状态码」。"
                    : "核对目标接口的正式业务成功码，并与任务里的「业务成功状态码」保持一致。";
                return verdictOf("DIAG_CODE_MISMATCH", "error", "success 通过，但业务状态码与配置不符（code=" + text(validation.field("actual_val")) + "）",
                    upstreamOwner, advice + hintAdvice(hint, opm));
            }
            String actualType = text(validation.field("actual_type"));
            if (envelope.startsWith("root=STRING") || envelope.contains("suspected_encrypted=true")) {
                return verdictOf("DIAG_ENCRYPTED_OR_STRING_RESPONSE", "error", "响应疑似被加密", opm ? "用友 ERP" : "目标接口方",
                    opm
                        ? "用友 OPM 开放平台把该应用的安全等级设为了 L1/L2（响应加密），DTS 只支持 L0 明文。请用友把该应用改为 L0。"
                        : "响应正文疑似密文或纯字符串，DTS 仅支持明文 JSON 响应。请确认接口未开启响应体加密。");
            }
            if (actualType.equals("MISSING")) {
                String codeVal = envelopeField(envelope, "code");
                String codeSuffix = isInformativeCode(codeVal) ? "（code=" + codeVal + "）" : "";
                return verdictOf("DIAG_MISSING_TOP_LEVEL_SUCCESS", "error",
                    (opm ? "响应顶层没有 success 字段（不是用友标准返回格式）" : "响应中缺少配置的成功标识字段") + codeSuffix,
                    gatewayOwner,
                    (opm ? "返回内容多半来自网关或代理。" : "返回内容可能来自网关/代理，或任务中的「成功标识路径」配置不匹配。")
                        + (hint.isEmpty() ? "" : "报错文字归类为 " + hint + "：") + hintAdvice(hint, opm)
                        + nginxHeaderProxyNote(call, hint, opm)
                        + " 同时查看“业务调用”步骤的 server、content_type 和 trace_id。");
            }
            if (actualType.startsWith("STRING") && text(validation.field("actual_val")).equals("\"true\"")) {
                return verdictOf("DIAG_SUCCESS_IS_STRING_TRUE", "error", "success 是字符串 \"true\"，不是布尔值", opm ? "用友 ERP" : "目标接口方 / DTS 实施",
                    opm
                        ? "请用友按接口文档（APIReturnEntity.boolean success）返回布尔值 true。"
                        : "接口返回的是字符串 \"true\"，而任务校验配置期望布尔值 true，请统一响应类型或调整任务的「成功标识值」。");
            }
            String codeVal = envelopeField(envelope, "code");
            String cluesVal = envelopeField(envelope, "msg_clues");
            boolean hasErrorStack = "true".equals(envelopeField(envelope, "has_error_stack"));
            StringBuilder title = new StringBuilder(opm ? "用友明确返回业务失败" : "接口返回业务失败")
                .append("（success=").append(text(validation.field("actual_val")));
            if (isInformativeCode(codeVal)) {
                title.append("，code=").append(codeVal);
            }
            if (isInformativeHint(hint)) {
                title.append("，").append(hint);
            }
            title.append("）");
            StringBuilder advice = new StringBuilder();
            if (!hint.isEmpty()) {
                advice.append("报错文字归类为 ").append(hint);
                if (!cluesVal.isEmpty()) {
                    advice.append("（命中线索 ").append(cluesVal).append("）");
                }
                advice.append("：");
            }
            advice.append(hintAdvice(hint, opm));
            if (isInformativeCode(codeVal) && !isInformativeHint(hint)) {
                advice.append(" 返回业务码 code=").append(codeVal).append("，可按此码与接口提供方对照错误定义。");
            }
            if (hasErrorStack) {
                advice.append(" 响应含 errorStack，说明源端服务端抛出了内部异常，请按本次诊断时间请接口方查后台日志。");
            }
            advice.append(nginxHeaderProxyNote(call, hint, opm));
            return verdictOf("DIAG_SUCCESS_FALSE_BIZ_ERROR", "error", title.toString(), upstreamOwner, advice.toString());
        }
        String reason = text(validation.field("reason"));
        if (name.equals("api_snapshot_incomplete")) {
            return verdictOf("DIAG_SNAPSHOT_COUNT_MISMATCH", "error", "记录数与声明总数不一致（" + text(validation.field("actual_rows")) + " / "
                + text(validation.field("declared_total")) + "）", upstreamOwner,
                "源端可能分页只返回了第一页，或 total 口径不同。全量快照要求一次返回全部记录。");
        }
        if (reason.equals("invalid_total")) {
            return verdictOf("DIAG_TOTAL_INVALID", "error", "声明总数字段缺失或不是非负整数", upstreamOwner,
                "对照“响应校验”步骤里的返回结构确认「记录总数路径」配置，或请接口方按规范返回非负整数。");
        }
        if (reason.equals("record_path_not_array")) {
            String recPath = text(validation.field("record_path"));
            return verdictOf("DIAG_RECORD_PATH_NOT_ARRAY", "error",
                "记录路径 " + (recPath.isEmpty() ? "recordPath" : recPath) + " 缺失或不是数组", "DTS 实施",
                "对照返回结构里的数组位置修正任务的「记录路径」。");
        }
        if (reason.equals("invalid_json") || reason.equals("root_not_object") || reason.equals("trailing_tokens")) {
            if (text(validation.field("body_summary")).startsWith("SUSPECTED_CIPHERTEXT")) {
                return verdictOf("DIAG_ENCRYPTED_OR_STRING_RESPONSE", "error", "响应疑似被加密", opm ? "用友 ERP" : "目标接口方",
                    opm
                        ? "用友 OPM 开放平台把该应用的安全等级设为了 L1/L2（响应加密），DTS 只支持 L0 明文。请用友把该应用改为 L0。"
                        : "响应正文疑似密文，DTS 仅支持明文 JSON 响应。请确认接口未开启响应体加密。");
            }
            return html
                ? verdictOf("DIAG_NON_JSON_HTML", "error", "HTTP 200 但返回的是网页", gatewayOwner,
                    "通常是网关或单点登录拦截页，或接口路径不对。核对 API Base URL、接口路径和反向代理路由。")
                : verdictOf("DIAG_NON_JSON", "error", "返回内容不是 JSON 对象", gatewayOwner,
                    "查看“业务调用”步骤的 content_type 和 server，确认请求到达的是目标业务接口而不是其他服务。");
        }
        return null;
    }

    private static String hintAdvice(String hint, boolean opm) {
        return switch (hint) {
            case "MISSING_AUTH_HEADER" -> opm
                ? "关键鉴权请求头缺失（如 access_token / client_id / signature）。请优先确认前置 Nginx 已配置 underscores_in_headers on;，同时核对连接的默认请求头和令牌放置头名。"
                : "关键鉴权请求头缺失。请核对连接中的默认请求头与令牌放置头名，并确认前置代理未丢弃带下划线的请求头。";
            case "SIGNATURE_ERROR" -> opm
                ? "签名校验失败。对照“业务调用”步骤的签名来源和 req_body_sha8，用 OPM 凭据工具按实际请求体重算签名；公钥必须是单行、不含 PEM 头尾。"
                : "签名校验失败。对照“业务调用”步骤的签名来源和 req_body_sha8 核对签名算法与请求体原文。";
            case "USER_CONTEXT_ERROR" -> opm
                ? "缺少或无效的用友用户上下文。client_credentials 模式下请用友确认 OPM 第三方应用已绑定默认 NCC 用户，或核对该接口是否要求特定用户/组织权限。"
                : "目标接口缺少有效的用户上下文，请核对认证账号及应用绑定用户配置。";
            case "APP_OR_CLIENT_DISABLED" -> opm
                ? "第三方应用状态异常（不存在、未启用或已停用）。请用友在 OPM 开放平台核对 client_id 应用状态。"
                : "应用或客户端状态异常，请向接口提供方确认应用已启用。";
            case "ENDPOINT_OR_API_NOT_FOUND" -> opm
                ? "目标接口未注册、未发布或路径不对。请核对任务中的接口路径与用友 OPM 开放平台已发布接口是否一致，并确认接口已启用。"
                : "目标接口路径不存在或未启用，请核对任务中的接口路径及网关路由配置。";
            case "AUTH_OR_PERMISSION_ERROR" -> opm
                ? "鉴权或授权失败。请用友核对该 client_id 的接口授权和账套；同时确认前置 Nginx 配置了 underscores_in_headers on。"
                : "鉴权或授权失败。请核对接口访问授权、认证凭据和请求头透传配置。";
            case "TOKEN_EXPIRED_OR_INVALID" -> "令牌无效。勾选“重新登录”再诊断一次；仍失败时确认网关没有丢弃令牌请求头（underscores_in_headers on）。";
            case "BIZ_CENTER_OR_ORG_ERROR" -> "账套或组织不对。核对登录地址里的 biz_center 与接口提供方一致。";
            case "REPEAT_CHECK_ERROR" -> "触发了防重校验。稍等片刻再试，或确认 repeat_check 请求头的使用方式（必要时临时去掉 repeat_check 验证）。";
            case "EMPTY_OR_NO_DATA" -> "接口以业务失败（success=false）表达无数据。规范约定无数据时应返回 success=true 且记录数组为空 []，请与接口方核对查询条件与空结果口径。";
            case "PARAM_OR_BODY_ERROR" -> opm
                ? "请求参数或请求体有误。核对接口路径和请求体（首期为严格的 {}；若该接口要求传业务查询参数，需填好请求体并用 OPM 工具重算任务业务签名）。"
                : "请求参数或请求体有误。核对任务中的接口路径、查询参数和请求体内容。";
            case "RATE_LIMIT_OR_BUSY" -> "源端接口限流或繁忙，稍后再试。";
            case "TIMEOUT_OR_UPSTREAM" -> "网关或上游超时，请联系接口提供方检查网关和后端服务。";
            case "SYSTEM_INTERNAL_ERROR" -> "目标接口侧内部错误，把 trace_id 和诊断时间交给接口提供方排查。";
            case "DECRYPT_OR_ENCRYPT_ERROR" -> opm
                ? "加解密或安全等级不匹配，请用友核对该应用安全等级是否为 L0 明文。"
                : "加解密错误，请确认接口未开启响应/请求加密。";
            default -> "报错文字不在已知类别里，请结合“响应校验”步骤的返回结构核对，或把 trace_id 和诊断时间交给接口提供方查网关日志；必要时由有权限的运维人员在服务端运行排查脚本或抓包核对。";
        };
    }

    private static String nginxHeaderProxyNote(ParsedEvent call, String hint, boolean opm) {
        if (!opm || call == null) {
            return "";
        }
        String server = text(call.field("server"));
        if (!server.toLowerCase(java.util.Locale.ROOT).contains("nginx")) {
            return "";
        }
        if ("MISSING_AUTH_HEADER".equals(hint) || "AUTH_OR_PERMISSION_ERROR".equals(hint)
            || "TOKEN_EXPIRED_OR_INVALID".equals(hint) || "UNKNOWN".equals(hint) || hint.isEmpty()) {
            return " 检测到前置代理 server=" + server + "，请确认已配置 underscores_in_headers on;（否则 access_token、client_id、repeat_check、ucg_flag 会被静默丢弃）。";
        }
        return "";
    }

    private static boolean isInformativeCode(String codeVal) {
        return !codeVal.isEmpty() && !"-".equals(codeVal) && !"<blank>".equals(codeVal);
    }

    private static boolean isInformativeHint(String hint) {
        return !hint.isEmpty() && !"UNKNOWN".equals(hint) && !"BLANK".equals(hint);
    }

    private static String authSourceField(ParsedEvent event) {
        if (event == null) {
            return null;
        }
        String value = event.field("auth_source");
        return value != null ? value : event.field("token_source");
    }

    private static void putIfPresent(Map<String, Object> target, String key, String value) {
        if (value != null && !value.isBlank()) {
            target.put(key, value);
        }
    }

    private static void putIfInformative(Map<String, Object> target, String key, String value) {
        if (value != null && !value.isBlank() && !"-".equals(value.trim())) {
            target.put(key, value.trim());
        }
    }

    private static Map<String, Object> networkVerdict(String errorType, String stage, boolean opm) {
        String targetName = opm ? "用友" : "目标接口";
        String owner = opm ? "现场网络 / 用友 ERP" : "现场网络 / 目标接口方";
        if (errorType.contains("UnknownHost")) {
            return verdictOf("NETWORK_DNS_FAILED", "error", stage + "时域名解析失败", "现场网络",
                "dts-ingestion 容器解析不了" + targetName + "地址的域名。改用 IP，或在容器的 DNS / hosts 里配置该域名。");
        }
        if (errorType.contains("Timeout")) {
            return verdictOf("NETWORK_TIMEOUT", "error", stage + "超时", owner,
                "容器到" + targetName + "地址的网络不通或对方响应过慢。确认防火墙放通了 dts-ingestion 所在主机到目标 IP 和端口的访问。");
        }
        if (errorType.contains("SSL") || errorType.contains("Certificate")) {
            return verdictOf("TLS_ERROR", "error", stage + "时 HTTPS 证书校验失败", "现场网络 / DTS 实施",
                "私网 HTTPS 需要在连接里配置受信的 CA 证书；或改用对方提供的 http 地址。");
        }
        return verdictOf("NETWORK_UNREACHABLE", "error", stage + "时连接不上" + targetName + "地址（" + (errorType.isEmpty() ? "网络错误" : errorType) + "）", "现场网络",
            "dts-ingestion 容器连不上" + targetName + "的 IP 和端口。核对 API Base URL 的地址和端口，确认防火墙已放通、目标服务已启动。");
    }

    private static Map<String, Object> verdictOf(String code, String level, String title, String owner, String advice) {
        return orderedMap("code", code, "level", level, "title", title, "owner", owner, "advice", advice.trim());
    }

    // ---------------------------------------------------------------- event parsing

    private record ParsedEvent(String name, String message) {
        static ParsedEvent parse(String message) {
            Matcher matcher = EVENT_NAME.matcher(message == null ? "" : message);
            return matcher.find() ? new ParsedEvent(matcher.group(1), message) : null;
        }

        /**
         * Parses key=value tokens from sanitized diagnostic lines, preserving values that contain spaces
         * (bracketed lists, quoted dates, angle-bracket placeholders, parenthesized summaries, and header
         * values such as {@code application/json; charset=utf-8} or multi-word server headers).
         */
        String field(String key) {
            if (key.equals("envelope") || key.equals("response_summary")) {
                int index = message.indexOf(" " + key + "=");
                return index < 0 ? null : message.substring(index + key.length() + 2).trim();
            }
            String prefix = stripTrailingSummary(message);
            Matcher matcher = Pattern.compile(
                "(?:^|\\s)" + Pattern.quote(key)
                    + "=(\\[[^\\]]*]|\"[^\"]*\"|<[^>]*>|[A-Za-z0-9_.$]+\\([^)]*\\)|.+?(?=(?<!;)\\s+[a-z][a-z0-9_]*=|$))"
            ).matcher(prefix);
            return matcher.find() ? matcher.group(1).trim() : null;
        }

        private static String stripTrailingSummary(String text) {
            int cut = text.length();
            for (String marker : List.of(" envelope=", " response_summary=")) {
                int idx = text.indexOf(marker);
                if (idx >= 0 && idx < cut) {
                    cut = idx;
                }
            }
            return text.substring(0, cut);
        }
    }

    private static String envelopeField(String envelope, String key) {
        Matcher matcher = Pattern.compile("(?:^|\\s)" + Pattern.quote(key) + "=(\\[[^\\]]*]|\\S+)").matcher(envelope);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static List<ParsedEvent> eventsAfterLastRefreshRetry(List<ParsedEvent> events) {
        int lastRetryIndex = -1;
        for (int i = 0; i < events.size(); i++) {
            if ("api_jwt_token_refresh_retry".equals(events.get(i).name())) {
                lastRetryIndex = i;
            }
        }
        return lastRetryIndex >= 0 ? events.subList(lastRetryIndex + 1, events.size()) : events;
    }

    private static ParsedEvent last(List<ParsedEvent> events, String... prefixes) {
        ParsedEvent found = null;
        for (ParsedEvent event : events) {
            for (String prefix : prefixes) {
                if (event.name().startsWith(prefix)) {
                    found = event;
                }
            }
        }
        return found;
    }

    private static ParsedEvent lastCall(List<ParsedEvent> events) {
        return last(events, "api_http_call_");
    }

    private static ParsedEvent lastValidation(List<ParsedEvent> events) {
        return last(events, "api_response_validation_failed", "api_response_parse_failed", "api_snapshot_parse_failed", "api_snapshot_incomplete");
    }

    // ---------------------------------------------------------------- helpers

    public static String sha8(String body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8))).substring(0, 8);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static Map<String, String> queryParams(String query) {
        Map<String, String> params = new LinkedHashMap<>();
        for (String part : query.split("&")) {
            if (part.isBlank()) {
                continue;
            }
            int eq = part.indexOf('=');
            params.put(eq < 0 ? part : part.substring(0, eq), eq < 0 ? "" : part.substring(eq + 1));
        }
        return params;
    }

    private static boolean containsIgnoreCase(Set<String> names, String name) {
        return names.stream().anyMatch(name::equalsIgnoreCase);
    }

    private static String headerValue(Map<String, Object> headers, String name) {
        return headers.entrySet().stream()
            .filter(entry -> name.equalsIgnoreCase(entry.getKey()))
            .map(entry -> text(entry.getValue()))
            .findFirst()
            .orElse("");
    }

    private static Map<String, Object> check(String item, String status, String detail) {
        return orderedMap("item", item, "status", status, "detail", detail);
    }

    private static Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        raw.forEach((key, item) -> {
            if (key != null) {
                result.put(String.valueOf(key), item);
            }
        });
        return result;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static Map<String, Object> orderedMap(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }
}
