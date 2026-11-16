package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Executes compiled staging SQL only against isolated QA temporary data, never a product table. */
@EnabledIfEnvironmentVariable(named="DTS_F3_PG_URL",matches=".+")
class ModelDateTextParserPostgresIT {
    record Sample(String raw,String expected) {}
    @BeforeAll
    static void requireQaDatabase() {
        assertThat(System.getenv("DTS_F3_PG_URL")).contains("/f3_");
    }
    private static Map<Integer,String> execute(Object expression,List<Sample> samples,boolean bareSource) throws Exception {
        var base=ModelDateTextParserTest.projection(expression);
        var mappings=base.fieldMappings().stream().map(m -> m.targetField().equals("row_id") && bareSource
            ? new ModelLifecycleContract.FieldMapping("value","row_id") : m).toList();
        var projection=new ModelSpecCompilerProjection.ImplementationProjection(base.model(),base.tenantId(),base.modelChecksum(),
            base.implementationRevision(),base.implementationChecksum(),base.dbtUniqueId(),base.inputMode(),base.inputs(),
            mappings,base.settings(),base.materialization(),base.typedFields());
        String sql=ModelingDbtCompiler.compile(projection).files().get("stg_payment.sql")
            .replace("{{ config(materialized='ephemeral') }}","")
            .replace("{{ ref('stg_payment') }}","pg_temp.dts_date_parser_input");
        try(Connection connection=DriverManager.getConnection(System.getenv("DTS_F3_PG_URL"),
            System.getenv("DTS_F3_PG_USER"),System.getenv("DTS_F3_PG_PASSWORD"))) {
            connection.setAutoCommit(false);
            try {
                String rawColumn=bareSource?"value":"row_id";
                try(var statement=connection.createStatement()) {
                    statement.execute("set local datestyle to 'ISO, DMY'");
                    statement.execute("create temporary table dts_date_parser_input(record_id integer,amount numeric,batch_time timestamp,"+rawColumn+" text) on commit drop");
                }
                try(var insert=connection.prepareStatement("insert into dts_date_parser_input values (?,1,timestamp '2026-11-16 00:00:00',?)")) {
                    for(int i=0;i<samples.size();i++) {
                        insert.setInt(1,i);insert.setString(2,samples.get(i).raw());insert.addBatch();
                    }
                    insert.executeBatch();
                }
                Map<Integer,String> result=new LinkedHashMap<>();
                try(var statement=connection.createStatement();var rows=statement.executeQuery(
                    "select record_id,row_id from ("+sql+") parsed order by record_id")) {
                    while(rows.next())result.put(rows.getInt(1),rows.getString(2));
                }
                assertThat(result).hasSize(samples.size());
                for(int i=0;i<samples.size();i++)assertThat(result.get(i)).as("sample %s",i).isEqualTo(samples.get(i).expected());
                try(var statement=connection.createStatement();var rows=statement.executeQuery(
                    "select "+rawColumn+" from dts_date_parser_input order by record_id")) {
                    for(var sample:samples) {assertThat(rows.next()).isTrue();assertThat(rows.getString(1)).isEqualTo(sample.raw());}
                }
                return result;
            } finally {connection.rollback();}
        }
    }
    @Test
    void parsesRealCalendarDatesAndLeavesInvalidRowsNullWithoutChangingSourceValues() throws Exception {
        execute(ModelDateTextParserTest.expression("AUTO_YMD"),List.of(
            new Sample("2026-11-16","2026-11-16"),new Sample("2026/11/16","2026-11-16"),
            new Sample("20261116","2026-11-16"),new Sample(" 2026-11-16 ","2026-11-16"),
            new Sample("2000-02-29","2000-02-29"),new Sample("2024-02-29","2024-02-29"),
            new Sample("1900-02-29",null),new Sample("2023-02-29",null),new Sample("2026-04-31",null),
            new Sample("2026-13-01",null),new Sample("2026-00-01",null),new Sample("2026-01-32",null),
            new Sample("2026-01-00",null),new Sample("0000-01-01",null),new Sample("0001-01-01","0001-01-01"),
            new Sample("9999-12-31","9999-12-31"),new Sample("11/16/2026",null),new Sample("2026/1/1",null),
            new Sample("2026-11/16",null),new Sample("2026年11月16日",null),new Sample("待确认",null),
            new Sample("O'Reilly",null),new Sample("",null),new Sample("   ",null),new Sample(null,null),
            new Sample("2026-11-16\n",null),new Sample("\t2026-11-16",null)),false);
    }
    @ParameterizedTest
    @CsvSource({"YYYY-MM-DD,2026-11-16,2026/11/16","YYYY/MM/DD,2026/11/16,20261116","YYYYMMDD,20261116,2026-11-16"})
    void appliesOnlyTheExplicitlySelectedFormat(String format,String accepted,String rejected) throws Exception {
        execute(ModelDateTextParserTest.expression(format),List.of(new Sample(accepted,"2026-11-16"),new Sample(rejected,null)),false);
    }
    @Test
    void nestedParsersDoNotCaptureAnUnqualifiedSourceColumnWithTheSameLocalName() throws Exception {
        Object expression=ModelTextCleaningCompilationTest.input();
        for(int i=0;i<8;i++)expression=ModelTextCleaningCompilationTest.call("PARSE_DATE",expression,
            ModelTextCleaningCompilationTest.literal("AUTO_YMD"));
        execute(expression,List.of(new Sample("2026/11/16","2026-11-16"),new Sample("not-a-date",null)),true);
    }
}
