package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A nullable scalar normalization is not a successful compiled model: non-null invalid input must be rejected. */
final class ModelParserPostgresAssertions {
    record Sample(String raw,String expected) {}
    private ModelParserPostgresAssertions() {}
    static Map<Integer,String> samples(Connection connection,String table,String rawColumn,String compiled,String nullableSql,
        List<Sample> samples,String marker) throws Exception {
        Map<Integer,String> normalized=new LinkedHashMap<>();
        for (int index=0;index<samples.size();index++) {
            var sample=samples.get(index);
            try(var insert=connection.prepareStatement("insert into "+table+" values (?,1,timestamp '2026-11-16 00:00:00',?)")) {
                insert.setInt(1,index);insert.setString(2,sample.raw());insert.executeUpdate();
            }
            try(var query=connection.prepareStatement("select "+nullableSql)) {
                query.setString(1,sample.raw());query.setQueryTimeout(5);
                try(var rows=query.executeQuery()) {
                    assertThat(rows.next()).isTrue();normalized.put(index,rows.getString(1));
                    assertThat(rows.getString(1)).as("normalization sample %s",index).isEqualTo(sample.expected());
                }
            }
            if (sample.raw()!=null && sample.expected()==null) {
                var point=connection.setSavepoint();
                SQLException rejected=catchThrowableOfType(()->compiled(connection,compiled),SQLException.class);
                assertThat((Throwable)rejected).as("non-null invalid input must fail the model").isNotNull();
                assertThat(rejected.getSQLState()).startsWith("22");assertThat(rejected.getMessage()).contains(marker);
                connection.rollback(point);connection.releaseSavepoint(point);
            } else assertThat(compiled(connection,compiled)).isEqualTo(sample.expected());
            try(var query=connection.createStatement();var rows=query.executeQuery("select "+rawColumn+" from "+table)) {
                assertThat(rows.next()).isTrue();assertThat(rows.getString(1)).isEqualTo(sample.raw());assertThat(rows.next()).isFalse();
            }
            try(var clear=connection.createStatement()) { clear.executeUpdate("delete from "+table); }
        }
        return normalized;
    }
    private static String compiled(Connection connection,String sql) throws SQLException {
        try(var query=connection.createStatement()) {
            query.setQueryTimeout(5);
            try(var rows=query.executeQuery("select row_id from ("+sql+") parsed")) {
                assertThat(rows.next()).isTrue();String value=rows.getString(1);assertThat(rows.next()).isFalse();return value;
            }
        }
    }
    static String nullable(Object expression,String kind,String type) {
        Map<?,?> node=(Map<?,?>)expression;
        if ("INPUT".equals(node.get("kind"))) return "cast(? as text)";
        List<?> args=(List<?>)node.get("arguments");
        String value=nullable(args.getFirst(),kind,type),format=(String)((Map<?,?>)args.get(1)).get("value");
        return "DATE".equals(kind) ? ModelDateTextParser.render(value,format) : ModelDecimalTextParser.render(value,format,type);
    }
}
