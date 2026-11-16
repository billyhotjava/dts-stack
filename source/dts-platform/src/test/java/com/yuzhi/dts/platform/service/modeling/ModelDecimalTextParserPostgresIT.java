package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named="DTS_F3_PG_URL",matches=".+")
class ModelDecimalTextParserPostgresIT {
    record Sample(String raw,String expected) {}
    @BeforeAll static void requireQaDatabase() {
        assertThat(System.getenv("DTS_F3_PG_URL")).contains("/f3_");
    }
    private static void execute(Object expression,String type,List<Sample> samples,boolean bareSource) throws Exception {
        var base=ModelDecimalTextParserTest.projection(expression,type);
        var mappings=base.fieldMappings().stream().map(m->m.targetField().equals("row_id") && bareSource
            ?new ModelLifecycleContract.FieldMapping("value","row_id"):m).toList();
        var projection=new ModelSpecCompilerProjection.ImplementationProjection(base.model(),base.tenantId(),base.modelChecksum(),
            base.implementationRevision(),base.implementationChecksum(),base.dbtUniqueId(),base.inputMode(),base.inputs(),
            mappings,base.settings(),base.materialization(),base.typedFields());
        String sql=ModelingDbtCompiler.compile(projection).files().get("stg_payment.sql")
            .replace("{{ config(materialized='ephemeral') }}","")
            .replace("{{ ref('stg_payment') }}","pg_temp.dts_decimal_parser_input");
        try(Connection c=DriverManager.getConnection(System.getenv("DTS_F3_PG_URL"),
            System.getenv("DTS_F3_PG_USER"),System.getenv("DTS_F3_PG_PASSWORD"))) {
            c.setAutoCommit(false);
            try {
                String rawColumn=bareSource?"value":"row_id";
                try(var s=c.createStatement()) {
                    s.execute("create temporary table dts_decimal_parser_input(record_id integer,amount numeric,batch_time timestamp,"+rawColumn+" text) on commit drop");
                }
                try(var s=c.prepareStatement("insert into dts_decimal_parser_input values (?,1,timestamp '2026-11-16 00:00:00',?)")) {
                    for(int i=0;i<samples.size();i++){s.setInt(1,i);s.setString(2,samples.get(i).raw());s.addBatch();}
                    s.executeBatch();
                }
                try(var s=c.createStatement();var rows=s.executeQuery("select row_id from ("+sql+") parsed order by record_id")) {
                    for(var sample:samples){assertThat(rows.next()).isTrue();assertThat(rows.getString(1)).as("value %s",sample.raw()).isEqualTo(sample.expected());}
                    assertThat(rows.next()).isFalse();
                }
                try(var s=c.createStatement();var rows=s.executeQuery("select "+rawColumn+" from dts_decimal_parser_input order by record_id")) {
                    for(var sample:samples){assertThat(rows.next()).isTrue();assertThat(rows.getString(1)).isEqualTo(sample.raw());}
                }
            } finally {c.rollback();}
        }
    }
    @Test void parsesGroupedAmountsExactlyAndLeavesMalformedValuesNull() throws Exception {
        execute(ModelDecimalTextParserTest.expression("COMMA_GROUPED"),"STRING",List.of(
            new Sample("12340.50","12340.50"),new Sample("12,340.50","12340.50"),
            new Sample(" +0012,340.50 ",null),new Sample("+12,340.50","12340.50"),
            new Sample("-12,340.50","-12340.50"),new Sample("000012.30","12.30"),
            new Sample("0","0"),new Sample("-0.00","0.00"),new Sample(" 12.50 ","12.50"),
            new Sample("1,23",null),new Sample("1234,567",null),new Sample("1,234,56",null),
            new Sample("待确认",null),new Sample("NaN",null),new Sample("Infinity",null),new Sample("1e3",null),
            new Sample("12%",null),new Sample("￥12",null),new Sample("(12.30)",null),
            new Sample("1.",null),new Sample(".5",null),new Sample("--1",null),
            new Sample("1\\'2",null),new Sample("",null),new Sample(" ",null),new Sample(null,null),
            new Sample("12\n",null),new Sample("\t12",null)),false);
    }
    @Test void plainFormatRejectsCommaAndEnforcesCompilerDigitBoundsWithoutRounding() throws Exception {
        execute(ModelDecimalTextParserTest.expression("PLAIN"),"NUMERIC",List.of(
            new Sample("12,340.50",null),new Sample("12340.50","12340.50"),
            new Sample("9".repeat(38),"9".repeat(38)),new Sample("9".repeat(39),null),
            new Sample("0."+"1".repeat(18),"0."+"1".repeat(18)),new Sample("0."+"1".repeat(19),null),
            new Sample("0".repeat(257),null),new Sample("0".repeat(200)+"1.23","1.23")),false);
    }
    @Test void targetPrecisionAndScaleRejectOverflowInsteadOfRoundingOrTruncating() throws Exception {
        execute(ModelDecimalTextParserTest.expression("COMMA_GROUPED"),"NUMERIC(6,2)",List.of(
            new Sample("1,234.56","1234.56"),new Sample("12345.67",null),new Sample("1234.567",null),
            new Sample("0.001",null),new Sample("1.230",null),new Sample("00001.23","1.23"),
            new Sample("-9999.99","-9999.99"),new Sample("10000",null)),false);
    }
    @Test void eightNestedParsersKeepTheBareValueSourceAndSameExactResult() throws Exception {
        Object node=ModelTextCleaningCompilationTest.input();
        for(int i=0;i<8;i++)node=ModelTextCleaningCompilationTest.call("PARSE_DECIMAL",node,
            ModelTextCleaningCompilationTest.literal("COMMA_GROUPED"));
        execute(node,"STRING",List.of(new Sample("12,340.50","12340.50"),new Sample("1,23",null)),true);
    }
}
