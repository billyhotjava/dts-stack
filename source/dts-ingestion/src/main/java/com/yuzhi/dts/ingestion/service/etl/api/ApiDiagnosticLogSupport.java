package com.yuzhi.dts.ingestion.service.etl.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;

/**
 * Strictly sanitized diagnostic formatting for outbound API calls and responses.
 *
 * <p>Security invariant (verified by S2-TC05 tests):
 * NEVER logs credentials, tokens, signatures, query parameter values, raw free-text response messages,
 * error stacks, or business rows. Only structural metadata, bounded status/error codes, and closed-set
 * diagnostic hint categories are emitted.
 */
final class ApiDiagnosticLogSupport {

    static final int MAX_TOP_KEYS = 20;
    static final int MAX_DATA_KEYS = 15;
    static final int MAX_QUERY_KEYS = 20;
    private static final int MAX_HEADER_VALUE_CHARS = 80;
    private static final int MAX_TRACE_ID_CHARS = 64;

    static final List<String> SAFE_CODE_FIELDS = List.of("code", "errorCode", "errcode", "status", "flag");
    static final List<String> SAFE_MESSAGE_FIELDS = List.of(
        "message",
        "msg",
        "errorMessage",
        "errMsg",
        "error_description",
        "error",
        "des",
        "detail",
        "reason"
    );
    static final Set<String> ERROR_STACK_FIELDS = Set.of("errorStack", "stackTrace", "stack", "exceptionStack");
    private static final List<String> TRACE_ID_HEADERS = List.of(
        "X-Request-Id",
        "X-Trace-Id",
        "Trace-Id",
        "Request-Id",
        "X-B3-TraceId",
        "X-Correlation-Id"
    );
    private static final Set<String> SAFE_DATA_SCALAR_KEYS = Set.of(
        "total",
        "count",
        "page",
        "pageSize",
        "pages",
        "expires_in",
        "expiresIn"
    );
    private static final Set<String> ENCRYPTED_CANDIDATE_KEYS = Set.of("data", "result", "body", "ciphertext", "encrypt");
    private static final Set<String> SAFE_STATUS_KEYWORDS = Set.of(
        "true",
        "false",
        "ok",
        "success",
        "fail",
        "failed",
        "error",
        "y",
        "n",
        "yes",
        "no"
    );

    // Bounded safe code patterns: decimal numbers or short typed error codes with digits (e.g. 1000000000, -1, E401, OPM_1001).
    // Deliberately rejects arbitrary long uppercase identifiers that could carry secrets or raw payloads.
    private static final Pattern SAFE_DECIMAL_CODE = Pattern.compile("[+-]?[0-9]{1,16}(?:\\.[0-9]{1,4})?");
    private static final Pattern SAFE_PREFIXED_CODE = Pattern.compile("[A-Za-z]{1,8}[._-]?[0-9]{1,10}");
    private static final Pattern SAFE_TRACE_ID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    private static final Pattern SAFE_HTTP_DATE = Pattern.compile("[A-Za-z0-9,: -]{1,40}");
    private static final Pattern BASE64_OR_HEX_BLOB = Pattern.compile("[A-Za-z0-9+/=_-]{32,}");
    private static final Pattern JWT_TOKEN_PATTERN = Pattern.compile("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}");
    private static final Pattern SENSITIVE_KV = Pattern.compile(
        "(?i)\\b(client_secret|access_token|refresh_token|authorization|signature|password|app_secret|secret|apikey|api_key|token)\\s*([=:])\\s*(?:(?:Bearer|Basic)\\s+)?[^\\s,;\"'&}]+"
    );

