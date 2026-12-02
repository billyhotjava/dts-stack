package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class IncrementalWatermarkTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PG_URL = "jdbc:postgresql://localhost:5432/src";
    private static final String MYSQL_URL = "jdbc:mysql://localhost:3306/src";
    private static final String ORACLE_URL = "jdbc:oracle:thin:@localhost:1521:orcl";
    private static final String KINGBASE_URL = "jdbc:kingbase8://localhost:54321/erp";
    private static final String OPENGAUSS_URL = "jdbc:opengauss://localhost:5432/dw";

    @Test
    void normalizesIso8601UtcAndAsiaShanghaiTimestampsWithoutJvmDefaultTimezoneBias() {
        // Equivalent UTC and Asia/Shanghai instants normalize to the exact same canonical UTC ISO-8601 string
        assertThat(IncrementalWatermarkSql.normalizeWatermark("timestamptz", "2026-10-01T08:00:00+08:00", "Asia/Shanghai"))
            .isEqualTo("2026-10-01T00:00:00Z");
        assertThat(IncrementalWatermarkSql.normalizeWatermark("timestamptz", "2026-10-01 08:00:00+08", "Asia/Shanghai"))
            .isEqualTo("2026-10-01T00:00:00Z");
        assertThat(IncrementalWatermarkSql.normalizeWatermark("timestamptz", "2026-10-01 08:00:00 +0800", "Asia/Shanghai"))
            .isEqualTo("2026-10-01T00:00:00Z");
        assertThat(IncrementalWatermarkSql.normalizeWatermark("timestamptz", "2026-10-01T00:00:00Z", "UTC"))
            .isEqualTo("2026-10-01T00:00:00Z");
        assertThat(IncrementalWatermarkSql.normalizeWatermark("timestamptz", "2026-10-01 08:00:00", "Asia/Shanghai"))
            .isEqualTo("2026-10-01T00:00:00Z");

        // Local datetime converts UTC instants cleanly into Asia/Shanghai wall-clock time
        assertThat(IncrementalWatermarkSql.normalizeWatermark("datetime", "2026-10-01T00:00:00Z", "Asia/Shanghai"))
            .isEqualTo("2026-10-01T08:00:00");
        assertThat(IncrementalWatermarkSql.normalizeWatermark("datetime", "2026-10-01", "Asia/Shanghai"))
            .isEqualTo("2026-10-01T00:00:00");

        // Backfill instant at Asia/Shanghai midnight maps to exact local date
        assertThat(IncrementalWatermarkSql.fromInstant("date", Instant.parse("2026-09-30T16:00:00Z"), "Asia/Shanghai"))
            .isEqualTo("2026-10-01");
        assertThatThrownBy(() ->
            IncrementalWatermarkSql.fromInstant("date", Instant.parse("2026-10-01T00:00:00Z"), "Asia/Shanghai")
        ).hasMessageContaining("INCREMENTAL_DATE_BOUNDARY_REQUIRED");
    }

    @Test
    void comparesSemanticWatermarksAcrossOffsetsAndNumericScales() {
        assertThat(IncrementalWatermarkSql.compareWatermarks(
            "timestamptz", "2026-10-01T08:00:00+08:00", "2026-10-01T00:00:00Z", "Asia/Shanghai"
        )).isZero();
        assertThat(IncrementalWatermarkSql.compareWatermarks(
            "timestamptz", "2026-10-01T08:00:01+08:00", "2026-10-01T00:00:00Z", "Asia/Shanghai"
        )).isPositive();
        assertThat(IncrementalWatermarkSql.compareWatermarks(
            "timestamptz", "2026-10-01T07:59:59+08:00", "2026-10-01T00:00:00Z", "Asia/Shanghai"
        )).isNegative();

        assertThat(IncrementalWatermarkSql.compareWatermarks(
            "datetime", "2026-10-01T00:00:00Z", "2026-10-01 08:00:00", "Asia/Shanghai"
        )).isZero();
        assertThat(IncrementalWatermarkSql.compareWatermarks("number", "100", "20", null)).isPositive();
        assertThat(IncrementalWatermarkSql.compareWatermarks("number", "10.00", "10", null)).isZero();
    }

    @Test
    void replayLowerHandlesShortOffsetAndUtcToAsiaShanghaiLookback() throws Exception {
        var policyNode = MAPPER.createObjectNode()
            .put("strategy", "bounded_replay")
            .put("sourceContractConfirmed", true)
            .put("lookbackSeconds", 300);
        policyNode.putArray("keyColumns").add("id");
        IncrementalReplayPolicy policy = IncrementalReplayPolicy.from(policyNode, "timestamptz");

        assertThat(policy.keys()).isEqualTo(List.of("id"));
        assertThat(policy.lower("2026-10-01 08:05:00+08", "timestamptz", "Asia/Shanghai"))
            .isEqualTo("2026-10-01T00:00:00Z");
        assertThat(policy.lower("2026-10-01T00:05:00Z", "datetime", "Asia/Shanghai"))
            .isEqualTo("2026-10-01T08:00:00");
        assertThat(policy.lower("2026-10-01", "datetime", "Asia/Shanghai"))
            .isEqualTo("2026-09-30T23:55:00");
    }

    @Test
    void buildsBoundaryInclusiveAndDeterministicTieBreakerPredicatesWithoutSkippingSameTimestampRows() {
        // 1. Bounded replay with PK upsert dedup uses inclusive >=
        String inclusive = IncrementalWatermarkSql.buildLowerBoundPredicate(
            "updated_at", "timestamptz", "2026-10-01T08:00:00+08:00", "Asia/Shanghai", PG_URL,
            true, null, null, null
        );
        assertThat(inclusive).isEqualTo("updated_at >= TIMESTAMPTZ '2026-10-01 08:00:00.000000+08:00'");

        // 2. Deterministic composite cursor tie-breaker prevents skipping same-timestamp rows without re-reading old rows
        String composite = IncrementalWatermarkSql.buildLowerBoundPredicate(
            "updated_at", "datetime", "2026-10-01T00:00:00Z", "Asia/Shanghai", MYSQL_URL,
            false, "id", "number", "4201"
        );
        assertThat(composite).isEqualTo(
            "(updated_at > CAST('2026-10-01 08:00:00.000000' AS DATETIME(6)) "
                + "OR (updated_at = CAST('2026-10-01 08:00:00.000000' AS DATETIME(6)) AND id > 4201))"
        );

        // 3. Legacy strict append-only preserves >
        String strict = IncrementalWatermarkSql.buildLowerBoundPredicate(
            "updated_at", "datetime", "2026-10-01T08:00:00", "Asia/Shanghai", ORACLE_URL,
            false, null, null, null
        );
        assertThat(strict).isEqualTo("updated_at > TO_TIMESTAMP('2026-10-01 08:00:00.000000000','YYYY-MM-DD HH24:MI:SS.FF9')");

        // 4. Rejects SQL-injection attempt in tie-breaker column name
        assertThatThrownBy(() -> IncrementalWatermarkSql.buildLowerBoundPredicate(
            "updated_at", "datetime", "2026-10-01T08:00:00", "Asia/Shanghai", PG_URL,
            false, "id; DROP TABLE x", "number", "1"
        )).hasMessageContaining("INCREMENTAL_TIE_BREAKER_INVALID");
    }

    @Test
    void rejectsMysqlTimestamptzAndExcessiveTimestampPrecision() {
        assertThatThrownBy(() -> IncrementalWatermarkSql.validate("timestamptz", "Asia/Shanghai", MYSQL_URL))
            .hasMessageContaining("INCREMENTAL_MYSQL_ZONE_UNSUPPORTED");
        assertThatThrownBy(() ->
            IncrementalWatermarkSql.literal("datetime", "2026-10-01T08:00:00.000000123", "Asia/Shanghai", PG_URL)
        ).hasMessageContaining("INCREMENTAL_PRECISION_UNSUPPORTED");
    }

    @Test
    void supportsKingbaseAndOpenGaussWithPostgresCompatibleWatermarkSql() {
        for (String url : List.of(KINGBASE_URL, OPENGAUSS_URL)) {
            IncrementalWatermarkSql.validate("datetime", "Asia/Shanghai", url);
            IncrementalWatermarkSql.validate("timestamptz", "Asia/Shanghai", url);
            IncrementalWatermarkSql.validate("date", "Asia/Shanghai", url);
            IncrementalWatermarkSql.validate("number", null, url);

            assertThat(IncrementalWatermarkSql.literal("datetime", "2026-10-01T08:00:00", "Asia/Shanghai", url))
                .isEqualTo("TIMESTAMP '2026-10-01 08:00:00.000000'");
            assertThat(IncrementalWatermarkSql.literal("timestamptz", "2026-10-01T08:00:00+08:00", "Asia/Shanghai", url))
                .isEqualTo("TIMESTAMPTZ '2026-10-01 08:00:00.000000+08:00'");
            assertThat(IncrementalWatermarkSql.literal("date", "2026-10-01", "Asia/Shanghai", url))
                .isEqualTo("DATE '2026-10-01'");
            assertThat(
                IncrementalWatermarkSql.buildLowerBoundPredicate(
                    "updated_at",
                    "datetime",
                    "2026-10-01T08:00:00",
                    "Asia/Shanghai",
                    url,
                    false,
                    "id",
                    "number",
                    "99"
                )
            ).isEqualTo(
                "(updated_at > TIMESTAMP '2026-10-01 08:00:00.000000' "
                    + "OR (updated_at = TIMESTAMP '2026-10-01 08:00:00.000000' AND id > 99))"
            );
        }
    }
}
