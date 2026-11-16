package com.yuzhi.dts.ingestion.service.etl;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.Locale;
import java.util.Set;

/** Typed source-side predicates; no JVM or database-session default time zone is used. */
final class IncrementalWatermarkSql {
    private static final Set<String> NUMBERS = Set.of("number","numeric","integer","bigint","long","int");
    private IncrementalWatermarkSql() {}

    static String type(String raw) {
        String value = raw == null ? "datetime" : raw.toLowerCase(Locale.ROOT);
        if (NUMBERS.contains(value)) return "number";
        return switch(value) {
            case "timestamp", "timestamp without time zone" -> "datetime";
            case "timestamp_with_timezone", "timestamp with time zone", "datetimeoffset" -> "timestamptz";
            case "datetime", "date", "timestamptz", "string" -> value;
            default -> throw new IllegalArgumentException("INCREMENTAL_TYPE_UNSUPPORTED：增量字段类型不支持");
        };
    }

    static void validate(String rawType, String zone, String jdbcUrl) {
        String type = type(rawType);
        if (zone != null && !zone.isBlank()) ZoneId.of(zone);
        if (!Set.of("number", "string").contains(type)) dialect(jdbcUrl);
        if ("timestamptz".equals(type) && "mysql".equals(dialect(jdbcUrl)))
            throw new IllegalArgumentException("INCREMENTAL_MYSQL_ZONE_UNSUPPORTED：MySQL带时区增量需先明确读取会话时区，当前请使用源本地时间字段");
    }

    static String fromInstant(String rawType, Instant value, String zone) {
        String type = type(rawType);
        if ("timestamptz".equals(type)) return value.toString();
        ZoneId sourceZone = requireZone(zone);
        var local = value.atZone(sourceZone).toLocalDateTime();
        if ("date".equals(type)) {
            if (!LocalTime.MIDNIGHT.equals(local.toLocalTime()))
                throw new IllegalArgumentException("INCREMENTAL_DATE_BOUNDARY_REQUIRED：日期字段补数边界须为源时区零点");
            return local.toLocalDate().toString();
        }
        requireUnambiguous(local, sourceZone);
        return local.toString();
    }

