package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.*;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Exercises the generated SELECT and bounded replacement hook on PostgreSQL, separately from full dbt/container acceptance. */
@EnabledIfEnvironmentVariable(named="DTS_F3_PG_URL",matches=".+")
class ModelRunPlanCorrectionPostgresIT {
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private final UUID source=UUID.randomUUID(),model=UUID.randomUUID(),dataSource=UUID.randomUUID();
    private final DateRange november=new DateRange("event_date",LocalDate.parse("2026-11-01"),LocalDate.parse("2026-12-01"));
    private final Pattern hook=Pattern.compile("\\{\\{ config\\(pre_hook=(\"(?:\\\\.|[^\"\\\\])*\")\\) }}");
    @BeforeAll static void requireIsolatedDatabase() { assertThat(System.getenv("DTS_F3_PG_URL")).contains("/f3_"); }

    @Test void historicalAmountCorrectionsAndDeletesReplaceTheAffectedSummaryRatherThanAccumulateIt() throws Exception {
        try (Connection connection=open()) {
            connection.setAutoCommit(false);
            try {
                seed(connection);
                rebuild(connection,"corrected-2",2,100);
                assertSummary(connection,"2026-11-01","35");
                rebuild(connection,"corrected-2",2,100);
                assertSummary(connection,"2026-11-01","35");
                rebuild(connection,"deleted-3",1,100);
                assertSummary(connection,"2026-11-01","10");
                assertSummary(connection,"2026-12-01","99");
                try(var statement=connection.createStatement();var rows=statement.executeQuery("select count(*) from pg_temp.f3_summary")) {
                    assertThat(rows.next()).isTrue();assertThat(rows.getInt(1)).isEqualTo(2);
                }
            } finally { connection.rollback(); }
        }
    }

    @Test void targetBudgetFailurePreservesThePreviousSummaryAndDoesNotTouchAnotherPeriod() throws Exception {
        try (Connection connection=open()) {
            connection.setAutoCommit(false);
            try {
                seed(connection);
                try(var statement=connection.createStatement()) { statement.execute("insert into pg_temp.f3_summary values (date '2026-11-02',5)"); }
                var point=connection.setSavepoint();
                assertThatThrownBy(()->rebuild(connection,"corrected-2",2,1)).isInstanceOf(SQLException.class)
                    .hasMessageContaining("DTS_TARGET_REPLACE_BUDGET_");
                connection.rollback(point);
                assertSummary(connection,"2026-11-01","30");assertSummary(connection,"2026-11-02","5");assertSummary(connection,"2026-12-01","99");
            } finally { connection.rollback(); }
        }
    }

    private void rebuild(Connection connection,String batch,long inputRows,long maxTargetRows) throws Exception {
        var input=new InputFact(source,"v1",7,11,batch,inputRows,"pg_temp","f3_details",dataSource.toString(),null,Instant.EPOCH,InputCoverage.UNSPECIFIED);
        var request=new Request(1,Mode.BACKFILL,List.of(new SourceBatch(source,"v1",7,batch,11,null)),november,
            new Budget(100, maxTargetRows,BigDecimal.valueOf(10000),30,1),"已确认本期间全部有效明细及删除范围",true,
            new ChangeIntent(ChangeKind.VALUE_CORRECTION,List.of(november),true));
        ModelChangeImpactPolicy.requireSupported(request);
        String select="select event_date,sum(amount) as total from {{ source('pg_temp','f3_details') }} group by event_date";
        var sql=new CandidateArtifact("models/summary.sql",ModelRunPlanSqlCompiler.sha256(select),select,"MODEL","table");
        String schema="""
            version: 2
            models:
              - name: summary
                columns:
                  - name: event_date
                    data_type: date
                  - name: total
                    data_type: numeric
            """;
        var entry=new CandidateArtifactEntry(model,2,"a".repeat(64),4,"b".repeat(64),"model.dts.summary",
            List.of(sql,new CandidateArtifact("models/summary.yml",ModelRunPlanSqlCompiler.sha256(schema),schema,"MODEL",null)));
        var now=Instant.now();
        var plan=new View(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),1,"prod","warehouse",
            new Target(dataSource,connection.getCatalog(),"pg_temp","test-credential"),"c".repeat(64),"d".repeat(64),"e".repeat(64),"f".repeat(64),
            request,List.of(input),List.of(),List.of(),now,now.plusSeconds(300),null);
        var artifacts=ModelRunPlanArtifacts.attach(List.of(entry),plan,Map.of("pg_temp.f3_details",input),json,"t",UUID.randomUUID());
        String generated=artifacts.getFirst().artifacts().stream().filter(file->file.path().equals("models/summary.sql")).findFirst().orElseThrow().content();
        var matched=hook.matcher(generated);assertThat(matched.find()).isTrue();
        String delete=json.readValue(matched.group(1),String.class).replace("{{ this }}","pg_temp.f3_summary");
        String query=ModelRunPlanSqlCompiler.compile(List.of(entry),List.of(input),request).getFirst().sql();
        try(var statement=connection.createStatement()) {
            statement.execute(delete);
            statement.executeUpdate("insert into pg_temp.f3_summary "+query);
        }
    }
    private static void seed(Connection connection) throws SQLException {
        try(var statement=connection.createStatement()) {
            statement.execute("create temporary table f3_details(event_date date,amount numeric,_dts_task_id bigint,_dts_batch_id text) on commit drop");
            statement.execute("create temporary table f3_summary(event_date date,total numeric) on commit drop");
            statement.execute("insert into f3_details values (date '2026-11-01',10,7,'corrected-2'),(date '2026-11-01',25,7,'corrected-2'),(date '2026-11-01',10,7,'deleted-3')");
            statement.execute("insert into f3_summary values (date '2026-11-01',30),(date '2026-12-01',99)");
        }
    }
    private static void assertSummary(Connection connection,String date,String expected) throws SQLException {
        try(var statement=connection.prepareStatement("select total from pg_temp.f3_summary where event_date=?::date")) {
            statement.setString(1,date);
            try(var rows=statement.executeQuery()) { assertThat(rows.next()).isTrue();assertThat(rows.getBigDecimal(1)).isEqualByComparingTo(expected);assertThat(rows.next()).isFalse(); }
        }
    }
    private static Connection open() throws SQLException { return DriverManager.getConnection(System.getenv("DTS_F3_PG_URL"),System.getenv("DTS_F3_PG_USER"),System.getenv("DTS_F3_PG_PASSWORD")); }
}
