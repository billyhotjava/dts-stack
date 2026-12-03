package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsDatabase;
import com.yuzhi.dts.analytics.domain.AnalyticsField;
import com.yuzhi.dts.analytics.domain.AnalyticsTable;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsFieldRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsTableRepository;
import com.yuzhi.dts.analytics.service.analysis.AnalysisForbiddenException;
import com.yuzhi.dts.analytics.web.rest.FieldResource;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class FieldValuesComplianceTest {

    private HikariDataSource dataSource;
    private ExternalDatabaseDataSourceRegistry dataSourceRegistry;
    private AnalyticsDatabaseRepository databaseRepository;
    private PlatformPermissionClient permissionClient;
    private ScreenComplianceService complianceService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() throws Exception {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:field_values_compliance_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        dataSource = new HikariDataSource(config);
        try (Connection conn = dataSource.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE customers (dept_code VARCHAR(16), phone VARCHAR(32), ssn VARCHAR(32))");
            stmt.execute("INSERT INTO customers VALUES ('D01', '13800005678', '110101199001011234')");
            stmt.execute("INSERT INTO customers VALUES ('D01', '13811115678', '110101199001019999')");
            stmt.execute("INSERT INTO customers VALUES ('D02', '13999998888', '310101198505051111')");
        }

        dataSourceRegistry = mock(ExternalDatabaseDataSourceRegistry.class);
        when(dataSourceRegistry.get(1L)).thenReturn(dataSource);
        databaseRepository = mock(AnalyticsDatabaseRepository.class);
        AnalyticsDatabase db = new AnalyticsDatabase();
        db.setId(1L);
        db.setEngine("postgres");
        when(databaseRepository.findById(1L)).thenReturn(Optional.of(db));
        permissionClient = mock(PlatformPermissionClient.class);
        complianceService = new ScreenComplianceService(objectMapper);
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void fieldResourceValues_enforcesFailClosedRlsAndMaskingWithDeduplication() {
        AnalyticsSessionService sessionService = mock(AnalyticsSessionService.class);
        AnalyticsFieldRepository fieldRepo = mock(AnalyticsFieldRepository.class);
        AnalyticsTableRepository tableRepo = mock(AnalyticsTableRepository.class);

        AnalyticsUser user = new AnalyticsUser();
        user.setId(10L);
        user.setPlatformUsername("alice");
        user.setActive(true);

        AnalyticsTable table = new AnalyticsTable();
        table.setId(20L);
        table.setDatabaseId(1L);
        table.setName("CUSTOMERS");
        when(tableRepo.findById(20L)).thenReturn(Optional.of(table));

        AnalyticsField phoneField = new AnalyticsField();
        phoneField.setId(100L);
        phoneField.setDatabaseId(1L);
        phoneField.setTableId(20L);
        phoneField.setName("PHONE");
        when(fieldRepo.findById(100L)).thenReturn(Optional.of(phoneField));

        AnalyticsField ssnField = new AnalyticsField();
        ssnField.setId(101L);
        ssnField.setDatabaseId(1L);
        ssnField.setTableId(20L);
        ssnField.setName("SSN");
        when(fieldRepo.findById(101L)).thenReturn(Optional.of(ssnField));

        FieldResource resource = new FieldResource(
                sessionService, fieldRepo, tableRepo, dataSourceRegistry, objectMapper,
                permissionClient, databaseRepository, complianceService, true);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/field/100/values");
        request.addHeader("X-DTS-User", "alice");
        request.addHeader("X-DTS-Dept-Code", "D01");
        request.addHeader("X-DTS-Roles", "ROLE_EMPLOYEE");
        when(sessionService.resolveUser(request)).thenReturn(Optional.of(user));

        // 1. Fail-closed on DENIED / UNAVAILABLE / NOT_RESOLVED
        for (PlatformPermissionClient.SourcePolicy rejected : List.of(
                PlatformPermissionClient.SourcePolicy.denied(),
                PlatformPermissionClient.SourcePolicy.unavailable(),
                PlatformPermissionClient.SourcePolicy.notResolved())) {
            when(permissionClient.sourceReadPolicy(eq("alice"), any(), any(), any(), eq("CUSTOMERS"), any()))
                    .thenReturn(rejected);
            ResponseEntity<?> resp = resource.values(100L, request);
            assertThat(resp.getStatusCode().value()).isEqualTo(403);
        }

        // 2. RLS + PHONE_MASK masking + deduplication (both D01 phones mask to 138****5678, D02 filtered out by RLS)
        when(permissionClient.sourceReadPolicy(eq("alice"), any(), any(), any(), eq("CUSTOMERS"), any()))
                .thenReturn(new PlatformPermissionClient.SourcePolicy(
                        true,
                        true,
                        List.of("\"DEPT_CODE\" = 'D01'"),
                        List.of("phone", "ssn"),
                        Map.of("phone", "PHONE_MASK", "ssn", "NULLIFY"),
                        false,
                        "platform",
                        "READY"));

        ResponseEntity<?> phoneResp = resource.values(100L, request);
        assertThat(phoneResp.getStatusCode().value()).as("body=%s", phoneResp.getBody()).isEqualTo(200);
        Map<String, Object> phoneBody = (Map<String, Object>) phoneResp.getBody();
        assertThat((List<Object>) phoneBody.get("values")).containsExactly("138****5678");
        assertThat(phoneBody.get("has_more_values")).isEqualTo(false);

        // 3. NULLIFY returns empty list without leaking values
        ResponseEntity<?> ssnResp = resource.values(101L, request);
        assertThat(ssnResp.getStatusCode().value()).isEqualTo(200);
        Map<String, Object> ssnBody = (Map<String, Object>) ssnResp.getBody();
        assertThat((List<Object>) ssnBody.get("values")).isEmpty();
    }

    @Test
    void fieldResourceValues_usesSqlDialectHelperForOracleAndSqlServer() throws Exception {
        AnalyticsSessionService sessionService = mock(AnalyticsSessionService.class);
        AnalyticsFieldRepository fieldRepo = mock(AnalyticsFieldRepository.class);
        AnalyticsTableRepository tableRepo = mock(AnalyticsTableRepository.class);
        ExternalDatabaseDataSourceRegistry mockRegistry = mock(ExternalDatabaseDataSourceRegistry.class);
        HikariDataSource mockDs = mock(HikariDataSource.class);
        Connection mockConn = mock(Connection.class);
        PreparedStatement mockPs = mock(PreparedStatement.class);
        ResultSet mockRs = mock(ResultSet.class);
        when(mockRegistry.get(2L)).thenReturn(mockDs);
        when(mockDs.getConnection()).thenReturn(mockConn);
        when(mockConn.prepareStatement(anyString())).thenReturn(mockPs);
        when(mockPs.executeQuery()).thenReturn(mockRs);
        when(mockRs.next()).thenReturn(false);

        AnalyticsDatabase oracleDb = new AnalyticsDatabase();
        oracleDb.setId(2L);
        oracleDb.setEngine("oracle");
        when(databaseRepository.findById(2L)).thenReturn(Optional.of(oracleDb));

        AnalyticsTable table = new AnalyticsTable();
        table.setId(20L);
        table.setDatabaseId(2L);
        table.setName("orders");
        when(tableRepo.findById(20L)).thenReturn(Optional.of(table));

        AnalyticsField field = new AnalyticsField();
        field.setId(200L);
        field.setDatabaseId(2L);
        field.setTableId(20L);
        field.setName("region");
        when(fieldRepo.findById(200L)).thenReturn(Optional.of(field));

        AnalyticsUser user = new AnalyticsUser();
        user.setId(1L);
        user.setPlatformUsername("alice");
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/field/200/values");
        when(sessionService.resolveUser(req)).thenReturn(Optional.of(user));

        FieldResource resource = new FieldResource(
                sessionService, fieldRepo, tableRepo, mockRegistry, objectMapper,
                null, databaseRepository, complianceService, false);
        resource.values(200L, req);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(mockConn).prepareStatement(sqlCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .endsWith("ORDER BY 1 FETCH FIRST 1001 ROWS ONLY")
                .doesNotContain("LIMIT ");
    }

    @Test
    void fieldValuesService_enforcesFailClosedRlsAndMasking() throws Exception {
        FieldValuesService service = new FieldValuesService(
                dataSourceRegistry, permissionClient, databaseRepository, complianceService, true);

        // 1. Missing request / user fails closed
        assertThatThrownBy(() -> service.distinctValues(1L, null, "CUSTOMERS", "PHONE", 200, null))
                .isInstanceOf(AnalysisForbiddenException.class);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/dashboard/1/params/p1/values");
        request.addHeader("X-DTS-User", "alice");
        request.addHeader("X-DTS-Dept-Code", "D01");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        // 2. UNAVAILABLE / DENIED / NOT_RESOLVED fails closed
        when(permissionClient.sourceReadPolicy(eq("alice"), any(), any(), any(), eq("CUSTOMERS"), any()))
                .thenReturn(PlatformPermissionClient.SourcePolicy.unavailable());
        assertThatThrownBy(() -> service.distinctValues(1L, null, "CUSTOMERS", "PHONE", 200, null))
                .isInstanceOf(AnalysisForbiddenException.class);

        // 3. RLS + PHONE_MASK masking + deduplication
        when(permissionClient.sourceReadPolicy(eq("alice"), any(), any(), any(), eq("CUSTOMERS"), any()))
                .thenReturn(new PlatformPermissionClient.SourcePolicy(
                        true,
                        true,
                        List.of("\"DEPT_CODE\" = 'D01'"),
                        List.of("phone", "ssn"),
                        Map.of("phone", "PHONE_MASK", "ssn", "NULLIFY"),
                        false,
                        "platform",
                        "READY"));

        List<String> maskedPhones = service.distinctValues(1L, null, "CUSTOMERS", "PHONE", 200, "138");
        assertThat(maskedPhones).containsExactly("138****5678");

        // 4. NULLIFY returns empty list immediately
        ExternalDatabaseDataSourceRegistry unusedRegistry = mock(ExternalDatabaseDataSourceRegistry.class);
        FieldValuesService nullifyService = new FieldValuesService(
                unusedRegistry, permissionClient, databaseRepository, complianceService, true);
        assertThat(nullifyService.distinctValues(1L, null, "CUSTOMERS", "SSN", 200, null)).isEmpty();
        verifyNoInteractions(unusedRegistry);
    }
}
