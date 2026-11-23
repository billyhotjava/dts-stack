/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package com.wgzhao.addax.plugin.writer.postgresqlwriter;

import com.alibaba.fastjson2.JSON;
import com.wgzhao.addax.core.base.Key;
import com.wgzhao.addax.core.element.Column;
import com.wgzhao.addax.core.element.Record;
import com.wgzhao.addax.core.exception.AddaxException;
import com.wgzhao.addax.core.plugin.RecordReceiver;
import com.wgzhao.addax.core.spi.ErrorCode;
import com.wgzhao.addax.core.spi.Writer;
import com.wgzhao.addax.core.util.Configuration;
import com.wgzhao.addax.rdbms.util.DataBaseType;
import com.wgzhao.addax.rdbms.util.BitUtil;
import com.wgzhao.addax.rdbms.writer.CommonRdbmsWriter;
import org.postgresql.util.PGobject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.LocalTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.time.YearMonth;
import java.util.regex.Pattern;
import com.wgzhao.addax.core.plugin.TaskPluginCollector;

import static com.wgzhao.addax.core.spi.ErrorCode.ILLEGAL_VALUE;

public class PostgresqlWriter
        extends Writer
{
    private static final DataBaseType DATABASE_TYPE = DataBaseType.PostgreSQL;
    private static final Logger log = LoggerFactory.getLogger(PostgresqlWriter.class);
    private static final Pattern FILE_NUMBER = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]{1,6})?");
    private static final Pattern FILE_TIME = Pattern.compile(
        "([0-9]{4})-([0-9]{2})-([0-9]{2})(?:[ T]([0-9]{2}):([0-9]{2})(?::([0-9]{2})(?:\\.([0-9]{1,9}))?)?)?(Z|[+-][0-9]{2}:[0-9]{2})?");
    private static final Pattern FILE_CLOCK = Pattern.compile("([0-9]{2}):([0-9]{2})(?::([0-9]{2})(?:\\.([0-9]{1,9}))?)?(Z|[+-][0-9]{2}:[0-9]{2})?");

    /** Necessary file-to-target adaptation only: no rounding, implicit timezone or business expression. */
    public static boolean bindStrictFileLiteral(PreparedStatement statement, int index, int sqlType,
        String typeName, int precision, int scale, Column column) throws SQLException {
        return bindStrictFileLiteral(statement, index, null, sqlType, typeName, precision, scale, column);
    }

    public static boolean bindStrictFileLiteral(PreparedStatement statement, int index, String columnName, int sqlType,
        String typeName, int precision, int scale, Column column) throws SQLException {
        String original = column.asString();
        if (sqlType == Types.VARCHAR || sqlType == Types.CHAR || sqlType == Types.NVARCHAR || sqlType == Types.LONGVARCHAR) {
            int charCount = original.codePointCount(0, original.length());
            if (precision > 0 && charCount > precision) {
                throw invalidFileValue(index, columnName, "（类型 " + typeName + "(" + precision + ")，实际字符数 " + charCount + "）");
            }
            statement.setString(index, original);
            return true;
        }
        if ((sqlType == Types.BIT && !"bool".equalsIgnoreCase(typeName)) || "varbit".equalsIgnoreCase(typeName)) {
            if (!original.matches("[01]+") || precision > 0 && (original.length() > precision
                || "bit".equalsIgnoreCase(typeName) && original.length() != precision)) throw invalidFileValue(index, columnName);
            PGobject bits = new PGobject(); bits.setType(typeName); bits.setValue(original);
            statement.setObject(index, bits);
            return true;
        }
        if (sqlType == Types.TIME || sqlType == Types.TIME_WITH_TIMEZONE) {
            var clock = FILE_CLOCK.matcher(original);
            if (!clock.matches()) throw invalidFileValue(index, columnName);
            int hour = Integer.parseInt(clock.group(1)), minute = Integer.parseInt(clock.group(2));
            int second = clock.group(3) == null ? 0 : Integer.parseInt(clock.group(3));
            int nanos = clock.group(4) == null ? 0 : Integer.parseInt((clock.group(4) + "000000000").substring(0, 9));
            if (hour > 23 || minute > 59 || second > 59 || scale < 0 || scale > 9
                || nanos % (int) Math.pow(10, 9 - scale) != 0) throw invalidFileValue(index, columnName);
            boolean zoned = sqlType == Types.TIME_WITH_TIMEZONE || "timetz".equalsIgnoreCase(typeName);
            String offset = clock.group(5);
            if (zoned != (offset != null)) throw invalidFileValue(index, columnName);
            if (offset != null && !"Z".equals(offset)) {
                int hours = Integer.parseInt(offset.substring(1, 3)), minutes = Integer.parseInt(offset.substring(4));
                if (hours > 18 || minutes > 59 || hours == 18 && minutes != 0) throw invalidFileValue(index, columnName);
            }
            LocalTime time = LocalTime.of(hour, minute, second, nanos);
            statement.setObject(index, zoned ? OffsetTime.of(time, ZoneOffset.of(offset)) : time);
            return true;
        }
        boolean numeric = sqlType == Types.BIGINT || sqlType == Types.INTEGER || sqlType == Types.SMALLINT
            || sqlType == Types.TINYINT || sqlType == Types.NUMERIC || sqlType == Types.DECIMAL
            || sqlType == Types.REAL || sqlType == Types.FLOAT || sqlType == Types.DOUBLE;
        boolean bool = sqlType == Types.BOOLEAN || (sqlType == Types.BIT && "bool".equalsIgnoreCase(typeName));
        boolean temporal = sqlType == Types.DATE || sqlType == Types.TIMESTAMP || sqlType == Types.TIMESTAMP_WITH_TIMEZONE;
        if (!numeric && !bool && !temporal) return false;
        String value = original.trim();
        if (value.isEmpty()) {
            if (!original.isEmpty()) throw invalidFileValue(index, columnName);
            statement.setNull(index, sqlType); return true;
        }
        if (numeric) {
            if (!FILE_NUMBER.matcher(value).matches()) throw invalidFileValue(index, columnName);
            BigDecimal number = new BigDecimal(value);
            BigDecimal normalized = number.stripTrailingZeros();
            if (Math.abs((long) normalized.scale()) > 32767 || (long) normalized.precision() - normalized.scale() > 32767)
                throw invalidFileValue(index, columnName);
            if (sqlType == Types.NUMERIC || sqlType == Types.DECIMAL) {
                if (precision > 0 && number.signum() != 0 && (normalized.scale() > scale || (long) normalized.precision() - normalized.scale() > (long) precision - scale))
                    throw invalidFileValue(index, columnName);
                statement.setBigDecimal(index, number);
            } else if (sqlType == Types.BIGINT || sqlType == Types.INTEGER || sqlType == Types.SMALLINT || sqlType == Types.TINYINT) {
                long minimum = sqlType == Types.BIGINT ? Long.MIN_VALUE : sqlType == Types.INTEGER ? Integer.MIN_VALUE : Short.MIN_VALUE;
                long maximum = sqlType == Types.BIGINT ? Long.MAX_VALUE : sqlType == Types.INTEGER ? Integer.MAX_VALUE : Short.MAX_VALUE;
                if (normalized.scale() > 0 || number.compareTo(BigDecimal.valueOf(minimum)) < 0 || number.compareTo(BigDecimal.valueOf(maximum)) > 0)
                    throw invalidFileValue(index, columnName);
                statement.setLong(index, number.longValueExact());
            } else if (sqlType == Types.REAL) {
                float converted = number.floatValue();
                if (!Float.isFinite(converted) || new BigDecimal(Float.toString(converted)).compareTo(number) != 0) throw invalidFileValue(index, columnName);
                statement.setFloat(index, converted);
            } else {
                double converted = number.doubleValue();
                if (!Double.isFinite(converted) || BigDecimal.valueOf(converted).compareTo(number) != 0) throw invalidFileValue(index, columnName);
                statement.setDouble(index, converted);
            }
        } else if (bool) {
            if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) throw invalidFileValue(index, columnName);
            statement.setBoolean(index, Boolean.parseBoolean(value));
        } else {
            var match = FILE_TIME.matcher(value);
            if (!match.matches()) throw invalidFileValue(index, columnName);
            int year = Integer.parseInt(match.group(1)), month = Integer.parseInt(match.group(2)), day = Integer.parseInt(match.group(3));
            int hour = match.group(4) == null ? 0 : Integer.parseInt(match.group(4));
            int minute = match.group(5) == null ? 0 : Integer.parseInt(match.group(5));
            int second = match.group(6) == null ? 0 : Integer.parseInt(match.group(6));
            int nanos = match.group(7) == null ? 0 : Integer.parseInt((match.group(7) + "000000000").substring(0, 9));
            String offset = match.group(8);
            if (year < 1 || month < 1 || month > 12 || day < 1 || day > YearMonth.of(year, month).lengthOfMonth()
                || hour > 23 || minute > 59 || second > 59) throw invalidFileValue(index, columnName);
            LocalDate date = LocalDate.of(year, month, day);
            if (sqlType == Types.DATE) {
                if (hour != 0 || minute != 0 || second != 0 || nanos != 0 || offset != null) throw invalidFileValue(index, columnName);
                statement.setObject(index, date.toString(), Types.OTHER);
            } else {
                if (scale < 0 || scale > 9 || nanos % (int) Math.pow(10, 9 - scale) != 0) throw invalidFileValue(index, columnName);
                LocalDateTime local = date.atTime(hour, minute, second, nanos);
                boolean zoned = sqlType == Types.TIMESTAMP_WITH_TIMEZONE || "timestamptz".equalsIgnoreCase(typeName);
                if (zoned) {
                    if (offset == null || match.group(4) == null) throw invalidFileValue(index, columnName);
                    if (!"Z".equals(offset)) {
                        int hours = Integer.parseInt(offset.substring(1, 3)), minutes = Integer.parseInt(offset.substring(4));
                        if (hours > 18 || minutes > 59 || (hours == 18 && minutes != 0)) throw invalidFileValue(index, columnName);
                    }
                    statement.setObject(index, OffsetDateTime.of(local, ZoneOffset.of(offset)));
                } else {
                    if (offset != null) throw invalidFileValue(index, columnName);
                    statement.setObject(index, local.toString(), Types.OTHER);
                }
            }
        }
        return true;
    }

    private static AddaxException invalidFileValue(int index) {
        return invalidFileValue(index, null, "");
    }

    private static AddaxException invalidFileValue(int index, String columnName) {
        return invalidFileValue(index, columnName, "");
    }

    private static AddaxException invalidFileValue(int index, String columnName, String detail) {
        String colLabel = (columnName != null && !columnName.trim().isEmpty()) ? "「" + columnName.trim() + "」" : "";
        String extra = detail == null ? "" : detail;
        return new FileValueMismatch(
            "FILE_VALUE_TYPE_MISMATCH：目标第" + index + "列" + colLabel + extra + "不能完整接收原值，请核对字段类型、精度或业务清洗规则");
    }

    private static final class FileValueMismatch extends AddaxException {
        private FileValueMismatch(String message) {
            super(ILLEGAL_VALUE, message);
        }
    }

    public static TaskPluginCollector completeFileCollector(TaskPluginCollector delegate, int rowIndex) {
        return new TaskPluginCollector() {
            @Override public void collectDirtyRecord(Record record, Throwable failure, String message) {
                // Upstream errors/records may contain classified original values. This data boundary reports identity only.
                throw AddaxException.asAddaxException(ILLEGAL_VALUE,
                    fileTargetWriteRejection(record, rowIndex, fileValueErrorDetail(failure)));
            }
            @Override public void collectMessage(String key, String value) { delegate.collectMessage(key, value); }
        };
    }

    private static String fileValueErrorDetail(Throwable failure) {
        String message = failure == null ? null : failure.getMessage();
        int marker = message == null ? -1 : message.indexOf("FILE_VALUE_TYPE_MISMATCH");
        return marker < 0 ? "" : "（" + message.substring(marker).trim() + "）";
    }

    private static String fileTargetWriteRejection(Record record, int rowIndex, String columnDetail) {
        Object position = rowIndex >= 0 && rowIndex < record.getColumnNumber() ? record.getColumn(rowIndex).getRawData() : null;
        String row = position instanceof Number number ? Long.toString(number.longValue()) : "未核验";
        return "FILE_TARGET_WRITE_REJECTED：原始记录" + row + "无法写入目标" + columnDetail + "，请核对字段类型或约束；本批未提交";
    }

    /**
     * S10DC-174: text values (CSV/XLSX text cells, varchar sources) bound to a PostgreSQL
     * {@code date} or {@code timestamp} (without time zone) column are sent as an untyped literal
     * and cast by PostgreSQL, so the stored value is exactly the calendar date / wall-clock time
     * written in the source.
     *
     * <p>The stock Addax path converts the text twice through {@code java.util.Date}: it parses it
     * in {@code common.column.timeZone} (core.json, {@code PRC}) and pgjdbc renders the resulting
     * {@code java.sql.Date} in the JVM default zone. With the task container on UTC every date
     * landed one day early ({@code 2026-07-28} became {@code 2026-07-27}). Binding the literal
     * removes both conversions, so the result no longer depends on the container, JVM or database
     * time zone.
     *
     * <p>{@code timestamptz} targets keep the stock binding: a text value without an offset is
     * interpreted in the JVM default zone, which the dts-addax image pins to Asia/Shanghai.
     * Non-text values (for example Excel date-formatted cells, JDBC dates) keep the stock binding;
     * readers create them in the JVM default zone and pgjdbc renders them in the same zone.
     *
     * @return {@code true} when the value was bound here
     */
    public static boolean bindTemporalLiteral(PreparedStatement preparedStatement, int columnIndex, int columnSqlType,
            String columnTypeName, Column column)
            throws SQLException
    {
        if (!isTextIntoTemporal(columnSqlType, column) || !isLiteralTemporalTypeName(columnSqlType, columnTypeName)) {
            return false;
        }
        String literal = column.asString().trim();
        if (literal.isEmpty()) {
            preparedStatement.setNull(columnIndex, columnSqlType);
        }
        else {
            preparedStatement.setObject(columnIndex, literal, Types.OTHER);
        }
        return true;
    }

    static boolean isTextIntoTemporal(int columnSqlType, Column column)
    {
        return column != null
                && column.getRawData() != null
                && column.getType() == Column.Type.STRING
                && (columnSqlType == Types.DATE || columnSqlType == Types.TIMESTAMP);
    }

    private static boolean isLiteralTemporalTypeName(int columnSqlType, String columnTypeName)
    {
        if (columnSqlType == Types.DATE) {
            return "date".equalsIgnoreCase(columnTypeName);
        }
        return "timestamp".equalsIgnoreCase(columnTypeName);
    }

    public static class Job
            extends Writer.Job
    {
        private Configuration originalConfig = null;
        private CommonRdbmsWriter.Job commonRdbmsWriterMaster;

        @Override
        public void init()
        {
            this.originalConfig = getPluginJobConf();

            String writeMode = this.originalConfig.getString(Key.WRITE_MODE);
            if (null != writeMode) {
                if (!"insert".equalsIgnoreCase(writeMode)
                        && !writeMode.startsWith("update")) {
                    throw AddaxException.asAddaxException(
                            ILLEGAL_VALUE,
                            "The writeMode should be insert or update or updateAndInsert, but not : " + writeMode);
                }
            }

            this.commonRdbmsWriterMaster = new CommonRdbmsWriter.Job(DATABASE_TYPE);
            this.commonRdbmsWriterMaster.init(this.originalConfig);
        }

        @Override
        public void prepare()
        {
            this.commonRdbmsWriterMaster.prepare(this.originalConfig);
        }

        @Override
        public List<Configuration> split(int mandatoryNumber)
        {
            return this.commonRdbmsWriterMaster.split(this.originalConfig, mandatoryNumber);
        }

        @Override
        public void post()
        {
            this.commonRdbmsWriterMaster.post(this.originalConfig);
        }

        @Override
        public void destroy()
        {
            this.commonRdbmsWriterMaster.destroy(this.originalConfig);
        }
    }

    public static class Task
            extends Writer.Task
    {
        private Configuration writerSliceConfig;
        private CommonRdbmsWriter.Task commonRdbmsWriterSlave;
        private List<Integer> hasZColumns;
        private int fileRowIndex = -1;
        private static final String HAS_Z_COLUMN = "hasZColumns";
        private static final String GEOMETRY = "geometry";

        @Override
        public void init()
        {
            this.writerSliceConfig = getPluginJobConf();
            this.commonRdbmsWriterSlave = new CommonRdbmsWriter.Task(DATABASE_TYPE)
            {
                @Override
                protected PreparedStatement fillPreparedStatement(PreparedStatement statement, Record record) throws SQLException {
                    if (!writerSliceConfig.getBool("strictFileTypes", false)) return super.fillPreparedStatement(statement, record);
                    // The upstream implementation logs Record.toString() at DEBUG; managed originals must stay out of logs.
                    try {
                        if (record.getColumnNumber() != columnNumber) throw invalidFileValue(0);
                        for (int index = 1; index <= record.getColumnNumber(); index++) {
                            int type = ((Number) resultSetMetaData.get(index).get("type")).intValue();
                            fillPreparedStatementColumnType(statement, index, type, record.getColumn(index - 1));
                        }
                    } catch (FileValueMismatch failure) {
                        var rejection = new AddaxException(ILLEGAL_VALUE,
                            fileTargetWriteRejection(record, fileRowIndex, fileValueErrorDetail(failure)));
                        rejection.initCause(failure);
                        throw rejection;
                    }
                    return statement;
                }
                @Override
                public String calcValueHolder(String columnType)
                {
                    if ("serial".equalsIgnoreCase(columnType)) {
                        return "?::INT";
                    }
                    else if ("bit".equalsIgnoreCase(columnType)) {
                        return "?::BIT VARYING";
                    }
                    else if ("bigserial".equalsIgnoreCase(columnType)) {
                        return "?::BIGINT";
                    }
                    else if ("xml".equalsIgnoreCase(columnType)) {
                        return "?::XML";
                    }
                    else if ("money".equalsIgnoreCase(columnType)) {
                        return "?::NUMERIC::MONEY";
                    }
                    else if ("bool".equalsIgnoreCase(columnType)) {
                        return "?::BOOLEAN";
                    }
                    return super.calcValueHolder(columnType);
                }

                @Override
                protected PreparedStatement fillPreparedStatementColumnType(PreparedStatement preparedStatement, int columnIndex, int columnSqlType, Column column)
                        throws SQLException
                {
                    if (column == null || column.getRawData() == null) {
                        preparedStatement.setObject(columnIndex, null);
                        return preparedStatement;
                    }

                    if (writerSliceConfig.getBool("strictFileTypes", false)) {
                        Map<String, Object> metadata = this.resultSetMetaData.get(columnIndex);
                        String colName = metadata == null ? null : Objects.toString(metadata.get("name"), null);
                        if (bindStrictFileLiteral(preparedStatement, columnIndex, colName, columnSqlType, getColumnTypeName(columnIndex),
                            ((Number) metadata.get("precision")).intValue(), ((Number) metadata.get("scale")).intValue(), column))
                            return preparedStatement;
                    }

                    if (isTextIntoTemporal(columnSqlType, column)
                            && bindTemporalLiteral(preparedStatement, columnIndex, columnSqlType, getColumnTypeName(columnIndex), column)) {
                        return preparedStatement;
                    }

                    // PostgreSQL JDBC reports bool as BIT as well. MySQL boolean-like
                    // values may arrive as LongColumn, which must never be converted to bytes.
                    if (columnSqlType == Types.BIT && "bool".equalsIgnoreCase(getColumnTypeName(columnIndex))) {
                        preparedStatement.setBoolean(columnIndex, column.asBoolean());
                        return preparedStatement;
                    }
                    if (columnSqlType == Types.BIT) {
                        preparedStatement.setString(columnIndex, bitString(column, bindingPrecisions[columnIndex]));
                        return preparedStatement;
                    }
                    else if (columnSqlType == Types.ARRAY || columnSqlType == Types.OTHER) {
                        Object rawData = column.getRawData();
                        if (Objects.isNull(rawData)) {
                            preparedStatement.setNull(columnIndex, Types.ARRAY);
                            return preparedStatement;
                        }
                        String columnTypeName = getColumnTypeName(columnIndex);
                        if (("varbit".equalsIgnoreCase(columnTypeName) || "bit varying".equalsIgnoreCase(columnTypeName))
                                && column.getType() == Column.Type.BYTES) {
                            PGobject bits = new PGobject();
                            bits.setType(columnTypeName);
                            bits.setValue(bitString(column, -1));
                            preparedStatement.setObject(columnIndex, bits, Types.OTHER);
                            return preparedStatement;
                        }
                        String pgObjectTypeName;
                        if (isArray(columnTypeName)) {
                            Optional<String> columnTypeOptional = extractArrayType(columnTypeName);
                            if (columnTypeOptional.isEmpty()) {
                                throw AddaxException.asAddaxException(ErrorCode.ILLEGAL_VALUE,
                                        "PostgreSQL array type name is illegal: " + columnTypeName);
                            }
                            else {
                                pgObjectTypeName = columnTypeOptional.get() + "[]";
                            }
                        }
                        else if (isGeometry(columnTypeName) &&
                                Objects.nonNull(hasZColumns) && hasZColumns.contains(columnIndex)) {
                            String original2D = (String) rawData;
                            pgObjectTypeName = GEOMETRY;
                            if (original2D.contains("EMPTY")) {
                                String zmEmptyGeometry = original2D.replace("EMPTY", "ZM EMPTY");
                                preparedStatement.setObject(columnIndex, zmEmptyGeometry, Types.OTHER);
                                return preparedStatement;
                            }
                        }
                        else {
                            pgObjectTypeName = columnTypeName;
                        }
                        PGobject pgObject = new PGobject();
                        pgObject.setType(pgObjectTypeName);
                        pgObject.setValue((String) rawData);
                        preparedStatement.setObject(columnIndex, pgObject, Types.OTHER);
                        return preparedStatement;
                    }
                    return super.fillPreparedStatementColumnType(preparedStatement, columnIndex, columnSqlType, column);
                }

                private String getColumnTypeName(int columnIndex)
                {
                    Map<String, Object> columnMetaMap = this.resultSetMetaData.get(columnIndex);
                    if (Objects.isNull(columnMetaMap) || columnMetaMap.isEmpty() || Objects.isNull(columnMetaMap.get("typeName"))) {
                        throw AddaxException.asAddaxException(ErrorCode.RUNTIME_ERROR,
                                "resultSetMetaData init error, please check your database data.resultSetMetaData is: "
                                        + JSON.toJSONString(resultSetMetaData));
                    }
                    return (String) columnMetaMap.get("typeName");
                }
            };

            this.commonRdbmsWriterSlave.init(this.writerSliceConfig);
            this.hasZColumns = writerSliceConfig.getList(HAS_Z_COLUMN, Integer.class);
        }

        private String bitString(Column column, int precision) throws SQLException
        {
            try {
                BigInteger value = BitUtil.toValue(column);
                return precision > 0 ? BitUtil.toBitString(value, precision) : BitUtil.toBitString(value);
            } catch (AddaxException failure) {
                throw new SQLException(failure.getMessage(), failure);
            }
        }

        private boolean isGeometry(String columnTypeName)
        {
            return columnTypeName.equals(GEOMETRY);
        }

        public boolean isArray(String columnTypeName)
        {
            if (Objects.isNull(columnTypeName)) {
                return false;
            }
            return columnTypeName.startsWith("_");
        }

        public Optional<String> extractArrayType(String columnTypeName)
        {
            if (isArray(columnTypeName)) {
                return Optional.of(columnTypeName.substring(1));
            }
            return Optional.empty();
        }

        @Override
        public void prepare()
        {
            this.commonRdbmsWriterSlave.prepare(this.writerSliceConfig);
        }

        public void startWrite(RecordReceiver recordReceiver)
        {
            TaskPluginCollector collector = super.getTaskPluginCollector();
            if (writerSliceConfig.getBool("strictFileTypes", false)) {
                List<String> columns = writerSliceConfig.getList("column", String.class);
                fileRowIndex = -1;
                for (int i = 0; i < columns.size(); i++) {
                    if ("_dts_row_number".equals(columns.get(i).replace("\"", ""))) {
                        fileRowIndex = i;
                        break;
                    }
                }
                collector = completeFileCollector(collector, fileRowIndex);
            }
            this.commonRdbmsWriterSlave.startWrite(recordReceiver, this.writerSliceConfig, collector);
        }

        @Override
        public void post()
        {
            this.commonRdbmsWriterSlave.post(this.writerSliceConfig);
        }

        @Override
        public void destroy()
        {
            this.commonRdbmsWriterSlave.destroy(this.writerSliceConfig);
        }
    }
}
