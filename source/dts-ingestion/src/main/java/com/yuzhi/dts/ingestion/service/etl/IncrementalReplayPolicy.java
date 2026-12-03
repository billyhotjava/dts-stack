package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** An explicit bounded replay contract. It does not infer deletes or synthesize business keys. */
public record IncrementalReplayPolicy(List<String> keys, Long seconds, BigDecimal numericRange) {
    public static IncrementalReplayPolicy of(IngestionTask task) {
        if (!"incremental".equalsIgnoreCase(task.getSyncMode()) || task.getSyncConfig() == null) return null;
        return from(task.getSyncConfig().path("incrementalPolicy"),
            task.getSyncConfig().path("incrementalType").asText("datetime"));
    }

    public static boolean isStrictAppend(IngestionTask task) {
        JsonNode syncConfig = task.getSyncConfig();
        if (syncConfig == null) return false;
        JsonNode policy = syncConfig.path("incrementalPolicy");
        return "append_only".equals(policy.path("strategy").asText())
            && policy.path("sourceContractConfirmed").asBoolean(false);
    }

    public static IncrementalReplayPolicy from(JsonNode raw, String rawType) {
        if (raw == null || raw.isMissingNode() || raw.isNull()) return null; // Historical strict predicates remain explicit in their frozen snapshots.
        if (!raw.isObject() || !raw.path("sourceContractConfirmed").asBoolean(false))
            throw new IllegalArgumentException("INCREMENTAL_SOURCE_CONTRACT_REQUIRED：请确认源字段和迟提交支持条件");
        String strategy = raw.path("strategy").asText();
        if ("append_only".equals(strategy)) return null;
        if (!"bounded_replay".equals(strategy)) throw new IllegalArgumentException("INCREMENTAL_STRATEGY_INVALID");
        JsonNode columns = raw.path("keyColumns");
        if (!columns.isArray() || columns.isEmpty() || columns.size() > 16)
            throw new IllegalArgumentException("INCREMENTAL_KEYS_REQUIRED：回看更新须配置1～16个真实源主键字段");
        List<String> keys = new ArrayList<>();
        for (JsonNode column : columns) {
            String key = column.asText();
            if (!key.matches("[A-Za-z_][A-Za-z0-9_]*") || key.toLowerCase(Locale.ROOT).startsWith("_dts_"))
                throw new IllegalArgumentException("INCREMENTAL_KEY_INVALID");
            keys.add(key.toLowerCase(Locale.ROOT));
        }
        if (new HashSet<>(keys).size() != keys.size()) throw new IllegalArgumentException("INCREMENTAL_KEY_DUPLICATED");
        String type = IncrementalWatermarkSql.type(rawType);
        if ("number".equals(type)) {
            BigDecimal range = IncrementalWatermarkSql.number(raw.path("numericLookback").asText());
            if (range.signum() <= 0) throw new IllegalArgumentException("INCREMENTAL_LOOKBACK_INVALID");
            return new IncrementalReplayPolicy(List.copyOf(keys), null, range);
        }
        if (!Set.of("datetime", "timestamptz").contains(type))
            throw new IllegalArgumentException("INCREMENTAL_REPLAY_TYPE_UNSUPPORTED：回看支持数值或日期时间水位");
        if (!raw.path("lookbackSeconds").isIntegralNumber())
            throw new IllegalArgumentException("INCREMENTAL_LOOKBACK_REQUIRED");
        long seconds = raw.path("lookbackSeconds").asLong();
        if (seconds <= 0 || seconds > 2592000)
            throw new IllegalArgumentException("INCREMENTAL_LOOKBACK_INVALID：时间回看范围须为1～2592000秒");
        return new IncrementalReplayPolicy(List.copyOf(keys), seconds, null);
    }

    String lower(String value, String type) {
        return lower(value, type, null);
    }

    String lower(String value, String type, String sourceTimeZone) {
        if (value == null) return null;
        if (numericRange != null) return IncrementalWatermarkSql.number(value).subtract(numericRange).toPlainString();
        return IncrementalWatermarkSql.shiftSeconds(type, value, sourceTimeZone, -seconds);
    }

