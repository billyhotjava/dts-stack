package com.yuzhi.dts.platform.service.filling;

import com.yuzhi.dts.platform.domain.filling.FillSubmission;
import com.yuzhi.dts.platform.domain.filling.FillTask;
import com.yuzhi.dts.platform.service.filling.DataFillingService.FieldSpec;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** PostgreSQL ODS table. Only tables created for filling carry submission metadata. */
public final class FillingOdsTable {
    private static final List<String> SYSTEM = List.of("_fill_id", "_task_id", "_submission_id", "_period_key", "_submitter", "_submitted_at");
    private final JdbcTemplate jdbc;
    private final String schema;
    private final String table;
    private final String qualified;

    FillingOdsTable(JdbcTemplate jdbc, String schema, String table) {
        requireSchema(schema);
        this.jdbc = jdbc;
        this.schema = schema;
        this.table = table;
        this.qualified = quote(schema) + "." + quote(table);
    }

    static void requireSchema(String schema) {
        if (!schema.matches("ods(_[a-z0-9_]+)?") || schema.length() > 63) {
            throw invalid("请选择 ods 或以 ods_ 开头的目标 Schema");
        }
    }

    private static String quote(String name) {
        if (!name.matches("[a-z_][a-z0-9_]{0,62}")) throw invalid("无效的 ODS 表名或列名：" + name);
        return "\"" + name + "\"";
    }

    public record Column(String name, String label, String sqlType, String type, boolean required, boolean writable, boolean hasDefault) {}

