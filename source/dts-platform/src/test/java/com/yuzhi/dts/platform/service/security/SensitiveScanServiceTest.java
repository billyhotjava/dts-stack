package com.yuzhi.dts.platform.service.security;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.domain.security.SecuritySensitiveFinding;
import com.yuzhi.dts.platform.domain.security.SecuritySensitiveRule;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.security.SecuritySensitiveFindingRepository;
import com.yuzhi.dts.platform.repository.security.SecuritySensitiveRuleRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class SensitiveScanServiceTest {

    private SecuritySensitiveRuleRepository ruleRepo;
    private SecuritySensitiveFindingRepository findingRepo;
    private CatalogDatasetRepository datasetRepo;
    private CatalogTableSchemaRepository tableSchemaRepo;
    private CatalogColumnSchemaRepository columnSchemaRepo;
    private CatalogMaskingRuleRepository maskingRuleRepo;
    private JdbcTemplate jdbcTemplate;
    private AuditService auditService;
    private InfraDataSourceRepository infraDataSourceRepo;
    private JdbcSqlExecutor jdbcSqlExecutor;
    private SensitiveScanService service;

    @BeforeEach
    void setUp() {
        ruleRepo = mock(SecuritySensitiveRuleRepository.class);
        findingRepo = mock(SecuritySensitiveFindingRepository.class);
        datasetRepo = mock(CatalogDatasetRepository.class);
        tableSchemaRepo = mock(CatalogTableSchemaRepository.class);
        columnSchemaRepo = mock(CatalogColumnSchemaRepository.class);
        maskingRuleRepo = mock(CatalogMaskingRuleRepository.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        auditService = mock(AuditService.class);
        infraDataSourceRepo = mock(InfraDataSourceRepository.class);
        jdbcSqlExecutor = mock(JdbcSqlExecutor.class);

        when(findingRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        service = new SensitiveScanService(
            ruleRepo,
            findingRepo,
            datasetRepo,
            tableSchemaRepo,
            columnSchemaRepo,
            maskingRuleRepo,
            jdbcTemplate,
            auditService,
            infraDataSourceRepo,
            jdbcSqlExecutor
        );
    }

    @Test
    void samplesFromBoundInfraDataSourceInsteadOfDefaultJdbcTemplate() throws Exception {
        UUID sourceId = UUID.randomUUID();
        CatalogDataset dataset = dataset("crm", "customer_info", sourceId);
        InfraDataSource ds = new InfraDataSource();
        ds.setId(sourceId);
        ds.setName("crm-pg");
        ds.setType("POSTGRESQL");
        ds.setJdbcUrl("jdbc:postgresql://crm-db:5432/crm");

        CatalogTableSchema table = tableSchema(dataset, "customer_info");
        // Intentionally neutral column name ("contact_val") so detection proves real value sampling worked!
        CatalogColumnSchema col = columnSchema(table, "contact_val");
        SecuritySensitiveRule phoneRule = rule("PHONE", "手机号", "PII", null, "^1[3-9]\\d{9}$", "PHONE_MASK");

        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(ruleRepo.findByEnabledTrueOrderByCodeAsc()).thenReturn(List.of(phoneRule));
        when(tableSchemaRepo.findByDataset(dataset)).thenReturn(List.of(table));
        when(columnSchemaRepo.findByTableIn(List.of(table))).thenReturn(List.of(col));
        when(infraDataSourceRepo.findById(sourceId)).thenReturn(Optional.of(ds));

        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData meta = mock(ResultSetMetaData.class);
        when(jdbcSqlExecutor.getConnection(ds)).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery("SELECT * FROM \"crm\".\"customer_info\" LIMIT 25")).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(1);
        when(meta.getColumnLabel(1)).thenReturn("contact_val");
        when(rs.next()).thenReturn(true, true, false);
        when(rs.getObject(1)).thenReturn("13812345678", "13987654321");

        Map<String, Object> result = service.scanDataset(dataset.getId(), 25, "secadmin");

        assertThat(result.get("sampleStatus")).isEqualTo("SAMPLED");
        assertThat(result.get("sampleMessage")).isNull();
        assertThat(result.get("sampleRows")).isEqualTo(2);
        assertThat(result.get("findingsCount")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<SecuritySensitiveFinding> findings = (List<SecuritySensitiveFinding>) result.get("findings");
        assertThat(findings).hasSize(1);
        assertThat(findings.get(0).getColumnName()).isEqualTo("contact_val");
        assertThat(findings.get(0).getSampleHits()).isEqualTo(2);

        verify(conn).setReadOnly(true);
        verify(stmt).setMaxRows(25);
        verify(stmt).setQueryTimeout(15);
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void surfacesExplicitFailedSampleStatusWhenBoundDataSourceErrors() throws Exception {
        UUID sourceId = UUID.randomUUID();
        CatalogDataset dataset = dataset("crm", "customer_info", sourceId);
        InfraDataSource ds = new InfraDataSource();
        ds.setId(sourceId);
        ds.setName("crm-pg");
        ds.setType("POSTGRESQL");
        ds.setJdbcUrl("jdbc:postgresql://crm-db:5432/crm");

        CatalogTableSchema table = tableSchema(dataset, "customer_info");
        CatalogColumnSchema col = columnSchema(table, "contact_val");
        SecuritySensitiveRule phoneRule = rule("PHONE", "手机号", "PII", null, "^1[3-9]\\d{9}$", "PHONE_MASK");

        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(ruleRepo.findByEnabledTrueOrderByCodeAsc()).thenReturn(List.of(phoneRule));
        when(tableSchemaRepo.findByDataset(dataset)).thenReturn(List.of(table));
        when(columnSchemaRepo.findByTableIn(List.of(table))).thenReturn(List.of(col));
        when(infraDataSourceRepo.findById(sourceId)).thenReturn(Optional.of(ds));
        when(jdbcSqlExecutor.getConnection(ds)).thenThrow(new SQLException("connection refused to crm-db:5432"));

        Map<String, Object> result = service.scanDataset(dataset.getId(), 20, "secadmin");

        assertThat(result.get("sampleStatus")).isEqualTo("FAILED");
        assertThat(String.valueOf(result.get("sampleMessage"))).contains("connection refused to crm-db:5432");
        assertThat(result.get("sampleRows")).isEqualTo(0);
        verifyNoInteractions(jdbcTemplate);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> auditCaptor = ArgumentCaptor.forClass(Map.class);
        verify(auditService).auditAction(eq("SECURITY_SENSITIVE_SCAN"), eq(AuditStage.SUCCESS), eq(dataset.getId().toString()), auditCaptor.capture());
        assertThat(auditCaptor.getValue().get("sampleStatus")).isEqualTo("FAILED");
        assertThat(String.valueOf(auditCaptor.getValue().get("sampleMessage"))).contains("connection refused");
    }

    @Test
    void fallsBackToDefaultJdbcTemplateOnlyWhenSourceIdIsNullAndSurfacesErrors() {
        CatalogDataset dataset = dataset("public", "local_users", null);
        CatalogTableSchema table = tableSchema(dataset, "local_users");
        CatalogColumnSchema col = columnSchema(table, "mobile_no");
        SecuritySensitiveRule phoneRule = rule("PHONE", "手机号", "PII", "mobile", "^1[3-9]\\d{9}$", "PHONE_MASK");

        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(ruleRepo.findByEnabledTrueOrderByCodeAsc()).thenReturn(List.of(phoneRule));
        when(tableSchemaRepo.findByDataset(dataset)).thenReturn(List.of(table));
        when(columnSchemaRepo.findByTableIn(List.of(table))).thenReturn(List.of(col));
        when(jdbcTemplate.queryForList("SELECT * FROM \"public\".\"local_users\" LIMIT 20"))
            .thenThrow(new RuntimeException("permission denied for relation local_users"));

        // Also verifies legacy 8-arg constructor remains compatible
        SensitiveScanService legacyService = new SensitiveScanService(
            ruleRepo,
            findingRepo,
            datasetRepo,
            tableSchemaRepo,
            columnSchemaRepo,
            maskingRuleRepo,
            jdbcTemplate,
            auditService
        );
        Map<String, Object> result = legacyService.scanDataset(dataset.getId(), 20, "secadmin");

        assertThat(result.get("sampleStatus")).isEqualTo("FAILED");
        assertThat(String.valueOf(result.get("sampleMessage"))).contains("permission denied");
        assertThat(result.get("findingsCount")).isEqualTo(1);
    }

    @Test
    void samplesOracleDataSourceWithFetchFirstSyntax() throws Exception {
        UUID sourceId = UUID.randomUUID();
        CatalogDataset dataset = dataset("CRM", "CUSTOMER_INFO", sourceId);
        InfraDataSource ds = new InfraDataSource();
        ds.setId(sourceId);
        ds.setName("crm-oracle");
        ds.setType("ORACLE");
        ds.setJdbcUrl("jdbc:oracle:thin:@//oracle-host:1521/ORCL");

        CatalogTableSchema table = tableSchema(dataset, "CUSTOMER_INFO");
        CatalogColumnSchema col = columnSchema(table, "contact_val");
        SecuritySensitiveRule phoneRule = rule("PHONE", "手机号", "PII", null, "^1[3-9]\\d{9}$", "PHONE_MASK");

        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(ruleRepo.findByEnabledTrueOrderByCodeAsc()).thenReturn(List.of(phoneRule));
        when(tableSchemaRepo.findByDataset(dataset)).thenReturn(List.of(table));
        when(columnSchemaRepo.findByTableIn(List.of(table))).thenReturn(List.of(col));
        when(infraDataSourceRepo.findById(sourceId)).thenReturn(Optional.of(ds));

        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData meta = mock(ResultSetMetaData.class);
        when(jdbcSqlExecutor.getConnection(ds)).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery("SELECT * FROM \"CRM\".\"CUSTOMER_INFO\" FETCH FIRST 25 ROWS ONLY")).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(1);
        when(meta.getColumnLabel(1)).thenReturn("contact_val");
        when(rs.next()).thenReturn(true, false);
        when(rs.getObject(1)).thenReturn("13812345678");

        Map<String, Object> result = service.scanDataset(dataset.getId(), 25, "secadmin");

        assertThat(result.get("sampleStatus")).isEqualTo("SAMPLED");
        assertThat(result.get("findingsCount")).isEqualTo(1);
        verify(stmt).executeQuery("SELECT * FROM \"CRM\".\"CUSTOMER_INFO\" FETCH FIRST 25 ROWS ONLY");
    }

    @Test
    void samplesSqlServerDataSourceWithTopSyntax() throws Exception {
        UUID sourceId = UUID.randomUUID();
        CatalogDataset dataset = dataset("dbo", "customer_info", sourceId);
        InfraDataSource ds = new InfraDataSource();
        ds.setId(sourceId);
        ds.setName("crm-mssql");
        ds.setType("SQLSERVER");
        ds.setJdbcUrl("jdbc:sqlserver://mssql-host:1433;databaseName=crm");

        CatalogTableSchema table = tableSchema(dataset, "customer_info");
        CatalogColumnSchema col = columnSchema(table, "contact_val");
        SecuritySensitiveRule phoneRule = rule("PHONE", "手机号", "PII", null, "^1[3-9]\\d{9}$", "PHONE_MASK");

        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(ruleRepo.findByEnabledTrueOrderByCodeAsc()).thenReturn(List.of(phoneRule));
        when(tableSchemaRepo.findByDataset(dataset)).thenReturn(List.of(table));
        when(columnSchemaRepo.findByTableIn(List.of(table))).thenReturn(List.of(col));
        when(infraDataSourceRepo.findById(sourceId)).thenReturn(Optional.of(ds));

        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData meta = mock(ResultSetMetaData.class);
        when(jdbcSqlExecutor.getConnection(ds)).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery("SELECT TOP 25 * FROM [dbo].[customer_info]")).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(1);
        when(meta.getColumnLabel(1)).thenReturn("contact_val");
        when(rs.next()).thenReturn(true, false);
        when(rs.getObject(1)).thenReturn("13987654321");

        Map<String, Object> result = service.scanDataset(dataset.getId(), 25, "secadmin");

        assertThat(result.get("sampleStatus")).isEqualTo("SAMPLED");
        assertThat(result.get("findingsCount")).isEqualTo(1);
        verify(stmt).executeQuery("SELECT TOP 25 * FROM [dbo].[customer_info]");
    }

    private CatalogDataset dataset(String schema, String table, UUID sourceId) {
        CatalogDataset ds = new CatalogDataset();
        ds.setId(UUID.randomUUID());
        ds.setName(table);
        ds.setHiveDatabase(schema);
        ds.setHiveTable(table);
        ds.setSourceId(sourceId);
        return ds;
    }

    private CatalogTableSchema tableSchema(CatalogDataset dataset, String name) {
        CatalogTableSchema t = new CatalogTableSchema();
        t.setId(UUID.randomUUID());
        t.setDataset(dataset);
        t.setName(name);
        return t;
    }

    private CatalogColumnSchema columnSchema(CatalogTableSchema table, String name) {
        CatalogColumnSchema c = new CatalogColumnSchema();
        c.setId(UUID.randomUUID());
        c.setTable(table);
        c.setName(name);
        c.setDataType("varchar");
        return c;
    }

    private SecuritySensitiveRule rule(
        String code,
        String name,
        String category,
        String colPattern,
        String valueRegex,
        String strategy
    ) {
        SecuritySensitiveRule r = new SecuritySensitiveRule();
        r.setId(UUID.randomUUID());
        r.setCode(code);
        r.setName(name);
        r.setCategory(category);
        r.setColumnNamePattern(colPattern);
        r.setValueRegex(valueRegex);
        r.setDefaultMaskingStrategy(strategy);
        r.setEnabled(Boolean.TRUE);
        return r;
    }
}
