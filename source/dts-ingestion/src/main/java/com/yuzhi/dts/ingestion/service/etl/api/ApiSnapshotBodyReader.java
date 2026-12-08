package com.yuzhi.dts.ingestion.service.etl.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reads one snapshot envelope and hands each record to the staging transaction immediately. */
final class ApiSnapshotBodyReader {
    private static final Logger LOG = LoggerFactory.getLogger(ApiSnapshotBodyReader.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ObjectReader TREE = MAPPER.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final Pattern FIELD_PATH = Pattern.compile("[^.\\[\\]]+(?:\\.[^.\\[\\]]+)*");
    private final String records;
    private final Map<String, Object> policy;
    private final Set<String> fields;
    private final Set<String> parents = new HashSet<>();

    private ApiSnapshotBodyReader(String records, Map<String, Object> policy, List<String> paths) {
        this.records = records;
        this.policy = policy;
        this.fields = Set.copyOf(paths);
        for (String path : paths) {
            for (int dot = path.indexOf('.'); dot >= 0; dot = path.indexOf('.', dot + 1)) {
                parents.add(path.substring(0, dot));
            }
        }
    }

    static ApiSnapshotBodyReader forSnapshot(ApiSnapshotConfig snapshot) {
        if (snapshot == null || snapshot.resource().get("cursor") instanceof Map<?, ?> cursor && !cursor.isEmpty()) return null;
        // The validated snapshot policy uses string keys. Bracket/index paths retain the existing JsonPathLite semantics.
        @SuppressWarnings("unchecked")
        Map<String, Object> policy = (Map<String, Object>) snapshot.resource().get("responsePolicy");
        String records = fieldPath(snapshot.resource().get("recordPath"));
        List<String> paths = List.of(records, fieldPath(policy.get("successPath")), fieldPath(policy.get("codePath")),
            fieldPath(policy.get("totalPath")));
        if (paths.stream().anyMatch(path -> !FIELD_PATH.matcher(path).matches() || path.equals("$"))) return null;
        ApiSnapshotBodyReader reader = new ApiSnapshotBodyReader(records, policy, paths);
        if (paths.subList(1, paths.size()).contains(records) || paths.stream().anyMatch(reader.parents::contains)) return null;
        return reader;
    }

    private static String fieldPath(Object value) {
        String path = value.toString().trim();
        if (path.startsWith("$.")) return path.substring(2);
        return path.startsWith(".") ? path.substring(1) : path;
    }

    interface RowSink {
        void accept(JsonNode row, int number) throws Exception;
    }

    record Counts(long rows, long bytes) {}

    private static final class StreamDiagnostics {
        final List<String> topKeys = new ArrayList<>();
        String code;
        String msgField;
        String msgHint;
        List<String> msgClues = List.of();
        boolean hasErrorStack;

        void recordTopKey(String name) {
            if (topKeys.size() < ApiDiagnosticLogSupport.MAX_TOP_KEYS && !topKeys.contains(name)) {
                topKeys.add(name);
            }
        }
    }

    Counts read(InputStream input, int responseLimit, long stageLimit, int attempts, RowSink sink) throws Exception {
        var stream = new LimitedInput(input, responseLimit, stageLimit, attempts);
        var envelope = MAPPER.createObjectNode();
        boolean[] tokenExpiredHint = new boolean[1];
        var diag = new StreamDiagnostics();
        try (JsonParser parser = MAPPER.createParser(stream)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                LOG.warn(
                    "event=api_snapshot_parse_failed attempt={} reason=root_not_object first_token={} bytes={}",
                    attempts,
                    parser.currentToken(),
                    stream.bytes
                );
                throw invalid(attempts);
            }
            int rows = readObject(parser, "", envelope, sink, attempts, tokenExpiredHint, diag);
            if (parser.nextToken() != null) {
                LOG.warn(
                    "event=api_snapshot_parse_failed attempt={} reason=trailing_tokens bytes={} envelope={}",
                    attempts,
                    stream.bytes,
                    ApiDiagnosticLogSupport.safeEnvelopeSummary(
                        envelope,
                        diag.topKeys,
                        diag.code,
                        diag.msgField,
                        diag.msgHint,
                        diag.msgClues,
                        diag.hasErrorStack
                    )
                );
                throw invalid(attempts);
            }
            Long declared = ApiHttpEngine.validateResponsePolicy(
                envelope,
                policy,
                200,
                attempts,
                tokenExpiredHint[0] || ApiHttpEngine.hasTokenExpiredHint(envelope),
                diag.topKeys,
                diag.code,
                diag.msgField,
                diag.msgHint,
                diag.msgClues,
                diag.hasErrorStack
            );
            if (rows < 0) {
                LOG.warn(
                    "event=api_snapshot_parse_failed attempt={} reason=record_path_not_array record_path={} bytes={} envelope={}",
                    attempts,
                    records,
                    stream.bytes,
                    ApiDiagnosticLogSupport.safeEnvelopeSummary(
                        envelope,
                        diag.topKeys,
                        diag.code,
                        diag.msgField,
                        diag.msgHint,
                        diag.msgClues,
                        diag.hasErrorStack
                    )
                );
                throw new ApiHttpException("API_RUNTIME_RESPONSE_PARSE", "API 记录字段必须是 JSON 数组", 200, attempts);
            }
            if (declared == null || declared != rows) {
                LOG.warn(
                    "event=api_snapshot_incomplete attempt={} actual_rows={} declared_total={} bytes={} envelope={}",
                    attempts,
                    rows,
                    declared,
                    stream.bytes,
                    ApiDiagnosticLogSupport.safeEnvelopeSummary(
                        envelope,
                        diag.topKeys,
                        diag.code,
                        diag.msgField,
                        diag.msgHint,
                        diag.msgClues,
                        diag.hasErrorStack
                    )
                );
                throw new ApiHttpException("API_SNAPSHOT_INCOMPLETE", "API 快照实际行数与源端总条数不一致", null, attempts);
            }
            return new Counts(rows, stream.bytes);
        } catch (JsonProcessingException invalidJson) {
            LOG.warn(
                "event=api_snapshot_parse_failed attempt={} reason=invalid_json error_type={} bytes={} top_keys={}",
                attempts,
                ApiDiagnosticLogSupport.exceptionTypeSummary(invalidJson),
                stream.bytes,
                diag.topKeys
            );
            throw new ApiHttpException("API_RUNTIME_RESPONSE_PARSE", "API 响应不是有效的 JSON", 200, attempts);
        }
    }

