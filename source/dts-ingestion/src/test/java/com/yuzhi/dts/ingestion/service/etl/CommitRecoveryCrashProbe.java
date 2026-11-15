package com.yuzhi.dts.ingestion.service.etl;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.DriverManager;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Isolated QA child: halt after the real target commit, before its metadata transaction commits. */
public class CommitRecoveryCrashProbe {
    public static void main(String[] args) throws Exception {
        String metadataUrl = System.getenv("DTS_F2_PG_URL");
        String targetUrl = System.getenv("DTS_F2_TARGET_PG_URL");
        String user = System.getenv("DTS_F2_PG_USER");
        String password = System.getenv("DTS_F2_PG_PASSWORD");
        String schema = System.getenv("DTS_F2_METADATA_SCHEMA");
        if (schema == null || !schema.matches("qa_poll_[0-9a-f]{32}")) throw new IllegalArgumentException("QA schema required");
        long id = Long.parseLong(System.getenv("DTS_F2_EXECUTION_ID"));
        var binding = new ObjectMapper().readTree(System.getenv("DTS_F2_BOUND_TARGET"));
        if (!binding.path("databaseName").asText().startsWith("f2_")
            || !binding.path("schemaName").asText().startsWith("qa_target_"))
            throw new IllegalArgumentException("QA target required");
        var dataSource = new DriverManagerDataSource(metadataUrl + "?currentSchema=" + schema, user, password);
        try (var connection = dataSource.getConnection()) {
            if (!connection.getCatalog().startsWith("f2_")) throw new IllegalArgumentException("QA metadata required");
        }
        var ledger = new JdbcTemplate(dataSource);
        var sources = mock(IngestionSourceResolver.class);
        var metadata = mock(JdbcMetadataService.class);
        var info = new JdbcMetadataService.JdbcConnectionInfo(targetUrl,user,password,"org.postgresql.Driver",null,Map.of());
        when(sources.resolveJdbcInfo(any())).thenReturn(info);
        when(metadata.openConnection(info)).thenAnswer(call -> DriverManager.getConnection(targetUrl,user,password));
        var atomic = new AtomicModelRefreshService(sources,metadata,mock(PlatformInfraClient.class),ledger);
        var task = new IngestionTask();
        task.setSyncMode("full_refresh");
        task.setDestinationConfig(new ObjectMapper().createObjectNode().set("modelTarget",binding));
        var execution = new IngestionExecution();
        execution.setId(id); execution.setRowsRead(1L); execution.setRowsWritten(1L); execution.setRowsFailed(0L);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transactions.executeWithoutResult(tx -> {
            try {
                atomic.commit(task,execution);
                ledger.update("update ingestion_execution set status='success',rows_read=1,rows_written=1,rows_failed=0 where id=?",id);
            } catch (Exception failure) {
                throw new RuntimeException("QA child target commit failed",failure);
            }
            Runtime.getRuntime().halt(23);
        });
    }
}
