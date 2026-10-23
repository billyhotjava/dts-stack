package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.catalog.CatalogClassificationMigrationService.MigrationRunView;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * The platform pool does not auto-commit, and applyBatch is not one transaction: without an explicit
 * transaction its run updates were rolled back when the connection went back to the pool (on 84.99 the
 * upgrade run stayed DRY_RUN_COMPLETE while its items were applied).
 */
class CatalogClassificationMigrationApplyTransactionTest {

    @Test
    @SuppressWarnings("unchecked")
    void everyRunUpdateOfABatchIsCommitted() {
        UUID runId = UUID.randomUUID();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<String> events = new ArrayList<>();
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenAnswer(call -> {
            events.add("begin");
            return new SimpleTransactionStatus();
        });
        org.mockito.Mockito.doAnswer(call -> events.add("commit")).when(transactions).commit(any(TransactionStatus.class));
        when(jdbc.query(anyString(), any(RowMapper.class), eq(runId))).thenReturn(List.of(run(runId)));
        when(jdbc.query(anyString(), any(RowMapper.class), eq(runId), eq(500))).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(runId))).thenReturn(3L);
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(call -> {
            events.add(((String) call.getArgument(0)).contains("status='APPLY_RUNNING'") ? "update:start" : "update:progress");
            return 1;
        });
        var service = new CatalogClassificationMigrationService(jdbc, mock(ClassificationMigrationItemWorker.class), transactions);

        service.applyBatch(runId, 500, "upgrade:test");

        assertThat(events).containsExactly("begin", "update:start", "commit", "begin", "update:progress", "commit");
    }

    private static MigrationRunView run(UUID id) {
        return new MigrationRunView(id, "upgrade-v2.2.3-legacy-catalog", "DRY_RUN", "DRY_RUN_COMPLETE", 500, 0, 3, 1, 2, 0, 0,
            null, "upgrade:test", null, null, null, null, 1);
    }
}
