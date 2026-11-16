package com.yuzhi.dts.platform.service.modeling;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;

/** Diagnoses type conversion in the same read-only snapshot; probes never disclose original values. */
final class ModelNodePreviewDiagnostics {
    private ModelNodePreviewDiagnostics() {}
    record Field(String name,String sourceField,String sql) {}
    record Step(String id,String inputSql,List<Field> fields) {}
    record BadRow(String stepId,String field,String code,List<Map<String,Object>> sourceRows) {}
    record Result(String status,List<BadRow> badRows) {}

    static Result inspect(Connection connection,List<Step> steps,boolean masked,IntSupplier remaining,
        Consumer<Statement> executing,Function<String,List<Map<String,Object>>> sourceRefs) throws SQLException {
        var bad=new ArrayList<BadRow>();int probes=0;
        for(var step:steps) {
            var records=new ArrayList<Map<String,String>>();
            var point=connection.setSavepoint();
            try(var statement=connection.createStatement()) {
                executing.accept(statement);statement.setQueryTimeout(remaining.getAsInt());
                try(var rows=statement.executeQuery(step.inputSql())) {
                    var columns=rows.getMetaData();int bytes=0;
                    while(rows.next() && records.size()<20) {
                        var record=new LinkedHashMap<String,String>();
                        for(int i=1;i<=columns.getColumnCount();i++) {
                            String value=rows.getString(i);
                            if(value!=null) bytes+=value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                            if(bytes>1024*1024) return new Result("BUDGET_LIMIT",List.copyOf(bad));
                            record.put(columns.getColumnLabel(i),value);
                        }
                        records.add(record);
                    }
                }
            } catch(SQLException unavailable) {
                connection.rollback(point);
                if(unavailable.getSQLState()==null || !unavailable.getSQLState().startsWith("22")) throw unavailable;
                // An earlier transform already fails. It is diagnosed from its own necessary parent.
                continue;
            } finally { connection.releaseSavepoint(point); }
            for(var row:records) for(var field:step.fields()) {
                if(++probes>200 || bad.size()>=20) return new Result("BUDGET_LIMIT",List.copyOf(bad));
                var probe=connection.setSavepoint();
                try(var statement=connection.prepareStatement(field.sql())) {
                    executing.accept(statement);statement.setQueryTimeout(remaining.getAsInt());
                    statement.setString(1,row.get(field.sourceField()));
                    try(var result=statement.executeQuery()) { if(!result.next()) throw new SQLException("Conversion probe returned no row"); }
                } catch(SQLException conversion) {
                    connection.rollback(probe);
                    if(conversion.getSQLState()==null || !conversion.getSQLState().startsWith("22")) throw conversion;
                    var refs=masked?List.<Map<String,Object>>of():sourceRefs.apply(row.get(ModelTransformPipelineSqlRenderer.TRACE_COLUMN));
                    bad.add(new BadRow(step.id(),field.name(),reasonCode(conversion),refs));
                } finally { connection.releaseSavepoint(probe); }
            }
            if(!bad.isEmpty()) return new Result("SAMPLE_DIAGNOSED",List.copyOf(bad));
        }
        return new Result("UNLOCATED",List.copyOf(bad));
    }

    static String reasonCode(SQLException failure) {
        String message=failure.getMessage();
        if(message!=null) for(String kind:List.of("DATE","DECIMAL","TIMESTAMP")) {
            if(message.contains("DTS_PARSE_"+kind+"_INVALID_")) return "MODEL_PARSE_"+kind+"_INVALID";
        }
        if(message!=null) for(String kind:List.of("DEDUP","WINDOW")) {
            if(message.contains("DTS_"+kind+"_ORDER_CONFLICT_")) return "MODEL_"+kind+"_ORDER_CONFLICT";
        }
        if(message!=null) for(String kind:List.of("UNMATCHED","MISSING")) {
            if(message.contains("DTS_REFERENCE_CODE_"+kind+"_")) return "MODEL_REFERENCE_CODE_"+kind;
        }
        return "TYPE_CONVERSION_FAILED";
    }
}