    private int readObject(
        JsonParser parser,
        String prefix,
        ObjectNode envelope,
        RowSink sink,
        int attempts,
        boolean[] tokenExpiredHint,
        StreamDiagnostics diag
    ) throws Exception {
        int rows = -1;
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            String name = parser.currentName();
            if (prefix.isEmpty()) {
                diag.recordTopKey(name);
            }
            String path = prefix + name;
            JsonToken value = parser.nextToken();
            // A literal dot in a JSON key cannot match two separate path segments.
            if (name.contains(".") || !fields.contains(path) && !parents.contains(path)) {
                if (prefix.isEmpty()) {
                    if (ApiDiagnosticLogSupport.ERROR_STACK_FIELDS.contains(name) && value != JsonToken.VALUE_NULL) {
                        if (value != JsonToken.VALUE_STRING || parser.getTextLength() > 0) {
                            diag.hasErrorStack = true;
                        }
                    } else if (value == JsonToken.VALUE_STRING && parser.getTextLength() <= ApiHttpEngine.MAX_DIAGNOSTIC_MESSAGE_LENGTH) {
                        String text = parser.getText();
                        if (!tokenExpiredHint[0] && ApiHttpEngine.isDiagnosticMessageField(name) && ApiHttpEngine.isTokenExpiredMessage(text)) {
                            tokenExpiredHint[0] = true;
                        }
                        if (diag.msgField == null && ApiDiagnosticLogSupport.SAFE_MESSAGE_FIELDS.contains(name)) {
                            diag.msgField = ApiDiagnosticLogSupport.formatMessageMeta(name, text);
                            diag.msgHint = ApiDiagnosticLogSupport.classifyMessageHint(text);
                            diag.msgClues = ApiDiagnosticLogSupport.classifyMessageClues(text);
                        }
                        if (diag.code == null && ApiDiagnosticLogSupport.SAFE_CODE_FIELDS.contains(name)) {
                            String sanitized = ApiDiagnosticLogSupport.sanitizeCodeValue(text);
                            if (sanitized != null) {
                                diag.code = "code".equals(name) ? sanitized : name + ":" + sanitized;
                            }
                        }
                        if (!tokenExpiredHint[0] && "errorCode".equals(name) && text.length() <= 64 && ApiHttpEngine.isTokenExpiredCode(text)) {
                            tokenExpiredHint[0] = true;
                        }
                    } else if (value == JsonToken.VALUE_NUMBER_INT && parser.getTextLength() <= 64) {
                        String text = parser.getText();
                        if (!tokenExpiredHint[0] && "errorCode".equals(name) && ApiHttpEngine.isTokenExpiredCode(text)) {
                            tokenExpiredHint[0] = true;
                        }
                        if (diag.code == null && ApiDiagnosticLogSupport.SAFE_CODE_FIELDS.contains(name)) {
                            String sanitized = ApiDiagnosticLogSupport.sanitizeCodeValue(text);
                            if (sanitized != null) {
                                diag.code = "code".equals(name) ? sanitized : name + ":" + sanitized;
                            }
                        }
                    } else if (value == JsonToken.VALUE_STRING && diag.msgField == null && ApiDiagnosticLogSupport.SAFE_MESSAGE_FIELDS.contains(name)) {
                        diag.msgField = name + "(len=" + parser.getTextLength() + ")";
                        diag.msgHint = "TOO_LONG";
                    }
                }
                parser.skipChildren();
                continue;
            }
            // Reject ambiguous duplicate envelope keys before publishing either interpretation.
            if (envelope.has(name)) throw invalid(attempts);
            envelope.putNull(name);
            if (path.equals(records) && value == JsonToken.START_ARRAY) {
                rows = 0;
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    if (parser.currentToken() != JsonToken.START_OBJECT) {
                        LOG.warn(
                            "event=api_snapshot_parse_failed attempt={} reason=invalid_record_type row_index={} actual_token={}",
                            attempts,
                            rows + 1,
                            parser.currentToken()
                        );
                        throw new ApiHttpException("API_SNAPSHOT_INVALID_RECORD", "API 快照的每条记录必须是 JSON 对象", null, attempts);
                    }
                    sink.accept(TREE.readTree(parser), ++rows);
                }
            } else if (parents.contains(path) && value == JsonToken.START_OBJECT) {
                int nestedRows = readObject(parser, path + ".", envelope.putObject(name), sink, attempts, tokenExpiredHint, diag);
                if (nestedRows >= 0) rows = nestedRows;
            } else if (value != null && value.isScalarValue()) {
                envelope.set(name, TREE.readTree(parser));
            } else {
                parser.skipChildren();
            }
        }
        if (!parser.hasToken(JsonToken.END_OBJECT)) throw invalid(attempts);
        return rows;
    }

    private static ApiHttpException invalid(int attempts) {
        return new ApiHttpException("API_RUNTIME_RESPONSE_PARSE", "API 响应不是有效的快照 JSON 对象", 200, attempts);
    }

    private static final class LimitedInput extends FilterInputStream {
        private final int responseLimit;
        private final long stageLimit;
        private final int attempts;
        private long bytes;

        LimitedInput(InputStream in, int responseLimit, long stageLimit, int attempts) {
            super(in);
            this.responseLimit = responseLimit;
            this.stageLimit = stageLimit;
            this.attempts = attempts;
        }

        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0) count(1);
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = in.read(buffer, offset, length);
            if (n > 0) count(n);
            return n;
        }

        private void count(int length) {
            bytes += length;
            if (bytes > responseLimit) {
                LOG.warn(
                    "event=api_response_too_large mode=snapshot_stream attempt={} bytes={} limit_bytes={} error_code=API_RUNTIME_RESPONSE_TOO_LARGE",
                    attempts,
                    bytes,
                    responseLimit
                );
                throw new ApiHttpException("API_RUNTIME_RESPONSE_TOO_LARGE", "API 响应超过最大字节限制: " + responseLimit, null, attempts);
            }
            if (bytes > stageLimit) {
                LOG.warn(
                    "event=api_response_too_large mode=snapshot_stream attempt={} bytes={} limit_bytes={} error_code=API_RUNTIME_STAGE_LIMIT",
                    attempts,
                    bytes,
                    stageLimit
                );
                throw new ApiHttpException("API_RUNTIME_STAGE_LIMIT", "API 本次采集量超过暂存上限，请缩小采集范围", null, attempts);
            }
        }
    }
}