    static String literal(String rawType, String value, String zone, String jdbcUrl) {
        String type = type(rawType);
        if ("number".equals(type)) return number(value).toPlainString();
        if ("string".equals(type)) {
            if (!value.matches("[A-Za-z0-9_.:\\-+T /]{1,1024}"))
                throw new IllegalArgumentException("增量字符串水位包含不支持的字符");
            return "'" + value + "'";
        }
        String db = dialect(jdbcUrl);
        if ("date".equals(type)) {
            String date = LocalDate.parse(value.trim()).toString();
            return "mysql".equals(db) || "sqlserver".equals(db) ? "CAST('" + date + "' AS DATE)" : "DATE '" + date + "'";
        }
        String text = value.trim();
        if (text.length() > 10 && text.charAt(10) == ' ') text = text.substring(0,10) + "T" + text.substring(11);
        text = text.replace(" ", "");
        if (text.matches(".*[+-][0-9]{2}$") && text.length() > 10) text += ":00";
        boolean offset = text.endsWith("Z") || (text.length() > 10 && text.substring(10).matches(".*[+-][0-9]{2}:[0-9]{2}"));
        LocalDateTime local;
        OffsetDateTime zoned = null;
        if (offset) {
            zoned = OffsetDateTime.parse(text);
            local = "timestamptz".equals(type) ? zoned.toLocalDateTime()
                : zoned.atZoneSameInstant(requireZone(zone)).toLocalDateTime();
        } else {
            local = text.length() == 10 ? LocalDate.parse(text).atStartOfDay() : LocalDateTime.parse(text);
            if ("timestamptz".equals(type)) {
                ZoneId sourceZone = requireZone(zone);
                requireUnambiguous(local, sourceZone);
                zoned = local.atZone(sourceZone).toOffsetDateTime();
            }
        }
        if ("datetime".equals(type) && zone != null && !zone.isBlank()) requireUnambiguous(local, ZoneId.of(zone));
        int precision = "oracle".equals(db) || "dm".equals(db) ? 9 : "sqlserver".equals(db) ? 7 : 6;
        int unit = (int)Math.pow(10, 9 - precision);
        if (local.getNano() % unit != 0) throw new IllegalArgumentException("INCREMENTAL_PRECISION_UNSUPPORTED：时间边界精度超出源库支持范围");
        DateTimeFormatter format = new DateTimeFormatterBuilder().appendPattern("uuuu-MM-dd HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, precision, precision, true).toFormatter(Locale.ROOT);
        String timestamp = local.format(format);
        boolean withZone = "timestamptz".equals(type);
        String zoneText = "";
        if (withZone) {
            if (zoned.getOffset().getTotalSeconds() % 60 != 0)
                throw new IllegalArgumentException("INCREMENTAL_ZONE_PRECISION_UNSUPPORTED");
            zoneText = zoned.format(DateTimeFormatter.ofPattern("xxx", Locale.ROOT));
        }
        return switch (db) {
            case "postgresql" -> (withZone ? "TIMESTAMPTZ '" : "TIMESTAMP '") + timestamp + zoneText + "'";
            case "oracle", "dm" -> withZone
                ? "TO_TIMESTAMP_TZ('" + timestamp + " " + zoneText + "','YYYY-MM-DD HH24:MI:SS.FF9 TZH:TZM')"
                : "TO_TIMESTAMP('" + timestamp + "','YYYY-MM-DD HH24:MI:SS.FF9')";
            case "sqlserver" -> "CAST('" + timestamp.replace(' ','T') + zoneText + "' AS "
                + (withZone ? "datetimeoffset(7)" : "datetime2(7)") + ")";
            case "mysql" -> {
                if (withZone) throw new IllegalArgumentException("INCREMENTAL_MYSQL_ZONE_UNSUPPORTED");
                yield "CAST('" + timestamp + "' AS DATETIME(6))";
            }
            default -> throw new IllegalArgumentException("INCREMENTAL_DIALECT_UNSUPPORTED");
        };
    }

    static BigDecimal number(String raw) {
        if (raw == null || raw.length() > 1024) throw new IllegalArgumentException("INCREMENTAL_NUMBER_INVALID");
        BigDecimal value = new BigDecimal(raw.trim());
        if (value.precision() > 128 || Math.abs((long)value.scale()) > 128)
            throw new IllegalArgumentException("INCREMENTAL_NUMBER_PRECISION_UNSUPPORTED");
        return value;
    }

    private static ZoneId requireZone(String zone) {
        if (zone == null || zone.isBlank())
            throw new IllegalArgumentException("INCREMENTAL_SOURCE_TIME_ZONE_REQUIRED：请配置源字段时区后执行时间补数或转换带偏移的边界");
        return ZoneId.of(zone);
    }
    private static void requireUnambiguous(LocalDateTime local, ZoneId zone) {
        if (zone.getRules().getValidOffsets(local).size() != 1)
            throw new IllegalArgumentException("INCREMENTAL_AMBIGUOUS_LOCAL_TIME：源本地时间处于夏令时重复或缺失区间，请改用带时区字段");
    }
    private static String dialect(String jdbcUrl) {
        String url = jdbcUrl == null ? "" : jdbcUrl.toLowerCase(Locale.ROOT);
        for (String name : new String[]{"postgresql", "mysql", "sqlserver", "oracle", "dm"})
            if (url.startsWith("jdbc:" + name + ":")) return name;
        throw new IllegalArgumentException("INCREMENTAL_DIALECT_UNSUPPORTED：该源库尚未支持类型化时间边界");
    }
}
