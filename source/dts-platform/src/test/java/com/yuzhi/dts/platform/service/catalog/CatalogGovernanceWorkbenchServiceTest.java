package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CatalogGovernanceWorkbenchServiceTest {

    private static final UUID MODEL_ID = UUID.fromString("30000000-0000-0000-0000-000000000001");

    @Test
    void exposesTerminalSemanticDeliveryFailuresThroughTheExistingGovernanceIssueReadModel() {
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        CatalogGovernanceWorkbenchService service = new CatalogGovernanceWorkbenchService(
            jdbc,
            mock(CatalogClassificationService.class),
            mock(CatalogLifecycleProjectionService.class),
            mock(CatalogLifecycleControlService.class),
            mock(CatalogClassificationPropagationService.class)
        );

        List<CatalogGovernanceWorkbenchService.GovernanceIssueView> issues = service.governanceIssues(500);

        assertThat(issues).singleElement().satisfies(issue -> {
            assertThat(issue.issueType()).isEqualTo("SEMANTIC_DELIVERY");
            assertThat(issue.status()).isEqualTo("SYNC_FAILED");
            assertThat(issue.repairRoute())
                .isEqualTo("/modeling/models/" + MODEL_ID + "?activeStage=logical&tab=design");
        });
        assertThat(jdbc.sql())
            .contains("from modeling_catalog_model_serving_projection")
            .contains("sync_status='SYNC_FAILED' and next_sync_at is null");
        assertThat(jdbc.limit()).isEqualTo(200);
    }

    @Test
    void aggregatesPendingApprovalsAcrossLegacyRequestsControlActionsAndIngestionStorage() {
        UUID reqId = UUID.fromString("40000000-0000-0000-0000-000000000002");
        PendingRecordingJdbcTemplate jdbc = new PendingRecordingJdbcTemplate(reqId);
        CatalogGovernanceWorkbenchService service = new CatalogGovernanceWorkbenchService(
            jdbc,
            mock(CatalogClassificationService.class),
            mock(CatalogLifecycleProjectionService.class),
            mock(CatalogLifecycleControlService.class),
            mock(CatalogClassificationPropagationService.class)
        );

        List<CatalogGovernanceWorkbenchService.PendingLifecycleRequestView> rows = service.pendingLifecycleRequests("D01", 50);

        assertThat(jdbc.sql())
            .contains("from catalog_lifecycle_request")
            .contains("from catalog_lifecycle_control_action")
            .contains("a.expires_at > current_timestamp")
            .contains("from ingestion_storage_approval_request")
            .contains("(?::varchar is null or coalesce(r.owner_dept, d.owner_dept) = ?)")
            .contains("(?::varchar is null or coalesce(a.requester_dept, d.owner_dept) = ?)")
            .contains("(?::varchar is null or s.owner_dept = ?)");
        assertThat(rows).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(reqId);
            assertThat(item.sourceKind()).isEqualTo("INGESTION_STORAGE");
            assertThat(item.requestType()).isEqualTo("INGESTION_STORAGE");
            assertThat(item.taskId()).isEqualTo(77L);
            assertThat(item.targetTable()).isEqualTo("ods.ods_orders");
        });

        List<CatalogGovernanceWorkbenchService.PendingLifecycleRequestView> instituteRows =
            service.pendingLifecycleRequests(null, 50);
        assertThat(instituteRows).hasSize(1);
        assertThat(jdbc.args()).containsExactly(null, null, null, null, null, null, 50);
    }

    private static final class PendingRecordingJdbcTemplate extends JdbcTemplate {

        private final UUID id;
        private String sql;
        private Object[] args;

        private PendingRecordingJdbcTemplate(UUID id) {
            this.id = id;
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            this.sql = sql;
            this.args = args;
            ResultSet row = mock(ResultSet.class);
            try {
                when(row.getObject("id", UUID.class)).thenReturn(id);
                when(row.getObject("dataset_id", UUID.class)).thenReturn(null);
                when(row.getString("dataset_name")).thenReturn("订单接入 · ods.ods_orders");
                when(row.getString("owner_dept")).thenReturn("D01");
                when(row.getString("request_type")).thenReturn("INGESTION_STORAGE");
                when(row.getString("status")).thenReturn("PENDING");
                when(row.getString("previous_lifecycle_status")).thenReturn("UNAPPROVED");
                when(row.getString("requested_lifecycle_status")).thenReturn("STORAGE_APPROVED");
                when(row.getString("notes")).thenReturn("生产首期入湖");
                when(row.getString("created_by")).thenReturn("alice");
                when(row.getTimestamp("created_date")).thenReturn(Timestamp.from(Instant.parse("2026-12-05T00:00:00Z")));
                when(row.getString("source_kind")).thenReturn("INGESTION_STORAGE");
                when(row.getObject("task_id")).thenReturn(77L);
                when(row.getString("target_table")).thenReturn("ods.ods_orders");
                when(row.getString("effective_level")).thenReturn(null);
                return List.of(rowMapper.mapRow(row, 0));
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        }

        private String sql() {
            return sql;
        }

        private Object[] args() {
            return args;
        }
    }

    private static final class RecordingJdbcTemplate extends JdbcTemplate {

        private String sql;
        private int limit;

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            this.sql = sql;
            this.limit = (Integer) args[0];
            ResultSet row = mock(ResultSet.class);
            try {
                when(row.getString("issue_type")).thenReturn("SEMANTIC_DELIVERY");
                when(row.getString("issue_status")).thenReturn("SYNC_FAILED");
                when(row.getString("subject_ref")).thenReturn("semantic-model:" + MODEL_ID);
                when(row.getString("error_message")).thenReturn("ANALYTICS_SEMANTIC_PUBLISH_UNAVAILABLE");
                when(row.getTimestamp("occurred_at"))
                    .thenReturn(Timestamp.from(Instant.parse("2026-08-17T00:00:00Z")));
                when(row.getString("responsible_owner")).thenReturn(null);
                when(row.getString("responsible_dept")).thenReturn(null);
                when(row.getObject("dataset_id", UUID.class)).thenReturn(null);
                when(row.getObject("model_spec_id", UUID.class)).thenReturn(MODEL_ID);
                return List.of(rowMapper.mapRow(row, 0));
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        }

        private String sql() {
            return sql;
        }

        private int limit() {
            return limit;
        }
    }
}