    // Closed-set message hint classifiers (matched in priority order; raw text is never emitted).
    private static final Pattern HINT_TOKEN_EXPIRED = Pattern.compile(
        "(?i)(?:token|令牌).{0,16}(?:失效|过期|无效|已超时|重新获取|不存在|expired|invalid|revoked|unauthorized)"
            + "|(?:invalid|expired|revoked).{0,16}(?:access[_-]?token|token)"
    );
    private static final Pattern HINT_MISSING_AUTH_HEADER = Pattern.compile(
        "(?i)(?:access[_-]?token|client[_-]?id|signature|请求头|header).{0,16}(?:为空|不能为空|缺失|未传|未提供|missing|null|empty|blank|required)"
            + "|(?:缺少|缺失|未传|未提供|未获取到|missing|empty|null).{0,16}(?:access[_-]?token|client[_-]?id|signature|请求头|header)"
    );
    private static final Pattern HINT_SIGNATURE = Pattern.compile(
        "(?i)签名|验签|signature|invalid[_ -]?sign|sign[_ -]?(?:error|fail|mismatch|invalid)"
    );
    private static final Pattern HINT_CRYPTO = Pattern.compile(
        "(?i)解密|加密|密文|安全等级|安全级别|secret[_-]?level|decrypt|encrypt|cipher|badpadding|illegalblocksize|\\b(?:aes|sm4|rsa)\\b"
    );
    private static final Pattern HINT_REPEAT_CHECK = Pattern.compile(
        "(?i)重复请求|重复提交|repeat[_-]?check|duplicate|幂等|idempoten"
    );
    private static final Pattern HINT_USER_CONTEXT = Pattern.compile(
        "(?i)usercode|user[_-]?id|ncc[_-]?user|默认用户|当前用户|未绑定用户|用户不存在|用户为空|用户编码|操作员|login[_ -]?user|no[_ -]?user"
    );
    private static final Pattern HINT_BIZ_CENTER = Pattern.compile(
        "(?i)biz[_-]?center|账套|数据源不存在|集团|组织|pk_org|pk_group|ucg_flag"
    );
    private static final Pattern HINT_APP_DISABLED = Pattern.compile(
        "(?i)应用不存在|应用未启用|应用已停用|应用已禁用|第三方应用.{0,12}(?:无效|停用|禁用|不存在)|app.{0,12}(?:disabled|not exist|invalid)|client.{0,12}(?:disabled|revoked|not exist)"
    );
    private static final Pattern HINT_ENDPOINT_NOT_FOUND = Pattern.compile(
        "(?i)接口不存在|接口未注册|接口未发布|接口已停用|接口未开放|服务未启用|未找到.{0,8}(?:接口|服务|方法|资源)|路由不存在|路径不存在|not[_ -]?found|no[_ -]?handler|unsupported[_ -]?api|\\b404\\b"
    );
    private static final Pattern HINT_AUTH_PERMISSION = Pattern.compile(
        "(?i)鉴权|认证|授权|权限|未授权|无权|未登录|白名单|ip.{0,8}(?:限制|拒绝|不在)|unauthorized|forbidden|access[_ -]?denied|whitelist|blacklist|client_id|client_secret|appkey|invalid_client"
    );
    private static final Pattern HINT_RATE_LIMIT = Pattern.compile(
        "(?i)限流|频率|过于频繁|too many|rate[_ -]?limit|throttl|quota"
    );
    private static final Pattern HINT_TIMEOUT_UPSTREAM = Pattern.compile(
        "(?i)超时|timeout|timed out|网关|gateway|upstream|service unavailable"
    );
    private static final Pattern HINT_EMPTY_DATA = Pattern.compile(
        "(?i)无数据|暂无数据|未查询到|查询结果为空|没有找到数据|no[_ -]?data|empty[_ -]?result"
    );
    private static final Pattern HINT_PARAM_OR_BODY = Pattern.compile(
        "(?i)参数|查询条件|不合法|校验失败|非法|必填|不能为空|格式错误|格式不正确|请求体|json|invalid[_ -]?(?:param|value)|missing[_ -]?param|bad[_ -]?request|illegalargument|malformed|parse"
    );
    private static final Pattern HINT_SYSTEM_ERROR = Pattern.compile(
        "(?i)系统异常|系统错误|内部错误|服务器错误|服务端异常|服务异常|业务异常|数据库异常|查询失败|执行失败|空指针|nullpointer|internal[_ -]?error|system[_ -]?error|exception|\\bsql\\b|\\bjdbc\\b"
    );
    private static final int MAX_MESSAGE_CLUES = 4;

    private ApiDiagnosticLogSupport() {}