    private List<Column> columns() {
        return jdbc.query("""
            select a.attname, col_description(c.oid,a.attnum) as label, t.typname,
                   a.attnotnull, a.atthasdef, a.attidentity <> '' or a.attgenerated <> '' as generated,
                   has_table_privilege(c.oid,'INSERT') and has_schema_privilege(n.oid,'USAGE') as permitted
              from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
              join pg_catalog.pg_attribute a on a.attrelid=c.oid
              join pg_catalog.pg_type t on t.oid=a.atttypid
             where n.nspname=? and c.relname=? and c.relkind in ('r','p') and not c.relispartition
               and a.attnum>0 and not a.attisdropped order by a.attnum
            """, (rs, i) -> {
            if (!rs.getBoolean("permitted")) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "目标表没有写入权限");
            String sqlType = rs.getString("typname");
            String type = switch (sqlType) {
                case "text", "varchar", "bpchar", "uuid" -> "STRING";
                case "int2", "int4", "int8", "numeric", "float4", "float8" -> "NUMBER";
                case "date", "timestamp", "timestamptz" -> "DATE";
                case "bool" -> "BOOLEAN";
                default -> null;
            };
            String name = rs.getString("attname");
            boolean generated = rs.getBoolean("generated");
            boolean hasDefault = rs.getBoolean("atthasdef");
            boolean required = rs.getBoolean("attnotnull") && !hasDefault && !generated;
            return new Column(name, rs.getString("label"), sqlType, type, required,
                !generated && type != null && name.matches("[a-z_][a-z0-9_]{0,62}"), hasDefault);
        }, schema, table);
    }

    private record Mapping(List<Column> fields, boolean withMetadata) {}

    private Mapping existingTarget() {
        List<Column> columns = columns();
        if (columns.isEmpty()) throw invalid("目标表不存在或不可写，请重新选择");
        // A form-created table can also be selected as an append target.
        boolean withMetadata = columns.stream().filter(c -> c.writable() && switch (c.name()) {
            case "_fill_id", "_task_id", "_submission_id" -> "uuid".equals(c.sqlType());
            case "_period_key", "_submitter" -> "varchar".equals(c.sqlType()) || "text".equals(c.sqlType());
            case "_submitted_at" -> "timestamp".equals(c.sqlType()) || "timestamptz".equals(c.sqlType());
            default -> false;
        }).count() == SYSTEM.size();
        if (withMetadata) columns = columns.stream().filter(c -> !SYSTEM.contains(c.name())).toList();
        for (Column column : columns) {
            if (column.required() && !column.writable()) throw invalid("目标表必填列暂不支持填报：" + column.name());
        }
        return new Mapping(columns, withMetadata);
    }

    List<Column> existingColumns() {
        return existingTarget().fields();
    }

    private Mapping mapping(List<FieldSpec> fields) {
        var target = existingTarget();
        var available = target.fields().stream().collect(Collectors.toMap(Column::name, Function.identity()));
        List<Column> mapped = new ArrayList<>();
        for (FieldSpec field : fields) {
            String name = field.targetColumn() == null ? field.name() : field.targetColumn();
            Column column = available.remove(name);
            if (column == null || !column.writable()) throw invalid("目标列不存在、不可写或重复映射：" + name);
            String expected = "ENUM".equals(field.type()) ? "STRING" : field.type();
            if (!expected.equals(column.type())) throw invalid("目标列类型不匹配：" + name + " (" + column.sqlType() + ")");
            if (column.required() && !field.required()) throw invalid("目标列必须设为必填：" + name);
            mapped.add(column);
        }
        for (Column column : available.values()) {
            if (column.required()) throw invalid("缺少必填目标列：" + column.name());
        }
        return new Mapping(mapped, target.withMetadata());
    }

    void publish(boolean existing, List<FieldSpec> fields) {
        if (existing) {
            mapping(fields);
            return;
        }
        List<Column> current = columns();
        var names = current.stream().map(Column::name).collect(Collectors.toSet());
        if (!current.isEmpty() && !names.containsAll(SYSTEM)) {
            throw invalid("同名表已存在，请选择写入已有 ODS 表，或更换表名");
        }
        for (FieldSpec field : fields) {
            if (SYSTEM.contains(field.name())) throw invalid("字段与填报系统列同名：" + field.name());
        }
        if (current.isEmpty()) {
            jdbc.execute("CREATE SCHEMA IF NOT EXISTS " + quote(schema));
            jdbc.execute("CREATE TABLE " + qualified + """
                 ("_fill_id" uuid primary key, "_task_id" uuid, "_submission_id" uuid,
                  "_period_key" varchar(64), "_submitter" varchar(64), "_submitted_at" timestamp)
                """);
        }
        for (FieldSpec field : fields) {
            if (names.contains(field.name())) {
                Column column = current.stream().filter(c -> c.name().equals(field.name())).findFirst().orElseThrow();
                if (!field.type().equals(column.type()) &&
                    !(("ENUM".equals(field.type()) || "DATE".equals(field.type())) && "STRING".equals(column.type()))) {
                    throw invalid("目标列类型不匹配：" + field.name());
                }
                continue;
            }
            String sqlType = switch (field.type()) {
                case "NUMBER" -> "numeric";
                case "BOOLEAN" -> "boolean";
                default -> "text";
            };
            jdbc.execute("ALTER TABLE " + qualified + " ADD COLUMN " + quote(field.name()) + " " + sqlType);
        }
    }

    void insert(boolean existing, FillTask task, FillSubmission sub, List<FieldSpec> fields, List<Map<String, Object>> rows) {
        Mapping mapped = existing ? mapping(fields) : new Mapping(List.of(), true);
        if (!existing) jdbc.update("DELETE FROM " + qualified + " WHERE \"_submission_id\" = ?", sub.getId());
        var names = new ArrayList<String>();
        if (mapped.withMetadata()) names.addAll(SYSTEM);
        if (existing) mapped.fields().forEach(c -> names.add(c.name()));
        else fields.forEach(f -> names.add(f.name()));
        String prefix = "INSERT INTO " + qualified + " (" + names.stream().map(FillingOdsTable::quote).collect(Collectors.joining(", ")) + ") VALUES (";
        Timestamp submitted = Timestamp.from(sub.getSubmittedAt() == null ? Instant.now() : sub.getSubmittedAt());
        for (var row : rows) {
            var values = new ArrayList<Object>();
            var slots = new ArrayList<String>();
            if (mapped.withMetadata()) {
                Collections.addAll(values, UUID.randomUUID(), sub.getTaskId(), sub.getId(), task.getPeriodKey(), sub.getSubmitterLogin(), submitted);
                slots.addAll(Collections.nCopies(SYSTEM.size(), "?"));
            }
            for (int i = 0; i < fields.size(); i++) {
                FieldSpec field = fields.get(i);
                Column column = existing ? mapped.fields().get(i) : null;
                Object raw = row.get(field.name());
                String text = raw == null ? "" : raw.toString().trim();
                if (text.isEmpty() && existing && column.hasDefault()) {
                    slots.add("DEFAULT");
                    continue;
                }
                String type = existing ? column.sqlType() : "";
                slots.add(switch (type) {
                    case "date", "timestamp", "timestamptz", "uuid", "int2", "int4", "int8" -> "cast(? as " + type + ")";
                    default -> "?";
                });
                values.add(text.isEmpty() ? null : switch (field.type()) {
                    case "NUMBER" -> type.startsWith("int") ? text : new BigDecimal(text);
                    case "BOOLEAN" -> "true".equalsIgnoreCase(text) || "1".equals(text) || "是".equals(text);
                    case "DATE" -> existing ? text.replace('/', '-') : text;
                    default -> text;
                });
            }
            jdbc.update(prefix + String.join(",", slots) + ")", values.toArray());
        }
    }

    private static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
