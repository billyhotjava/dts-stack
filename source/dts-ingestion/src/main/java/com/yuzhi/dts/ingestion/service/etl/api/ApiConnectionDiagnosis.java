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
        List<Map<String, Object>> checks = sourceConfig == null ? List.of() : configChecks(sourceConfig, resource == null ? Map.of() : resource);
        List<ParsedEvent> events = runEvents.stream().map(ParsedEvent::parse).filter(Objects::nonNull).toList();
        ParsedEvent login = last(events, "api_jwt_login_");
        ParsedEvent call = lastCall(events);
        ParsedEvent validation = lastValidation(events);
        ParsedEvent blocked = last(events, "api_url_blocked", "api_target_resolve_failed", "api_tls_blocked");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("verdict", verdict(login, call, validation, blocked, testResponse == null ? Map.of() : testResponse, checks));
        result.put("checks", checks);
        result.put("steps", steps(login, call, validation, blocked));
        return result;
    }

    // ---------------------------------------------------------------- configuration checks

    private static List<Map<String, Object>> configChecks(Map<String, Object> sourceConfig, Map<String, Object> resource) {
        List<Map<String, Object>> checks = new ArrayList<>();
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
        List<String> missingKeys = OPM_LOGIN_QUERY_KEYS.stream().filter(key -> !query.containsKey(key)).toList();
        checks.add(check("登录参数", missingKeys.isEmpty() ? "OK" : "FAIL",
            missingKeys.isEmpty() ? "含 " + String.join("、", OPM_LOGIN_QUERY_KEYS) : "缺少 " + String.join("、", missingKeys)));
        if (query.containsKey("signature")) {
            boolean ok = HEX64.matcher(query.get("signature")).matches();
            checks.add(check("登录签名格式", ok ? "OK" : "FAIL", ok ? "64 位十六进制" : "不是 64 位十六进制，请用 OPM 凭据工具重新生成"));
        }

        String secretValue = query.getOrDefault("client_secret", "");
        Matcher placeholder = SECRET_PLACEHOLDER.matcher(secretValue);
        Map<String, Object> secrets = map(sourceConfig.get("secrets"));
        if (placeholder.matches()) {
            String name = placeholder.group(1);
            boolean present = !text(secrets.get(name)).isEmpty();
            checks.add(check("托管密钥", present ? "OK" : "FAIL",
                present ? "client_secret 引用托管密钥 " + name + "，已保存" : "client_secret 引用托管密钥 " + name + "，但连接里没有保存该密钥"));
        } else if (!secretValue.isEmpty()) {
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

        String method = text(resource.get("method")).isEmpty() ? "GET" : text(resource.get("method"));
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

    private static List<Map<String, Object>> steps(ParsedEvent login, ParsedEvent call, ParsedEvent validation, ParsedEvent blocked) {
        List<Map<String, Object>> steps = new ArrayList<>();
        if (blocked != null) {
            steps.add(step("地址检查", "FAIL", blocked, "endpoint", "host", "reason", "error_code"));
        }
        if (login != null) {
            steps.add(step("取令牌", login.name().equals("api_jwt_login_ok") ? "OK" : "FAIL", login,
                "status", "elapsed_ms", "ttl_sec", "expires_in_type", "expires_in_raw", "server", "content_type", "trace_id", "error_type",
                "envelope", "response_summary", "body_summary"));
        } else if (call != null && "CACHE".equals(call.field("token_source"))) {
            steps.add(orderedMap("name", "取令牌", "status", "INFO", "event", "-", "fields", orderedMap("token_source", "CACHE"),
                "note", "本次使用缓存的令牌，没有重新登录"));
        }
        if (call != null) {
            steps.add(step("业务调用", call.name().equals("api_http_call_ok") ? "OK" : "FAIL", call,
                "status", "elapsed_ms", "token_source", "sent_headers", "has_opm_sig", "sig_source", "req_body_sha8", "req_content_type",
                "req_body_bytes", "resp_bytes", "records", "declared_total", "server", "content_type", "trace_id", "error_type",
                "error_code", "response_summary"));
        }
        if (validation != null) {
            steps.add(step("响应校验", "FAIL", validation,
                "check", "path", "expected_type", "expected_val", "actual_type", "actual_val", "reason", "record_path", "total_path",
                "actual_rows", "declared_total", "body_summary", "envelope"));
        } else if (call != null && call.name().equals("api_http_call_ok")) {
            steps.add(orderedMap("name", "响应校验", "status", "OK", "event", "-", "fields", Map.of(), "note", "成功标识、业务状态码、总数和记录路径均通过"));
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
        List<Map<String, Object>> checks
    ) {
        boolean configFailed = checks.stream().anyMatch(check -> "FAIL".equals(check.get("status")));
        String configNote = configFailed ? " 另外，配置检查里有标红项，请先修正。" : "";
        if (blocked != null) {
            return verdictOf("URL_BLOCKED", "error", "DTS 不允许访问该地址", "DTS 实施",
                "核对 API 的协议、主机和端口；访问内网时使用托管连接的同源地址，并确认现场目标名单已登记该主机和端口。" + configNote);
        }
        ParsedEvent ioError = login != null && login.name().equals("api_jwt_login_io_error") ? login
            : call != null && call.name().equals("api_http_call_io_error") ? call : null;
        if (ioError != null) {
            return networkVerdict(text(ioError.field("error_type")), ioError == login ? "取令牌" : "业务调用");
        }
        if (login != null && login.name().equals("api_jwt_login_http_error")) {
            return verdictOf("LOGIN_HTTP_ERROR", "error", "取令牌返回 HTTP " + login.field("status"), "用友 ERP / DTS 实施",
                "用友登录接口拒绝了请求。核对登录地址里的 client_id、biz_center、登录签名和托管密钥是否是现场这套用友的；签名可用 OPM 凭据工具重算。" + configNote);
        }
        if (login != null && (login.name().equals("api_jwt_login_missing_token") || login.name().equals("api_jwt_login_parse_error"))) {
            return verdictOf("LOGIN_NO_TOKEN", "error", "取令牌没有拿到 access_token", "用友 ERP / DTS 实施",
                "登录接口返回了内容但取不到令牌。查看“取令牌”步骤的返回结构：若 success=false 或带签名/鉴权提示，按提示核对凭据；若结构不同，核对令牌路径 data.access_token。" + configNote);
        }
        if (call != null && call.name().equals("api_http_call_http_error")) {
            String status = text(call.field("status"));
            if (status.startsWith("3")) {
                return verdictOf("DIAG_REDIRECT_NOT_ALLOWED", "error", "业务接口返回重定向 HTTP " + status, "DTS 实施 / 现场代理",
                    "DTS 为防止令牌泄露不跟随重定向。把连接的 API Base URL 改成重定向指向的最终地址（例如 http 改 https）。");
            }
            if (status.equals("401") || status.equals("403")) {
                return verdictOf("BUSINESS_AUTH_REJECTED", "error", "业务接口拒绝访问 HTTP " + status, "用友 ERP / 现场代理",
                    "令牌或请求头没有被认可。确认前置 Nginx 配置了 underscores_in_headers on（否则 access_token、client_id 等带下划线的请求头会被丢弃），并请用友核对 client_id 的接口授权。" + configNote);
            }
            return verdictOf("BUSINESS_HTTP_ERROR", "error", "业务接口返回 HTTP " + status, "用友 ERP / 现场代理",
                "404 多为接口路径或网关路由不对；5xx 为用友或网关内部错误，可把 trace_id 交给用友查网关日志。");
        }
        if (validation != null) {
            Map<String, Object> verdict = validationVerdict(validation, call, testResponse);
            if (verdict != null) {
                return verdict;
            }
        }
        String previewStatus = text(testResponse.get("previewStatus"));
        if ("snapshot_incomplete".equals(previewStatus)) {
            return verdictOf("DIAG_SNAPSHOT_COUNT_MISMATCH", "warning", "快照完整性检查未通过", "用友 ERP / DTS 实施",
                text(testResponse.get("message")) + " 首期全量快照要求接口不分页、一次返回全部记录，且 data.total 等于记录数。");
        }
        if ("timeout".equals(previewStatus)) {
            return networkVerdict("SocketTimeoutException", "业务调用");
        }
        if ("response_limit".equals(previewStatus)) {
            return verdictOf("RESPONSE_TOO_LARGE", "warning", "响应超过预览容量", "—",
                "接口已返回数据，但超过预览上限（1 MiB），未验证完整样本。连通性本身没有问题，可直接运行采集任务验证。");
        }
        if (Boolean.TRUE.equals(testResponse.get("connected")) && call != null && call.name().equals("api_http_call_ok")) {
            return verdictOf("PASS_ALL_CHECKS", "success", "接口连通，响应校验全部通过", "—",
                "取令牌、业务调用和响应校验都通过。若页面上的接入任务仍失败，逐项比对任务里的接口路径、请求体和响应校验配置与本次诊断是否一致。");
        }
        String errorCode = text(testResponse.get("errorCode"));
        return verdictOf("UNKNOWN", "error", "未能归类的失败" + (errorCode.isEmpty() ? "" : "（" + errorCode + "）"), "DTS 研发",
            text(testResponse.get("message")) + " 请下载诊断报告和 API 日志发回研发。" + configNote);
    }

    private static Map<String, Object> validationVerdict(ParsedEvent validation, ParsedEvent call, Map<String, Object> testResponse) {
        String name = validation.name();
        String envelope = text(validation.field("envelope"));
        String hint = envelopeField(envelope, "msg_hint");
        boolean html = text(validation.field("body_summary")).startsWith("HTML_DOCUMENT")
            || (call != null && text(call.field("content_type")).toLowerCase(java.util.Locale.ROOT).contains("text/html"));
        if (name.equals("api_response_validation_failed")) {
            if ("codePath".equals(validation.field("check"))) {
                return verdictOf("DIAG_CODE_MISMATCH", "error", "success 通过，但业务状态码与配置不符（code=" + text(validation.field("actual_val")) + "）",
                    "用友 ERP / DTS 实施", "与用友确认该环境的正式成功码；若与 1000000000 不同，修改任务里的「业务成功状态码」。" + hintAdvice(hint));
            }
            String actualType = text(validation.field("actual_type"));
            if (envelope.startsWith("root=STRING") || envelope.contains("suspected_encrypted=true")) {
                return verdictOf("DIAG_ENCRYPTED_OR_STRING_RESPONSE", "error", "响应疑似被加密", "用友 ERP",
                    "用友 OPM 开放平台把该应用的安全等级设为了 L1/L2（响应加密），DTS 只支持 L0 明文。请用友把该应用改为 L0。");
            }
            if (actualType.equals("MISSING")) {
                return verdictOf("DIAG_MISSING_TOP_LEVEL_SUCCESS", "error", "响应顶层没有 success 字段（不是用友标准返回格式）", "现场代理 / 用友 ERP",
                    "返回内容多半来自网关或代理。" + (hint.isEmpty() ? "" : "报错文字归类为 " + hint + "：") + hintAdvice(hint)
                        + " 同时查看“业务调用”步骤的 server、content_type 和 trace_id。");
            }
            if (actualType.startsWith("STRING") && text(validation.field("actual_val")).equals("\"true\"")) {
                return verdictOf("DIAG_SUCCESS_IS_STRING_TRUE", "error", "success 是字符串 \"true\"，不是布尔值", "用友 ERP",
                    "请用友按接口文档（APIReturnEntity.boolean success）返回布尔值 true。");
            }
            return verdictOf("DIAG_SUCCESS_FALSE_BIZ_ERROR", "error", "用友明确返回业务失败（success=" + text(validation.field("actual_val")) + "）",
                "用友 ERP / DTS 实施", (hint.isEmpty() ? "" : "报错文字归类为 " + hint + "：") + hintAdvice(hint));
        }
        String reason = text(validation.field("reason"));
        if (name.equals("api_snapshot_incomplete")) {
            return verdictOf("DIAG_SNAPSHOT_COUNT_MISMATCH", "error", "记录数与 data.total 不一致（" + text(validation.field("actual_rows")) + " / "
                + text(validation.field("declared_total")) + "）", "用友 ERP / DTS 实施",
                "源端可能分页只返回了第一页，或 total 口径不同。首期全量快照要求一次返回全部记录。");
        }
        if (reason.equals("invalid_total")) {
            return verdictOf("DIAG_TOTAL_INVALID", "error", "data.total 缺失或不是非负整数", "用友 ERP / DTS 实施",
                "对照“响应校验”步骤里的返回结构确认总数字段的位置，或请用友按规范返回整数 data.total。");
        }
        if (reason.equals("record_path_not_array")) {
            return verdictOf("DIAG_RECORD_PATH_NOT_ARRAY", "error", "记录路径 data.datas 缺失或不是数组", "DTS 实施",
                "对照返回结构里的数组位置修正任务的「记录路径」。");
        }
        if (reason.equals("invalid_json") || reason.equals("root_not_object") || reason.equals("trailing_tokens")) {
            return html
                ? verdictOf("DIAG_NON_JSON_HTML", "error", "HTTP 200 但返回的是网页", "现场代理 / 用友 ERP",
                    "通常是网关或单点登录拦截页，或接口路径不对。核对 API Base URL、接口路径和反向代理路由。")
                : verdictOf("DIAG_NON_JSON", "error", "返回内容不是 JSON 对象", "现场代理 / 用友 ERP",
                    "查看“业务调用”步骤的 content_type 和 server，确认请求到达的是用友接口而不是其他服务。");
        }
        return null;
    }

    private static String hintAdvice(String hint) {
        return switch (hint) {
            case "SIGNATURE_ERROR" -> "签名校验失败。对照“业务调用”步骤的签名来源和 req_body_sha8，用 OPM 凭据工具按实际请求体重算签名；公钥必须是单行、不含 PEM 头尾。";
            case "AUTH_OR_PERMISSION_ERROR" -> "鉴权或授权失败。请用友核对该 client_id 的接口授权和账套；同时确认前置 Nginx 配置了 underscores_in_headers on。";
            case "TOKEN_EXPIRED_OR_INVALID" -> "令牌无效。勾选“重新登录”再诊断一次；仍失败时确认网关没有丢弃 access_token 请求头（underscores_in_headers on）。";
            case "BIZ_CENTER_OR_ORG_ERROR" -> "账套或组织不对。核对登录地址里的 biz_center 与用友提供的一致。";
            case "REPEAT_CHECK_ERROR" -> "触发了用友防重校验。稍等片刻再试，或请用友确认 repeat_check 的使用方式。";
            case "PARAM_OR_BODY_ERROR" -> "请求参数或请求体有误。核对接口路径和请求体（首期为严格的 {}）。";
            case "RATE_LIMIT_OR_BUSY" -> "用友侧限流或繁忙，稍后再试。";
            case "TIMEOUT_OR_UPSTREAM" -> "网关或上游超时，请用友检查网关和后端服务。";
            case "SYSTEM_INTERNAL_ERROR" -> "用友侧内部错误，把 trace_id 和时间交给用友排查。";
            case "DECRYPT_OR_ENCRYPT_ERROR" -> "加解密错误，多为应用安全等级不是 L0，请用友核对。";
            default -> "报错文字不在已知类别里，请在浏览器开发者工具中查看接口返回原文，或把 trace_id 交给用友查网关日志。";
        };
    }

    private static Map<String, Object> networkVerdict(String errorType, String stage) {
        if (errorType.contains("UnknownHost")) {
            return verdictOf("NETWORK_DNS_FAILED", "error", stage + "时域名解析失败", "现场网络",
                "dts-ingestion 容器解析不了用友地址的域名。改用 IP，或在容器的 DNS / hosts 里配置该域名。");
        }
        if (errorType.contains("Timeout")) {
            return verdictOf("NETWORK_TIMEOUT", "error", stage + "超时", "现场网络 / 用友 ERP",
                "容器到用友地址的网络不通或对方响应过慢。确认防火墙放通了 dts-ingestion 所在主机到用友 IP 和端口的访问。");
        }
        if (errorType.contains("SSL") || errorType.contains("Certificate")) {
            return verdictOf("TLS_ERROR", "error", stage + "时 HTTPS 证书校验失败", "现场网络 / DTS 实施",
                "私网 HTTPS 需要在连接里配置受信的 CA 证书；或改用对方提供的 http 地址。");
        }
        return verdictOf("NETWORK_UNREACHABLE", "error", stage + "时连接不上用友地址（" + (errorType.isEmpty() ? "网络错误" : errorType) + "）", "现场网络",
            "dts-ingestion 容器连不上用友的 IP 和端口。核对 API Base URL 的地址和端口，确认防火墙已放通、用友服务已启动。");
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

        /** Values are single tokens, except bracketed lists, quoted dates and the trailing summary fields. */
        String field(String key) {
            if (key.equals("envelope") || key.equals("response_summary")) {
                int index = message.indexOf(" " + key + "=");
                return index < 0 ? null : message.substring(index + key.length() + 2).trim();
            }
            Matcher matcher = Pattern.compile("(?:^|\\s)" + Pattern.quote(key) + "=(\\[[^\\]]*]|\"[^\"]*\"|\\S+)").matcher(message);
            return matcher.find() ? matcher.group(1) : null;
        }
    }

    private static String envelopeField(String envelope, String key) {
        Matcher matcher = Pattern.compile("(?:^|\\s)" + Pattern.quote(key) + "=(\\S+)").matcher(envelope);
        return matcher.find() ? matcher.group(1) : "";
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
        ParsedEvent found = null;
        for (ParsedEvent event : events) {
            if (event.name().startsWith("api_http_call_") && !event.name().equals("api_http_call_redirect")) {
                found = event;
            }
        }
        return found;
    }

    private static ParsedEvent lastValidation(List<ParsedEvent> events) {
        return last(events, "api_response_validation_failed", "api_response_parse_failed", "api_snapshot_parse_failed", "api_snapshot_incomplete");
    }

    // ---------------------------------------------------------------- helpers

    static String sha8(String body) {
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