    /** Returns scheme://host[:port]/path with userInfo, query, and fragment stripped. */
    static String safeEndpoint(URI uri) {
        if (uri == null) {
            return "-";
        }
        String scheme = StringUtils.hasText(uri.getScheme()) ? uri.getScheme().toLowerCase(Locale.ROOT) : "http";
        String host = StringUtils.hasText(uri.getHost()) ? uri.getHost() : "-";
        int port = uri.getPort();
        String path = StringUtils.hasText(uri.getRawPath()) ? uri.getRawPath() : "/";
        StringBuilder sb = new StringBuilder(scheme).append("://").append(host);
        if (port > 0) {
            sb.append(':').append(port);
        }
        sb.append(path);
        return sb.toString();
    }

    /** Returns ONLY query parameter names (never values or '=' signs), capped at MAX_QUERY_KEYS. */
    static String safeQueryKeys(URI uri) {
        if (uri == null || !StringUtils.hasText(uri.getRawQuery())) {
            return "[]";
        }
        Set<String> keys = new LinkedHashSet<>();
        for (String part : uri.getRawQuery().split("&")) {
            if (keys.size() >= MAX_QUERY_KEYS) {
                break;
            }
            if (!StringUtils.hasText(part)) {
                continue;
            }
            int eq = part.indexOf('=');
            String key = (eq >= 0 ? part.substring(0, eq) : part).trim();
            if (StringUtils.hasText(key) && key.length() <= 64) {
                keys.add(stripControls(key));
            }
        }
        return keys.toString();
    }

    static String safeLocation(URI baseUri, String location) {
        if (!StringUtils.hasText(location)) {
            return "-";
        }
        try {
            URI resolved = baseUri != null ? baseUri.resolve(location.trim()) : URI.create(location.trim());
            return safeEndpoint(resolved);
        } catch (IllegalArgumentException ex) {
            return "<invalid-location>";
        }
    }