    void validateSource(Connection connection, String sourceTable) throws SQLException {
        if (!sourceTable.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?"))
            throw new IllegalArgumentException("INCREMENTAL_REPLAY_TABLE_INVALID：回看暂只支持普通表标识");
        String[] parts = sourceTable.split("\\.");
        String url = connection.getMetaData().getURL().toLowerCase(Locale.ROOT);
        String catalog = connection.getCatalog();
        String schema = parts.length == 2 ? parts[0] : connection.getSchema();
        String table = parts[parts.length - 1];
        if (url.startsWith("jdbc:mysql:")) { if (parts.length == 2) catalog = parts[0]; schema = null; }
        if (url.startsWith("jdbc:oracle:") || url.startsWith("jdbc:dm:")) {
            schema = schema == null ? null : schema.toUpperCase(Locale.ROOT);
            table = table.toUpperCase(Locale.ROOT);
        }
        if (url.startsWith("jdbc:postgresql:")) {
            schema = schema == null ? null : schema.toLowerCase(Locale.ROOT);
            table = table.toLowerCase(Locale.ROOT);
        }
        Set<String> actual = new HashSet<>();
        try (var columns = connection.getMetaData().getPrimaryKeys(catalog, schema, table)) {
            while (columns.next()) actual.add(columns.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
        }
        if (!actual.equals(new HashSet<>(keys)))
            throw new IllegalStateException("INCREMENTAL_SOURCE_KEY_MISMATCH：配置字段与真实源表主键不同，不能保证回看幂等");
    }

    void validateTarget(Connection connection, String target) throws SQLException {
        try (var q = connection.createStatement()) {
            q.setQueryTimeout(10);
            String missing = String.join(" OR ", keys.stream().map(k -> AtomicModelRefreshPlan.quote(k) + " IS NULL").toList());
            try (var r = q.executeQuery("select exists(select 1 from " + target + " where " + missing + ")")) {
                r.next();
                if (r.getBoolean(1)) throw new IllegalStateException("INCREMENTAL_TARGET_NULL_KEY：目标存在空主键，请先核对历史数据");
            }
        }
        boolean unique = false;
        try (var q = connection.prepareStatement("""
            select string_agg(a.attname,',' order by k.ordinality)
              from pg_index i cross join lateral unnest(i.indkey) with ordinality k(attnum,ordinality)
              join pg_attribute a on a.attrelid=i.indrelid and a.attnum=k.attnum
             where i.indrelid=?::regclass and i.indisunique and i.indisvalid and i.indisready
               and i.indpred is null and i.indexprs is null and k.ordinality<=i.indnkeyatts
             group by i.indexrelid limit 128
            """)) {
            q.setQueryTimeout(10); q.setString(1, target);
            try (var rows = q.executeQuery()) {
                while (rows.next()) if (new HashSet<>(List.of(rows.getString(1).split(","))).equals(new HashSet<>(keys))) unique = true;
            }
        }
        if (!unique) {
            String index = "_dts_inc_" + UUID.nameUUIDFromBytes((target + ":" + keys).getBytes(StandardCharsets.UTF_8))
                .toString().replace("-", "");
            try (var q = connection.createStatement()) {
                q.setQueryTimeout(60);
                q.execute("create unique index " + AtomicModelRefreshPlan.quote(index) + " on " + target + " ("
                    + String.join(",", keys.stream().map(AtomicModelRefreshPlan::quote).toList()) + ")");
            }
        }
    }

    @SuppressWarnings("unchecked")
    static void configure(Map<String,Object> job, Object rawKeys) {
        configure(job, rawKeys, false);
    }

    @SuppressWarnings("unchecked")
    static void configure(Map<String,Object> job, Object rawKeys, boolean resolved) {
        if (!(rawKeys instanceof List<?> keys) || keys.isEmpty()) return;
        var root = (Map<String,Object>)job.get("job");
        var contents = (List<Map<String,Object>>)root.get("content");
        for (var content : contents) {
            var writer = (Map<String,Object>)content.get("writer");
            if (!"postgresqlwriter".equalsIgnoreCase(String.valueOf(writer.get("name"))))
                throw new IllegalArgumentException("INCREMENTAL_REPLAY_POSTGRES_REQUIRED：回看更新当前仅支持PostgreSQL目标");
            var parameters = (Map<String,Object>)writer.get("parameter");
            Object columns = parameters.get("column");
            if (columns instanceof List<?> fields && !fields.isEmpty() && !fields.contains("*")) {
                if (!fields.stream().map(Object::toString).map(s -> s.replace("\"","").toLowerCase(Locale.ROOT)).toList().containsAll(keys))
                    throw new IllegalStateException("INCREMENTAL_WRITER_KEY_MISSING：目标写入字段缺少已确认主键");
            } else if (resolved) {
                throw new IllegalStateException("INCREMENTAL_WRITER_KEY_UNRESOLVED：目标写入字段尚未确定");
            }
            parameters.put("writeMode", "update(" + String.join(",", keys.stream().map(Object::toString).toList()) + ")");
        }
    }
}
