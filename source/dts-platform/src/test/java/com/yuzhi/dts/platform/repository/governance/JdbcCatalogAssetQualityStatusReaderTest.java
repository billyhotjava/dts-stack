package com.yuzhi.dts.platform.repository.governance;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.service.catalog.CatalogAssetQualityStatusReader.QualityStatus;
import com.yuzhi.dts.platform.service.governance.QualityExecutionOutcome;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class JdbcCatalogAssetQualityStatusReaderTest {

    @Test
    void readsTheBusinessOutcomeOfEachLatestFormalCheckIncludingLegacyRuns() {
        try (var postgres = new PostgreSQLContainer<>("postgres:17.6")) {
            postgres.start();
            var jdbc = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
            jdbc.execute("""
                create table gov_quality_run(id uuid, dataset_id uuid, status text, trigger_type text,
                    metrics_json jsonb, error_category text, failing_row_count integer, rows_total integer,
                    finished_at timestamp, started_at timestamp, scheduled_at timestamp, created_date timestamp)
                """);
            var unknown = UUID.randomUUID();
            var violated = UUID.randomUUID();
            var passed = UUID.randomUUID();
            var pending = UUID.randomUUID();
            var legacyViolation = UUID.randomUUID();
            var legacyFailure = UUID.randomUUID();
            String insert = """
                insert into gov_quality_run(id,dataset_id,status,trigger_type,metrics_json,error_category,created_date)
                values(gen_random_uuid(),?,?,?,?::jsonb,?,now())
                """;
            jdbc.update(insert, unknown, "FAILED", "MANUAL", QualityExecutionOutcome.unknown("TIMEOUT").json(), "TIMEOUT");
            var partial = new QualityExecutionOutcome(1, "VIOLATION", "FAILED", "UNAVAILABLE", 2L, List.of());
            jdbc.update(insert, violated, "FAILED", "MANUAL", partial.json(), "EXECUTION_ERROR");
            jdbc.update(insert, passed, "SUCCEEDED", "MANUAL", null, null);
            jdbc.update(insert, passed, "FAILED", "DRY_RUN", null, "QUALITY_VIOLATION");
            jdbc.update(insert, pending, "RUNNING", "MANUAL", null, null);
            jdbc.update(insert, legacyViolation, "FAILED", "MANUAL", null, "QUALITY_VIOLATION");
            jdbc.update(insert, legacyFailure, "FAILED", "MANUAL", null, "CONNECTION_ERROR");

            var results = new JdbcCatalogAssetQualityStatusReader(jdbc)
                .readLatest(List.of(unknown, violated, passed, pending, legacyViolation, legacyFailure));
            assertThat(results.get(unknown).status()).isEqualTo(QualityStatus.UNKNOWN);
            assertThat(results.get(violated).status()).isEqualTo(QualityStatus.FAILED);
            assertThat(results.get(passed).status()).isEqualTo(QualityStatus.PASSED);
            assertThat(results.get(pending).status()).isEqualTo(QualityStatus.RUNNING);
            assertThat(results.get(legacyViolation).status()).isEqualTo(QualityStatus.FAILED);
            assertThat(results.get(legacyFailure).status()).isEqualTo(QualityStatus.UNKNOWN);
        }
    }
}