    static String firstHeader(Map<String, List<String>> headers, String name) {
        if (headers == null || headers.isEmpty() || !StringUtils.hasText(name)) {
            return "-";
        }
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (name.equalsIgnoreCase(entry.getKey()) && entry.getValue() != null && !entry.getValue().isEmpty()) {
                return sanitizeHeaderValue(entry.getValue().getFirst());
            }
        }
        return "-";
    }

    static String extractTraceId(Map<String, List<String>> headers) {
        if (headers == null || headers.isEmpty()) {
            return "-";
        }
        for (String candidate : TRACE_ID_HEADERS) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (candidate.equalsIgnoreCase(entry.getKey()) && entry.getValue() != null && !entry.getValue().isEmpty()) {
                    String raw = entry.getValue().getFirst();
                    if (StringUtils.hasText(raw)) {
                        String clean = stripControls(raw).trim();
                        if (clean.length() <= MAX_TRACE_ID_CHARS && SAFE_TRACE_ID.matcher(clean).matches()) {
                            return clean;
                        }
                        return "<len=" + clean.length() + ">";
                    }
                }
            }
        }
        return "-";
    }

    static String extractHttpDate(Map<String, List<String>> headers) {
        if (headers == null || headers.isEmpty()) {
            return "-";
        }
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if ("Date".equalsIgnoreCase(entry.getKey()) && entry.getValue() != null && !entry.getValue().isEmpty()) {
                String raw = entry.getValue().getFirst();
                if (StringUtils.hasText(raw)) {
                    String clean = stripControls(raw).trim();
                    if (SAFE_HTTP_DATE.matcher(clean).matches()) {
                        return clean;
                    }
                }
            }
        }
        return "-";
    }

    static String sanitizeHeaderValue(String value) {
        if (!StringUtils.hasText(value)) {
            return "-";
        }
        String clean = stripControls(value).trim();
        if (clean.length() > MAX_HEADER_VALUE_CHARS) {
            clean = clean.substring(0, MAX_HEADER_VALUE_CHARS) + "...";
        }
        return scrubSecrets(clean);
    }

    static String safeHeaderNames(Collection<String> names) {
        if (names == null || names.isEmpty()) {
            return "[]";
        }
        return names.stream().filter(StringUtils::hasText).toList().toString();
    }

    static String jsonTypeLabel(JsonNode node) {
        if (node == null || node.isMissingNode()) {
            return "MISSING";
        }
        if (node.isNull()) {
            return "NULL";
        }
        if (node.isBoolean()) {
            return "BOOLEAN";
        }
        if (node.isIntegralNumber()) {
            return "INTEGER";
        }
        if (node.isNumber()) {
            return "NUMBER";
        }
        if (node.isTextual()) {
            return "STRING(len=" + node.textValue().length() + ")";
        }
        if (node.isArray()) {
            return "ARRAY(len=" + node.size() + ")";
        }
        if (node.isObject()) {
            return "OBJECT(keys=" + node.size() + ")";
        }
        return node.getNodeType().name();
    }

    /**
     * Emits ONLY bounded status/numeric values; arbitrary untrusted strings are replaced by length/encryption tags.
     */
    static String safeScalarPreview(JsonNode node) {
        if (node == null || node.isMissingNode()) {
            return "<MISSING>";
        }
        if (node.isNull()) {
            return "<NULL>";
        }
        if (node.isBoolean()) {
            return String.valueOf(node.booleanValue());
        }
        if (node.isNumber()) {
            String text = node.asText();
            return SAFE_DECIMAL_CODE.matcher(text).matches() ? text : "<number len=" + text.length() + ">";
        }
        if (node.isTextual()) {
            String raw = node.textValue();
            String trimmed = stripControls(raw).trim();
            if (trimmed.isEmpty()) {
                return "<blank len=" + raw.length() + ">";
            }
            if (isSafeStatusToken(trimmed)) {
                return "\"" + trimmed + "\"";
            }
            if (looksLikeCiphertext(trimmed)) {
                return "<string len=" + raw.length() + ",suspected_encrypted=true>";
            }
            return "<string len=" + raw.length() + ">";
        }
        if (node.isArray()) {
            return "<ARRAY len=" + node.size() + ">";
        }
        if (node.isObject()) {
            return "<OBJECT keys=" + node.size() + ">";
        }
        return "<" + node.getNodeType().name() + ">";
    }

    static String sanitizeCodeValue(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = stripControls(raw).trim();
        if (trimmed.isEmpty()) {
            return "<blank>";
        }
        return isSafeStatusToken(trimmed) ? trimmed : "<len=" + trimmed.length() + ">";
    }

    /**
     * Classifies a response message into a closed-set diagnostic category WITHOUT ever returning raw text.
     */
    static String classifyMessageHint(String raw) {
        if (raw == null || !StringUtils.hasText(raw)) {
            return "BLANK";
        }
        if (looksLikeCiphertext(raw)) {
            return "SUSPECTED_CIPHERTEXT";
        }
        List<String> clues = classifyMessageClues(raw);
        return clues.isEmpty() ? "UNKNOWN" : clues.getFirst();
    }

    /**
     * Returns all matching closed-set diagnostic categories in priority order (never raw text).
     */
    static List<String> classifyMessageClues(String raw) {
        if (raw == null || !StringUtils.hasText(raw) || looksLikeCiphertext(raw)) {
            return List.of();
        }
        List<String> clues = new ArrayList<>();
        addIfMatched(clues, HINT_TOKEN_EXPIRED, raw, "TOKEN_EXPIRED_OR_INVALID");
        addIfMatched(clues, HINT_MISSING_AUTH_HEADER, raw, "MISSING_AUTH_HEADER");
        addIfMatched(clues, HINT_SIGNATURE, raw, "SIGNATURE_ERROR");
        addIfMatched(clues, HINT_CRYPTO, raw, "DECRYPT_OR_ENCRYPT_ERROR");
        addIfMatched(clues, HINT_REPEAT_CHECK, raw, "REPEAT_CHECK_ERROR");
        addIfMatched(clues, HINT_USER_CONTEXT, raw, "USER_CONTEXT_ERROR");
        addIfMatched(clues, HINT_BIZ_CENTER, raw, "BIZ_CENTER_OR_ORG_ERROR");
        addIfMatched(clues, HINT_APP_DISABLED, raw, "APP_OR_CLIENT_DISABLED");
        addIfMatched(clues, HINT_ENDPOINT_NOT_FOUND, raw, "ENDPOINT_OR_API_NOT_FOUND");
        addIfMatched(clues, HINT_AUTH_PERMISSION, raw, "AUTH_OR_PERMISSION_ERROR");
        addIfMatched(clues, HINT_RATE_LIMIT, raw, "RATE_LIMIT_OR_BUSY");
        addIfMatched(clues, HINT_TIMEOUT_UPSTREAM, raw, "TIMEOUT_OR_UPSTREAM");
        addIfMatched(clues, HINT_EMPTY_DATA, raw, "EMPTY_OR_NO_DATA");
        addIfMatched(clues, HINT_PARAM_OR_BODY, raw, "PARAM_OR_BODY_ERROR");
        addIfMatched(clues, HINT_SYSTEM_ERROR, raw, "SYSTEM_INTERNAL_ERROR");
        return List.copyOf(clues);
    }

    private static void addIfMatched(List<String> clues, Pattern pattern, String raw, String label) {
        if (clues.size() < MAX_MESSAGE_CLUES && pattern.matcher(raw).find()) {
            clues.add(label);
        }
    }

    static String formatMessageMeta(String fieldName, String raw) {
        int len = raw == null ? 0 : raw.length();
        return fieldName + "(len=" + len + ")";
    }

    static String safeEnvelopeSummary(JsonNode root) {
        return safeEnvelopeSummary(root, List.of(), null, null, null, false);
    }

    static String safeEnvelopeSummary(
        JsonNode root,
        List<String> extraTopKeys,
        String extraCode,
        String extraMsgField,
        String extraMsgHint,
        boolean extraHasErrorStack
    ) {
        return safeEnvelopeSummary(root, extraTopKeys, extraCode, extraMsgField, extraMsgHint, List.of(), extraHasErrorStack);
    }

    static String safeEnvelopeSummary(
        JsonNode root,
        List<String> extraTopKeys,
        String extraCode,
        String extraMsgField,
        String extraMsgHint,
        List<String> extraMsgClues,
        boolean extraHasErrorStack
    ) {
        if (root == null || root.isMissingNode()) {
            return "root=MISSING";
        }
        if (!root.isObject()) {
            if (root.isTextual()) {
                String text = root.textValue();
                boolean cipher = looksLikeCiphertext(text);
                return "root=STRING(len=" + text.length() + (cipher ? ",suspected_encrypted=true)" : ")");
            }
            return "root=" + jsonTypeLabel(root);
        }

        Set<String> keys = new LinkedHashSet<>();
        Iterator<String> fieldNames = root.fieldNames();
        while (fieldNames.hasNext() && keys.size() < MAX_TOP_KEYS) {
            keys.add(fieldNames.next());
        }
        if (extraTopKeys != null) {
            for (String key : extraTopKeys) {
                if (keys.size() >= MAX_TOP_KEYS) {
                    break;
                }
                if (StringUtils.hasText(key)) {
                    keys.add(key);
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("top_keys=").append(keys);

        JsonNode success = root.path("success");
        sb.append(" success=").append(jsonTypeLabel(success));
        if (!success.isMissingNode() && !success.isNull()) {
            sb.append(':').append(safeScalarPreview(success));
        }

        String codeVal = extractSafeCode(root);
        if (codeVal == null && StringUtils.hasText(extraCode)) {
            codeVal = extraCode;
        }
        if (codeVal != null) {
            sb.append(" code=").append(codeVal);
        }

        JsonNode data = root.path("data");
        if (!data.isMissingNode()) {
            sb.append(" data=").append(summarizeDataNode(data));
        }

        if (success.isMissingNode() && hasSuspectedEncryptedField(root)) {
            sb.append(" suspected_encrypted=true");
        }

        MessageMeta msgMeta = extractMessageMeta(root);
        String msgField = msgMeta != null ? msgMeta.fieldSummary() : extraMsgField;
        String msgHint = msgMeta != null ? msgMeta.hint() : extraMsgHint;
        List<String> msgClues = msgMeta != null ? msgMeta.clues() : (extraMsgClues == null ? List.of() : extraMsgClues);
        if (StringUtils.hasText(msgField)) {
            sb.append(" msg_field=").append(msgField);
        }
        if (StringUtils.hasText(msgHint)) {
            sb.append(" msg_hint=").append(msgHint);
        }
        if (msgClues != null && msgClues.size() > 1) {
            sb.append(" msg_clues=").append(msgClues);
        }

        boolean hasErrorStack = extraHasErrorStack || hasNonEmptyErrorStack(root);
        if (hasErrorStack) {
            sb.append(" has_error_stack=true");
        }
        return sb.toString();
    }

    static String nonJsonBodySummary(byte[] body, String contentType) {
        int len = body == null ? 0 : body.length;
        if (len == 0) {
            return "EMPTY(bytes=0,content_type=" + sanitizeHeaderValue(contentType) + ")";
        }
        int prefixLen = Math.min(len, 256);
        String prefix = new String(body, 0, prefixLen, StandardCharsets.UTF_8).stripLeading();
        String lower = prefix.toLowerCase(Locale.ROOT);
        if (lower.startsWith("<!doctype") || lower.startsWith("<html") || lower.startsWith("<head") || lower.startsWith("<body")) {
            return "HTML_DOCUMENT(bytes=" + len + ",content_type=" + sanitizeHeaderValue(contentType) + ")";
        }
        if (lower.startsWith("<?xml") || lower.startsWith("<")) {
            return "XML_OR_MARKUP(bytes=" + len + ",content_type=" + sanitizeHeaderValue(contentType) + ")";
        }
        if (looksLikeCiphertext(prefix)) {
            return "SUSPECTED_CIPHERTEXT(bytes=" + len + ",content_type=" + sanitizeHeaderValue(contentType) + ")";
        }
        return "NON_JSON(bytes=" + len + ",content_type=" + sanitizeHeaderValue(contentType) + ")";
    }

    static String exceptionTypeSummary(Throwable ex) {
        if (ex == null) {
            return "-";
        }
        Throwable root = ex;
        int depth = 0;
        while (root.getCause() != null && root.getCause() != root && depth < 8) {
            root = root.getCause();
            depth++;
        }
        String outer = ex.getClass().getSimpleName();
        String inner = root.getClass().getSimpleName();
        return outer.equals(inner) ? outer : outer + "(cause=" + inner + ")";
    }

    static boolean looksLikeCiphertext(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed.length() >= 32 && BASE64_OR_HEX_BLOB.matcher(trimmed).matches();
    }

    private static boolean isSafeStatusToken(String trimmed) {
        if (SAFE_STATUS_KEYWORDS.contains(trimmed.toLowerCase(Locale.ROOT))) {
            return true;
        }
        return SAFE_DECIMAL_CODE.matcher(trimmed).matches() || SAFE_PREFIXED_CODE.matcher(trimmed).matches();
    }

    private static String extractSafeCode(JsonNode root) {
        String blankFallback = null;
        for (String field : SAFE_CODE_FIELDS) {
            JsonNode node = root.path(field);
            if (node.isTextual() || node.isIntegralNumber()) {
                String sanitized = sanitizeCodeValue(node.asText());
                if (sanitized != null) {
                    String formatted = "code".equals(field) ? sanitized : field + ":" + sanitized;
                    if (!"<blank>".equals(sanitized)) {
                        return formatted;
                    }
                    if (blankFallback == null) {
                        blankFallback = formatted;
                    }
                }
            }
        }
        JsonNode errorObj = root.path("error");
        if (errorObj.isObject()) {
            JsonNode nestedCode = errorObj.path("code");
            if (nestedCode.isTextual() || nestedCode.isIntegralNumber()) {
                String sanitized = sanitizeCodeValue(nestedCode.asText());
                if (sanitized != null && !"<blank>".equals(sanitized)) {
                    return "error.code:" + sanitized;
                }
            }
        }
        JsonNode dataObj = root.path("data");
        if (dataObj.isObject()) {
            for (String nestedField : List.of("code", "errorCode")) {
                JsonNode nestedCode = dataObj.path(nestedField);
                if (nestedCode.isTextual() || nestedCode.isIntegralNumber()) {
                    String sanitized = sanitizeCodeValue(nestedCode.asText());
                    if (sanitized != null && !"<blank>".equals(sanitized)) {
                        return "data." + nestedField + ":" + sanitized;
                    }
                }
            }
        }
        return blankFallback;
    }

    private record MessageMeta(String fieldSummary, String hint, List<String> clues) {}

    private static MessageMeta extractMessageMeta(JsonNode root) {
        MessageMeta blankFallback = null;
        for (String field : SAFE_MESSAGE_FIELDS) {
            JsonNode node = root.path(field);
            if (node.isTextual()) {
                String raw = node.textValue();
                MessageMeta meta = new MessageMeta(formatMessageMeta(field, raw), classifyMessageHint(raw), classifyMessageClues(raw));
                if (StringUtils.hasText(raw)) {
                    return meta;
                }
                if (blankFallback == null) {
                    blankFallback = meta;
                }
            }
        }
        JsonNode errorObj = root.path("error");
        if (errorObj.isObject()) {
            for (String nestedField : List.of("message", "msg", "detail", "reason")) {
                JsonNode node = errorObj.path(nestedField);
                if (node.isTextual() && StringUtils.hasText(node.textValue())) {
                    String raw = node.textValue();
                    return new MessageMeta(
                        formatMessageMeta("error." + nestedField, raw),
                        classifyMessageHint(raw),
                        classifyMessageClues(raw)
                    );
                }
            }
        }
        JsonNode dataObj = root.path("data");
        if (dataObj.isObject()) {
            for (String nestedField : List.of("message", "msg", "errorMessage", "errMsg", "detail", "reason")) {
                JsonNode node = dataObj.path(nestedField);
                if (node.isTextual() && StringUtils.hasText(node.textValue())) {
                    String raw = node.textValue();
                    return new MessageMeta(
                        formatMessageMeta("data." + nestedField, raw),
                        classifyMessageHint(raw),
                        classifyMessageClues(raw)
                    );
                }
            }
        } else if (dataObj.isTextual() && isExplicitFalseSuccess(root) && StringUtils.hasText(dataObj.textValue()) && !looksLikeCiphertext(dataObj.textValue())) {
            String raw = dataObj.textValue();
            return new MessageMeta(formatMessageMeta("data", raw), classifyMessageHint(raw), classifyMessageClues(raw));
        }
        return blankFallback;
    }

    private static boolean isExplicitFalseSuccess(JsonNode root) {
        JsonNode success = root.path("success");
        return (success.isBoolean() && !success.booleanValue())
            || (success.isTextual() && "false".equalsIgnoreCase(success.textValue()));
    }

    private static boolean hasNonEmptyErrorStack(JsonNode root) {
        for (String field : ERROR_STACK_FIELDS) {
            JsonNode node = root.path(field);
            if (!node.isMissingNode() && !node.isNull() && (!node.isTextual() || StringUtils.hasText(node.textValue()))) {
                return true;
            }
        }
        return false;
    }

    private static String summarizeDataNode(JsonNode data) {
        if (data.isNull()) {
            return "NULL";
        }
        if (data.isArray()) {
            return "ARRAY(len=" + data.size() + ")";
        }
        if (data.isTextual()) {
            boolean cipher = looksLikeCiphertext(data.textValue());
            return "STRING(len=" + data.textValue().length() + (cipher ? ",suspected_encrypted=true)" : ")");
        }
        if (!data.isObject()) {
            return jsonTypeLabel(data);
        }
        List<String> keys = new ArrayList<>();
        List<String> meta = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> fields = data.fields();
        while (fields.hasNext() && keys.size() < MAX_DATA_KEYS) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String k = entry.getKey();
            JsonNode v = entry.getValue();
            keys.add(k);
            if (SAFE_DATA_SCALAR_KEYS.contains(k) && (v.isIntegralNumber() || (v.isTextual() && SAFE_DECIMAL_CODE.matcher(v.textValue().trim()).matches()))) {
                meta.add(k + "=" + safeScalarPreview(v));
            } else if (v.isArray()) {
                meta.add(k + ".len=" + v.size());
            }
        }
        StringBuilder sb = new StringBuilder("OBJECT(keys=").append(keys);
        if (!meta.isEmpty()) {
            sb.append(",").append(String.join(",", meta));
        }
        sb.append(')');
        return sb.toString();
    }

    private static boolean hasSuspectedEncryptedField(JsonNode root) {
        for (String key : ENCRYPTED_CANDIDATE_KEYS) {
            JsonNode node = root.path(key);
            if (node.isTextual() && looksLikeCiphertext(node.textValue())) {
                return true;
            }
        }
        return false;
    }

    private static String stripControls(String value) {
        return value.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').replaceAll("[\\x00-\\x1f\\x7f]", "");
    }

    private static String scrubSecrets(String value) {
        String masked = JWT_TOKEN_PATTERN.matcher(value).replaceAll("***");
        masked = SENSITIVE_KV.matcher(masked).replaceAll("$1$2***");
        return BASE64_OR_HEX_BLOB.matcher(masked).replaceAll("***");
    }
}
