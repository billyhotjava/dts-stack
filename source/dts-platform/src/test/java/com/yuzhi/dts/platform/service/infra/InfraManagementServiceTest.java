package com.yuzhi.dts.platform.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.InfraSecurityProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.infra.InfraConnector;
import com.yuzhi.dts.platform.domain.service.InfraConnectionTestLog;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.infra.InfraCatalogSyncRunRepository;
import com.yuzhi.dts.platform.repository.infra.InfraConnectorRepository;
import com.yuzhi.dts.platform.repository.service.InfraConnectionTestLogRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataStorageRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.CatalogColumnSyncService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import com.yuzhi.dts.platform.service.infra.dto.ApiSecretSummary;
import com.yuzhi.dts.platform.service.infra.dto.DataSourceRequest;
import com.yuzhi.dts.platform.service.infra.dto.InfraDataSourceDetailDto;
import com.yuzhi.dts.platform.service.infra.dto.InfraDataSourceDto;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class InfraManagementServiceTest {

    @Mock
    private InfraDataSourceRepository dataSourceRepository;

    @Mock
    private InfraDataStorageRepository storageRepository;

    @Mock
    private InfraConnectionTestLogRepository testLogRepository;

    @Mock
    private InfraSecretService secretService;

    @Mock
    private InfraSecurityProperties securityProperties;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private org.springframework.context.ApplicationEventPublisher eventPublisher;

    @Mock
    private PostgresConnectionService postgresConnectionService;

    @Mock
    private IngestionServiceClient ingestionServiceClient;

    @Mock
    private CatalogDatasetRepository datasetRepository;

    @Mock
    private CatalogTableSchemaRepository tableRepository;

    @Mock
    private CatalogColumnSyncService columnSyncService;

    @Mock
    private JdbcCatalogSyncService jdbcCatalogSyncService;

    @Mock
    private InfraCatalogSyncRunRepository syncRunRepository;

    @Mock
    private InfraConnectorRepository connectorRepository;

    @Mock
    private ConnectorDriverBindingService driverBindingService;

    @Mock
    private AuditService auditService;

    @Mock
    private AdminInfraClient adminInfraClient;

    @Spy
    private ApiSecretMetadataService apiSecretMetadataService = new ApiSecretMetadataService(
        Clock.fixed(Instant.parse("2026-04-26T12:00:00Z"), ZoneOffset.UTC)
    );

    @InjectMocks
    private InfraManagementService service;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void createDataSourceRejectsConnectorWhoseDriverIsNotReady() {
        InfraConnector connector = new InfraConnector();
        connector.setConnectorKey("oracle");
        connector.setName("Oracle");
        connector.setCategory("DATABASE");
        connector.setStatus("ACTIVE");
        when(connectorRepository.findByConnectorKeyIgnoreCase("oracle")).thenReturn(Optional.of(connector));
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "Oracle 需要管理员补充 JDBC 驱动"))
            .when(driverBindingService)
            .requireUsable(connector, Map.of());

        assertThatThrownBy(() ->
            service.createDataSource(
                new DataSourceRequest(
                    "Oracle ERP",
                    "oracle",
                    "oracle",
                    "jdbc:oracle:thin:@//erp:1521/ORCL",
                    "erp_user",
                    null,
                    null,
                    Map.of(),
                    Map.of("password", "secret")
                ),
                "admin",
                null
            )
        )
            .isInstanceOfSatisfying(
                ResponseStatusException.class,
                ex -> assertThat(ex.getReason()).contains("Oracle").contains("JDBC 驱动")
            );
    }

    @Test
    void listDataSources_shouldNotBlockWhenAdminDefaultDataLakeLookupIsSlow() {
        InfraDataSource local = new InfraDataSource();
        local.setId(UUID.randomUUID());
        local.setName("Local Lake");
        local.setType("postgresql");
        local.setStatus("ACTIVE");

        when(dataSourceRepository.findByStatusIgnoreCase("ACTIVE")).thenReturn(List.of(local));
        when(adminInfraClient.fetchDefaultDataLake()).thenAnswer(invocation -> {
            Thread.sleep(5_000L);
            return Optional.empty();
        });

        List<InfraDataSourceDto> result = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
            Duration.ofMillis(1200),
            () -> service.listDataSources(null)
        );

        assertThat(result).extracting(InfraDataSourceDto::name).containsExactly("Local Lake");
    }

    @Test
    void listDataSources_shouldPreferAdminDefaultDataLakeOverLocalFallbackCandidate() {
        InfraDataSource localFallback = new InfraDataSource();
        localFallback.setId(UUID.randomUUID());
        localFallback.setName("平台 PostgreSQL");
        localFallback.setType("POSTGRES");
        localFallback.setJdbcUrl("jdbc:postgresql://localhost:5432/platform");
        localFallback.setStatus("ACTIVE");

        InfraDataSource other = new InfraDataSource();
        other.setId(UUID.randomUUID());
        other.setName("ERP 数据库");
        other.setType("mysql");
        other.setJdbcUrl("jdbc:mysql://erp:3306/erp");
        other.setStatus("ACTIVE");

        UUID adminLakeId = UUID.randomUUID();
        when(dataSourceRepository.findByStatusIgnoreCase("ACTIVE")).thenReturn(List.of(localFallback, other));
        when(adminInfraClient.fetchDefaultDataLake()).thenReturn(Optional.of(adminLake(adminLakeId)));

        List<InfraDataSourceDto> result = service.listDataSources(null);

        assertThat(result).extracting(InfraDataSourceDto::name).containsExactly("默认数据湖", "ERP 数据库");
        assertThat(result)
            .extracting(dto -> dto.props() == null ? null : dto.props().get("source"))
            .containsExactly("admin-data-lake", null);
    }

    @Test
    void deptMaintainerCannotUseActiveDeptHeaderToCrossAuthoritativeClaimScope() {
        authenticateJwt(AuthoritiesConstants.DEPT_DATA_OWNER, Map.of("dept_code", "dept-a"));
        InfraDataSource global = dataSource("Global Lake", null);
        InfraDataSource deptA = dataSource("Dept A Lake", "dept-a");
        InfraDataSource deptB = dataSource("Dept B Lake", "dept-b");
        when(dataSourceRepository.findAll()).thenReturn(List.of(global, deptA, deptB));
        when(adminInfraClient.fetchDefaultDataLake()).thenReturn(Optional.empty());

        List<InfraDataSourceDto> result = service.listDataSources("dept-b");

        assertThat(result).extracting(InfraDataSourceDto::name).containsExactly("Global Lake", "Dept A Lake");
        when(dataSourceRepository.findById(deptB.getId())).thenReturn(Optional.of(deptB));
        assertThatThrownBy(() -> service.getDataSource(deptB.getId(), "dept-b"))
            .isInstanceOfSatisfying(
                ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode().value()).isEqualTo(403)
            );
    }

    @Test
    void deptMaintainerWithoutAuthoritativeDeptCannotUseHeaderToReadDepartmentSource() {
        authenticateJwt(AuthoritiesConstants.DEPT_DATA_OWNER, Map.of());
        InfraDataSource deptB = dataSource("Dept B Lake", "dept-b");
        when(dataSourceRepository.findById(deptB.getId())).thenReturn(Optional.of(deptB));

        assertThatThrownBy(() -> service.getDataSource(deptB.getId(), "dept-b"))
            .isInstanceOfSatisfying(
                ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode().value()).isEqualTo(403)
            );
    }

    @Test
    void instituteMaintainerCanStillReadExplicitDepartmentScope() {
        authenticateJwt(AuthoritiesConstants.INST_DATA_OWNER, Map.of());
        InfraDataSource deptB = dataSource("Dept B Lake", "dept-b");
        when(dataSourceRepository.findById(deptB.getId())).thenReturn(Optional.of(deptB));

        InfraDataSourceDto result = service.getDataSource(deptB.getId(), "dept-b");

        assertThat(result.name()).isEqualTo("Dept B Lake");
    }

    @Test
    void detailShowsLatestConnectionTestEvidence() {
        authenticateJwt(AuthoritiesConstants.INST_DATA_OWNER, Map.of());
        InfraDataSource source = dataSource("数仓 (biadmin)", null);
        when(dataSourceRepository.findById(source.getId())).thenReturn(Optional.of(source));
        InfraConnectionTestLog failed = new InfraConnectionTestLog();
        failed.setDataSourceId(source.getId());
        failed.setResult("FAILED");
        failed.setMessage("连接超时");
        failed.setElapsedMs(3000);
        InfraConnectionTestLog success = new InfraConnectionTestLog();
        success.setDataSourceId(source.getId());
        success.setResult("SUCCESS");
        success.setElapsedMs(4);
        success.setEngineVersion("17.6");
        success.setDriverVersion("42.7.5");
        when(testLogRepository.findFirstByDataSourceIdOrderByCreatedDateDesc(source.getId())).thenReturn(Optional.of(success));

        InfraDataSourceDto ok = service.getDataSource(source.getId(), null);

        assertThat(ok.engineVersion()).isEqualTo("17.6");
        assertThat(ok.driverVersion()).isEqualTo("42.7.5");
        assertThat(ok.lastTestElapsedMillis()).isEqualTo(4L);
        assertThat(ok.lastError()).isNull();

        when(testLogRepository.findFirstByDataSourceIdOrderByCreatedDateDesc(source.getId())).thenReturn(Optional.of(failed));
        when(testLogRepository.findFirstByDataSourceIdAndResultOrderByCreatedDateDesc(source.getId(), "SUCCESS"))
            .thenReturn(Optional.of(success));

        InfraDataSourceDto afterFailure = service.getDataSource(source.getId(), null);

        assertThat(afterFailure.engineVersion()).isEqualTo("17.6");
        assertThat(afterFailure.lastTestElapsedMillis()).isEqualTo(3000L);
        assertThat(afterFailure.lastError()).isEqualTo("连接超时");
    }

    @Test
    void createDataSource_deptDataOwnerKeepsOwnerDeptEmptyWhenNoDeptIsSelected() {
        SecurityContextHolder
            .getContext()
            .setAuthentication(
                new UsernamePasswordAuthenticationToken(
                    "asset-manager",
                    "n/a",
                    List.of(new SimpleGrantedAuthority("ROLE_DEPT_DATA_OWNER"))
                )
            );
        when(dataSourceRepository.save(org.mockito.ArgumentMatchers.any(InfraDataSource.class))).thenAnswer(invocation -> {
            InfraDataSource saved = invocation.getArgument(0);
            saved.setId(UUID.randomUUID());
            return saved;
        });
        InfraConnector connector = new InfraConnector();
        connector.setConnectorKey("postgresql");
        connector.setName("PostgreSQL");
        connector.setCategory("database");
        connector.setStatus("ACTIVE");
        when(connectorRepository.findByConnectorKeyIgnoreCase("postgresql")).thenReturn(Optional.of(connector));

        InfraDataSourceDto dto = service.createDataSource(
            new DataSourceRequest(
                "数仓 (biadmin)",
                "POSTGRESQL",
                "jdbc:postgresql://dts-pg:5432/biadmin",
                "biadmin",
                "内置数据湖",
                Map.of(),
                Map.of("password", "secret")
            ),
            "admin",
            null
        );

        assertThat(dto.ownerDept()).isNull();
    }

    @Test
    void updateDataSource_deptDataOwnerCanMaintainGlobalDataSourceWithoutDeptContext() {
        SecurityContextHolder
            .getContext()
            .setAuthentication(
                new UsernamePasswordAuthenticationToken(
                    "asset-manager",
                    "n/a",
                    List.of(new SimpleGrantedAuthority("ROLE_DEPT_DATA_OWNER"))
                )
            );
        UUID id = UUID.randomUUID();
        InfraDataSource existing = new InfraDataSource();
        existing.setId(id);
        existing.setName("数仓 (biadmin)");
        existing.setType("POSTGRESQL");
        existing.setConnectorKey("postgresql");
        existing.setJdbcUrl("jdbc:postgresql://dts-pg:5432/biadmin");
        existing.setUsername("biadmin");
        existing.setStatus("ACTIVE");
        existing.setOwnerDept(null);

        InfraConnector connector = new InfraConnector();
        connector.setConnectorKey("postgresql");
        connector.setName("PostgreSQL");
        connector.setCategory("database");
        connector.setStatus("ACTIVE");
        when(dataSourceRepository.findById(id)).thenReturn(Optional.of(existing));
        when(connectorRepository.findByConnectorKeyIgnoreCase("postgresql")).thenReturn(Optional.of(connector));
        when(secretService.readSecrets(existing)).thenReturn(Map.of("password", "secret"));
        when(dataSourceRepository.save(org.mockito.ArgumentMatchers.any(InfraDataSource.class))).thenAnswer(invocation -> invocation.getArgument(0));

        InfraManagementService.DataSourceUpdateImpact impact = service.updateDataSourceWithImpact(
            id,
            new DataSourceRequest(
                "数仓 (biadmin)",
                "POSTGRESQL",
                "postgresql",
                "jdbc:postgresql://dts-pg:5432/biadmin",
                "biadmin",
                "内置数据湖",
                null,
                Map.of(),
                Map.of("password", "secret")
            ),
            "asset-manager",
            null
        );

        assertThat(impact.dataSource().ownerDept()).isNull();
    }

    @Test
    void updateDataSource_invalidatesSuccessfulVerificationWhenConnectionSettingsChange() {
        UUID id = UUID.randomUUID();
        Instant verifiedAt = Instant.parse("2026-07-22T03:19:40Z");
        InfraDataSource existing = new InfraDataSource();
        existing.setId(id);
        existing.setName("报表库");
        existing.setType("POSTGRESQL");
        existing.setConnectorKey("postgresql");
        existing.setJdbcUrl("jdbc:postgresql://old-db:5432/report");
        existing.setUsername("report");
        existing.setStatus("ACTIVE");
        existing.setLastVerifiedAt(verifiedAt);

        when(dataSourceRepository.findById(id)).thenReturn(Optional.of(existing));
        when(connectorRepository.findByConnectorKeyIgnoreCase("postgresql")).thenReturn(Optional.of(postgresConnector()));
        when(dataSourceRepository.findAll()).thenReturn(List.of(existing));
        when(secretService.readSecrets(existing)).thenReturn(Map.of("password", "secret"));
        when(dataSourceRepository.save(org.mockito.ArgumentMatchers.any(InfraDataSource.class))).thenAnswer(invocation -> invocation.getArgument(0));

        InfraManagementService.DataSourceUpdateImpact impact = service.updateDataSourceWithImpact(
            id,
            new DataSourceRequest(
                "报表库",
                "POSTGRESQL",
                "postgresql",
                "jdbc:postgresql://new-db:5432/report",
                "report",
                "更新连接地址",
                null,
                Map.of(),
                Map.of("password", "secret")
            ),
            "operator",
            null
        );

        assertThat(impact.connectionChanged()).isTrue();
        assertThat(existing.getLastVerifiedAt()).isNull();
        assertThat(impact.dataSource().lastVerifiedAt()).isNull();
    }

    @Test
    void createDataSource_rejectsDuplicateJdbcConnectionSignature() {
        InfraDataSource existing = new InfraDataSource();
        existing.setId(UUID.randomUUID());
        existing.setName("数仓 (biadmin)");
        existing.setType("POSTGRESQL");
        existing.setConnectorKey("postgresql");
        existing.setJdbcUrl("jdbc:postgresql://dts-pg:5432/biadmin");
        existing.setUsername("biadmin");
        existing.setStatus("ACTIVE");

        when(connectorRepository.findByConnectorKeyIgnoreCase("postgresql")).thenReturn(Optional.of(postgresConnector()));
        when(dataSourceRepository.findAll()).thenReturn(List.of(existing));

        assertThatThrownBy(() ->
                service.createDataSource(
                    new DataSourceRequest(
                        "默认湖仓副本",
                        "POSTGRESQL",
                        "postgresql",
                        "jdbc:postgresql://dts-pg:5432/biadmin",
                        "biadmin",
                        "重复连接",
                        null,
                        Map.of(),
                        Map.of("password", "secret")
                    ),
                    "operator",
                    null
                )
            )
            .hasMessageContaining("数据源连接已存在");
    }

    @Test
    void createDataSource_rejectsDuplicateJdbcConnectionAcrossGenericAndSpecificConnectors() {
        InfraDataSource existing = new InfraDataSource();
        existing.setId(UUID.randomUUID());
        existing.setName("PostgreSQL 湖仓");
        existing.setType("POSTGRESQL");
        existing.setConnectorKey("postgresql");
        existing.setJdbcUrl("jdbc:postgresql://dts-pg:5432/biadmin");
        existing.setUsername("biadmin");
        existing.setStatus("ACTIVE");

        InfraConnector connector = new InfraConnector();
        connector.setConnectorKey("jdbc");
        connector.setName("通用 JDBC");
        connector.setCategory("database");
        connector.setStatus("ACTIVE");
        when(connectorRepository.findByConnectorKeyIgnoreCase("jdbc")).thenReturn(Optional.of(connector));
        when(dataSourceRepository.findAll()).thenReturn(List.of(existing));

        assertThatThrownBy(() ->
                service.createDataSource(
                    new DataSourceRequest(
                        "通用 JDBC 湖仓",
                        "JDBC",
                        "jdbc",
                        "jdbc:postgresql://dts-pg:5432/biadmin",
                        "biadmin",
                        "重复连接",
                        null,
                        Map.of(),
                        Map.of("password", "secret")
                    ),
                    "operator",
                    null
                )
            )
            .hasMessageContaining("数据源连接已存在");
    }

    @Test
    void updateDataSource_rejectsChangingToDuplicateJdbcConnectionSignature() {
        UUID currentId = UUID.randomUUID();
        UUID existingId = UUID.randomUUID();
        InfraDataSource current = new InfraDataSource();
        current.setId(currentId);
        current.setName("报表库");
        current.setType("POSTGRESQL");
        current.setConnectorKey("postgresql");
        current.setJdbcUrl("jdbc:postgresql://report-db:5432/report");
        current.setUsername("report");
        current.setStatus("ACTIVE");

        InfraDataSource existing = new InfraDataSource();
        existing.setId(existingId);
        existing.setName("数仓 (biadmin)");
        existing.setType("POSTGRESQL");
        existing.setConnectorKey("postgresql");
        existing.setJdbcUrl("jdbc:postgresql://dts-pg:5432/biadmin");
        existing.setUsername("biadmin");
        existing.setStatus("ACTIVE");

        when(dataSourceRepository.findById(currentId)).thenReturn(Optional.of(current));
        when(connectorRepository.findByConnectorKeyIgnoreCase("postgresql")).thenReturn(Optional.of(postgresConnector()));
        when(dataSourceRepository.findAll()).thenReturn(List.of(current, existing));

        assertThatThrownBy(() ->
                service.updateDataSourceWithImpact(
                    currentId,
                    new DataSourceRequest(
                        "报表库",
                        "POSTGRESQL",
                        "postgresql",
                        "jdbc:postgresql://dts-pg:5432/biadmin",
                        "biadmin",
                        "重复连接",
                        null,
                        Map.of(),
                        Map.of("password", "secret")
                    ),
                    "operator",
                    null
                )
            )
            .hasMessageContaining("数据源连接已存在");
    }

    @Test
    void deleteDataSource_disablesLinkedCatalogDatasetsBeforeDeletingSource() {
        authenticateJwt(AuthoritiesConstants.INST_DATA_OWNER, Map.of());
        UUID sourceId = UUID.randomUUID();
        InfraDataSource source = new InfraDataSource();
        source.setId(sourceId);
        source.setName("临时验收数仓");
        source.setType("POSTGRES");
        source.setStatus("ACTIVE");

        CatalogDataset first = new CatalogDataset();
        first.setId(UUID.randomUUID());
        first.setSourceId(sourceId);
        first.setName("ads_budget_kpi");
        first.setEnabled(true);
        CatalogDataset second = new CatalogDataset();
        second.setId(UUID.randomUUID());
        second.setSourceId(sourceId);
        second.setName("ads_progress_kpi");
        second.setEnabled(true);

        when(dataSourceRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(datasetRepository.findBySourceIdAndEnabledTrueOrderByNameAscIdAsc(sourceId)).thenReturn(List.of(first, second));

        service.deleteDataSource(sourceId, null);

        assertThat(first.getEnabled()).isFalse();
        assertThat(second.getEnabled()).isFalse();
        var order = org.mockito.Mockito.inOrder(datasetRepository, dataSourceRepository);
        order.verify(datasetRepository).saveAll(List.of(first, second));
        order.verify(dataSourceRepository).delete(source);
    }

    @Test
    void deleteDataSourceRejectsDeletionWhenReferencedByNonDeletedIngestionTasks() {
        authenticateJwt(AuthoritiesConstants.INST_DATA_OWNER, Map.of());
        UUID sourceId = UUID.randomUUID();
        InfraDataSource source = new InfraDataSource();
        source.setId(sourceId);
        source.setName("httpapitest1");
        source.setType("httpreader");
        source.setStatus("ACTIVE");

        when(dataSourceRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(ingestionServiceClient.isEnabled()).thenReturn(true);
        when(ingestionServiceClient.listTasksBySource(sourceId, false))
            .thenReturn(
                new com.yuzhi.dts.platform.web.rest.ApiResponse<>(
                    200,
                    "ok",
                    List.of(Map.of("id", 3L, "name", "erp_test1", "status", "draft"))
                )
            );

        assertThatThrownBy(() -> service.deleteDataSource(sourceId, null))
            .isInstanceOfSatisfying(
                ResponseStatusException.class,
                ex -> {
                    assertThat(ex.getStatusCode().value()).isEqualTo(409);
                    assertThat(ex.getReason()).contains("erp_test1（草稿）").contains("数据接入");
                }
            );
        org.mockito.Mockito.verify(dataSourceRepository, org.mockito.Mockito.never()).delete(org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(datasetRepository, org.mockito.Mockito.never()).saveAll(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void deleteDataSourceFailsClosedWhenIngestionTaskLookupIsUnavailable() {
        authenticateJwt(AuthoritiesConstants.INST_DATA_OWNER, Map.of());
        UUID sourceId = UUID.randomUUID();
        InfraDataSource source = new InfraDataSource();
        source.setId(sourceId);
        source.setName("httpapitest1");
        source.setType("httpreader");
        source.setStatus("ACTIVE");

        when(dataSourceRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(ingestionServiceClient.isEnabled()).thenReturn(true);
        when(ingestionServiceClient.listTasksBySource(sourceId, false))
            .thenReturn(new com.yuzhi.dts.platform.web.rest.ApiResponse<>(503, "unavailable", null));

        assertThatThrownBy(() -> service.deleteDataSource(sourceId, null))
            .isInstanceOfSatisfying(
                ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode().value()).isEqualTo(503)
            );
        org.mockito.Mockito.verify(dataSourceRepository, org.mockito.Mockito.never()).delete(org.mockito.ArgumentMatchers.any());
    }

    private AdminInfraClient.AdminDataLakeConfig adminLake(UUID id) {
        AdminInfraClient.AdminDataLakeConfig lake = new AdminInfraClient.AdminDataLakeConfig();
        setField(lake, "id", id);
        setField(lake, "name", "默认数据湖");
        setField(lake, "type", "DATA_LAKE");
        setField(lake, "jdbcUrl", "jdbc:postgresql://localhost:5432/biadmin");
        setField(lake, "username", "biadmin");
        setField(lake, "password", "secret");
        setField(lake, "status", "ACTIVE");
        setField(lake, "defaulted", Boolean.TRUE);
        setField(lake, "lastVerifiedAt", Instant.now());
        return lake;
    }

    private void setField(Object target, String name, Object value) {
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to set field " + name, ex);
        }
    }

    private InfraConnector postgresConnector() {
        InfraConnector connector = new InfraConnector();
        connector.setConnectorKey("postgresql");
        connector.setName("PostgreSQL");
        connector.setCategory("database");
        connector.setStatus("ACTIVE");
        return connector;
    }

    @Test
    void getDataSourceDetail_apiType_masksPlaintextSecretsAndExposesSummaries() throws Exception {
        UUID id = UUID.randomUUID();
        InfraDataSource entity = new InfraDataSource();
        entity.setId(id);
        entity.setName("crm-api");
        entity.setType("api");
        entity.setStatus("ACTIVE");

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("providerId", "apiKey");
        meta.put(
            "fields",
            List.of(
                Map.of(
                    "fieldName", "value",
                    "maskedDisplay", "sk***wxyz",
                    "secretVersion", "v2",
                    "rotatedAt", "2026-04-20T08:00:00Z",
                    "status", "ACTIVE"
                )
            )
        );
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("baseUrl", "https://crm.example.com");
        props.put("authProvider", "apiKey");
        props.put(ApiSecretMetadataService.PROPS_METADATA_KEY, meta);
        ObjectMapper mapper = new ObjectMapper();
        entity.setProps(mapper.writeValueAsString(props));

        when(dataSourceRepository.findById(id)).thenReturn(Optional.of(entity));

        InfraDataSourceDetailDto detail = service.getDataSourceDetail(id);

        // Plaintext secrets must never leak through detail for API data sources
        assertThat(detail.secrets()).isEmpty();
        // secretSummaries derived from sidecar metadata
        assertThat(detail.secretSummaries()).hasSize(1);
        ApiSecretSummary summary = detail.secretSummaries().get(0);
        assertThat(summary.providerId()).isEqualTo("apiKey");
        assertThat(summary.fieldName()).isEqualTo("value");
        assertThat(summary.maskedDisplay()).isEqualTo("sk***wxyz");
        assertThat(summary.secretVersion()).isEqualTo("v2");
        assertThat(summary.status()).isEqualTo("ACTIVE");
        // secretService should not be consulted for API data sources in detail flow
        org.mockito.Mockito.verify(secretService, org.mockito.Mockito.never()).readSecrets(entity);
    }

    @Test
    void getDataSourceDetail_jdbcTypeMasksSecretsInUserFacingDetail() {
        UUID id = UUID.randomUUID();
        InfraDataSource entity = new InfraDataSource();
        entity.setId(id);
        entity.setName("erp-db");
        entity.setType("postgresql");
        entity.setStatus("ACTIVE");
        entity.setProps("{}");

        when(dataSourceRepository.findById(id)).thenReturn(Optional.of(entity));

        InfraDataSourceDetailDto detail = service.getDataSourceDetail(id);

        assertThat(detail.secrets()).isEmpty();
        assertThat(detail.secretSummaries()).isEmpty();
        org.mockito.Mockito.verify(secretService, org.mockito.Mockito.never()).readSecrets(entity);
    }

    @Test
    void getDataSourceRuntimeDetail_jdbcTypeReturnsPlaintextSecretsForInternalExecution() {
        UUID id = UUID.randomUUID();
        InfraDataSource entity = new InfraDataSource();
        entity.setId(id);
        entity.setName("erp-db");
        entity.setType("postgresql");
        entity.setStatus("ACTIVE");
        entity.setProps("{}");

        when(dataSourceRepository.findById(id)).thenReturn(Optional.of(entity));
        when(secretService.readSecrets(entity)).thenReturn(Map.of("password", "p@ssw0rd"));

        InfraDataSourceDetailDto detail = service.getDataSourceRuntimeDetail(id);

        assertThat(detail.secrets()).containsEntry("password", "p@ssw0rd");
        assertThat(detail.secretSummaries()).isEmpty();
    }

    @Test
    void createDataSource_apiTypeStoresSecretsViaSecretServiceAndReturnsMaskedMetadata() throws Exception {
        UUID id = UUID.randomUUID();
        when(connectorRepository.findByConnectorKeyIgnoreCase("http-api")).thenReturn(Optional.of(httpApiConnector()));
        org.mockito.Mockito
            .doAnswer(invocation -> {
                InfraDataSource entity = invocation.getArgument(0);
                entity.setSecureProps("ciphertext-only".getBytes(StandardCharsets.UTF_8));
                entity.setSecureIv("iv".getBytes(StandardCharsets.UTF_8));
                entity.setSecureKeyVersion("v1-test");
                return null;
            })
            .when(secretService)
            .applySecrets(org.mockito.ArgumentMatchers.any(InfraDataSource.class), org.mockito.ArgumentMatchers.anyMap());
        when(dataSourceRepository.save(org.mockito.ArgumentMatchers.any(InfraDataSource.class))).thenAnswer(invocation -> {
            InfraDataSource entity = invocation.getArgument(0);
            entity.setId(id);
            return entity;
        });
        DataSourceRequest request = new DataSourceRequest(
            "crm-api",
            "api",
            null,
            null,
            null,
            Map.of("baseUrl", "https://crm.example.test/openapi", "authProvider", "apiKey"),
            Map.of("value", "plain-api-key")
        );

        InfraDataSourceDto dto = service.createDataSource(request, "operator", "dept-a");

        org.mockito.ArgumentCaptor<InfraDataSource> entityCaptor = org.mockito.ArgumentCaptor.forClass(InfraDataSource.class);
        org.mockito.Mockito.verify(dataSourceRepository).save(entityCaptor.capture());
        InfraDataSource saved = entityCaptor.getValue();
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<Map<String, Object>> secretsCaptor =
            (org.mockito.ArgumentCaptor<Map<String, Object>>) (org.mockito.ArgumentCaptor<?>) org.mockito.ArgumentCaptor.forClass(Map.class);
        org.mockito.Mockito.verify(secretService).applySecrets(org.mockito.ArgumentMatchers.same(saved), secretsCaptor.capture());
        assertThat(secretsCaptor.getValue()).containsEntry("value", "plain-api-key");
        assertThat(new String(saved.getSecureProps(), StandardCharsets.UTF_8)).doesNotContain("plain-api-key");
        assertThat(saved.getProps()).doesNotContain("plain-api-key");
        assertThat(dto.hasSecrets()).isTrue();
        assertThat(dto.props()).containsKey(ApiSecretMetadataService.PROPS_METADATA_KEY);
        assertThat(dto.props().toString()).contains("pl***-key").doesNotContain("plain-api-key");
    }

    @Test
    void recordConnectionTest_apiDataSourceRequestRedactsPropsAndSecrets() {
        UUID id = UUID.randomUUID();
        DataSourceRequest request = new DataSourceRequest(
            "crm-api",
            "api",
            null,
            null,
            null,
            Map.of(
                "baseUrl",
                "https://crm.example.test/openapi",
                "token",
                "top-secret-token",
                "auth",
                Map.of("provider", "apiKey", "value", "plain-api-key")
            ),
            Map.of("value", "encrypted-later-secret")
        );

        service.recordConnectionTest(id, request, HiveConnectionTestResult.failure("连接失败", 12), "operator");

        org.mockito.ArgumentCaptor<InfraConnectionTestLog> captor = org.mockito.ArgumentCaptor.forClass(
            InfraConnectionTestLog.class
        );
        org.mockito.Mockito.verify(testLogRepository).save(captor.capture());
        String payload = captor.getValue().getRequestPayload();
        assertThat(payload)
            .contains("\"secretsProvided\":true")
            .contains("\"token\":\"***\"")
            .contains("\"value\":\"***\"")
            .doesNotContain("top-secret-token", "plain-api-key", "encrypted-later-secret");
    }

    @Test
    void updateDataSourceWithImpact_apiPolicyAndSecretChangesNotifyTasksAndPreserveUntouchedSecrets() throws Exception {
        UUID id = UUID.randomUUID();
        InfraDataSource entity = new InfraDataSource();
        entity.setId(id);
        entity.setName("httpapitest1");
        entity.setType("httpreader");
        entity.setConnectorKey("http-api");
        entity.setStatus("ACTIVE");
        entity.setLastVerifiedAt(Instant.parse("2026-04-20T08:00:00Z"));
        Map<String, Object> initialProps = new LinkedHashMap<>();
        initialProps.put("baseUrl", "http://10.20.0.150/api");
        initialProps.put("authProvider", "jwtLogin");
        initialProps.put(
            "auth",
            Map.of("provider", "jwtLogin", "loginUrl", "/auth/login", "secretRefs", Map.of("username", "username", "password", "password"))
        );
        initialProps.put("requestPolicy", Map.of("allowHttp", false));
        entity.setProps(objectMapper.writeValueAsString(initialProps));

        Map<String, Object> storedSecrets = new LinkedHashMap<>();
        storedSecrets.put("username", "svc-user");
        storedSecrets.put("password", "old-pass");

        when(dataSourceRepository.findById(id)).thenReturn(Optional.of(entity));
        when(connectorRepository.findByConnectorKeyIgnoreCase("http-api")).thenReturn(Optional.of(httpApiConnector()));
        when(secretService.readSecrets(entity)).thenAnswer(inv -> new LinkedHashMap<>(storedSecrets));
        org.mockito.Mockito
            .doAnswer(inv -> {
                @SuppressWarnings("unchecked")
                Map<String, Object> next = (Map<String, Object>) inv.getArgument(1);
                storedSecrets.clear();
                storedSecrets.putAll(next);
                return null;
            })
            .when(secretService)
            .applySecrets(org.mockito.ArgumentMatchers.same(entity), org.mockito.ArgumentMatchers.anyMap());
        when(dataSourceRepository.save(org.mockito.ArgumentMatchers.any(InfraDataSource.class))).thenAnswer(inv -> inv.getArgument(0));
        when(ingestionServiceClient.isEnabled()).thenReturn(true);
        when(ingestionServiceClient.listTasksBySource(id, false))
            .thenReturn(
                new com.yuzhi.dts.platform.web.rest.ApiResponse<>(
                    200,
                    "ok",
                    Map.of("content", List.of(Map.of("id", 6L, "name", "httpapitest1", "status", "active")))
                )
            );
        when(ingestionServiceClient.createChangeLog(org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new com.yuzhi.dts.platform.web.rest.ApiResponse<>(200, "ok", Map.of("id", 101L)));

        DataSourceRequest updateRequest = new DataSourceRequest(
            "httpapitest1",
            "httpreader",
            "http-api",
            null,
            null,
            null,
            null,
            Map.of(
                "baseUrl",
                "http://10.20.0.150/api",
                "authProvider",
                "jwtLogin",
                "auth",
                Map.of("provider", "jwtLogin", "loginUrl", "/auth/login", "secretRefs", Map.of("username", "username", "password", "password")),
                "requestPolicy",
                Map.of("allowHttp", true)
            ),
            Map.of("password", "rotated-pass")
        );

        InfraManagementService.DataSourceUpdateImpact impact = service.updateDataSourceWithImpact(id, updateRequest, "operator", null);

        assertThat(impact.connectionChanged()).isTrue();
        assertThat(impact.affectedTasks()).isEqualTo(1);
        assertThat(impact.changeLogCreated()).isEqualTo(1);
        assertThat(impact.taskIds()).containsExactly(6L);
        assertThat(entity.getLastVerifiedAt()).isNull();
        // Partial secret rotation under the same provider must preserve untouched keys
        assertThat(storedSecrets).containsEntry("username", "svc-user").containsEntry("password", "rotated-pass");

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<Map<String, Object>> changeLogCaptor =
            (org.mockito.ArgumentCaptor<Map<String, Object>>) (org.mockito.ArgumentCaptor<?>) org.mockito.ArgumentCaptor.forClass(Map.class);
        org.mockito.Mockito.verify(ingestionServiceClient).createChangeLog(changeLogCaptor.capture());
        String detailJson = String.valueOf(changeLogCaptor.getValue().get("detail"));
        assertThat(detailJson)
            .contains("requestPolicy")
            .contains("secrets")
            .doesNotContain("old-pass", "rotated-pass", "svc-user");
    }

    @Test
    void createDataSource_preservesExactUnderscoreConnectorKeysForEnterpriseApiPresets() {
        for (String presetKey : List.of("erp_yonbip_opm", "plm_http", "qmis_http")) {
            UUID id = UUID.randomUUID();
            InfraConnector preset = new InfraConnector();
            preset.setConnectorKey(presetKey);
            preset.setName("Preset " + presetKey);
            preset.setCategory("API");
            preset.setDefaultEngine("API_HTTP");
            preset.setStatus("ACTIVE");
            when(connectorRepository.findByConnectorKeyIgnoreCase(presetKey)).thenReturn(Optional.of(preset));
            when(dataSourceRepository.save(org.mockito.ArgumentMatchers.any(InfraDataSource.class))).thenAnswer(inv -> {
                InfraDataSource entity = inv.getArgument(0);
                entity.setId(id);
                return entity;
            });

            DataSourceRequest request = new DataSourceRequest(
                "conn-" + presetKey,
                "httpreader",
                presetKey,
                null,
                null,
                "Enterprise API preset",
                null,
                Map.of("baseUrl", "https://api.enterprise.test", "authProvider", "jwtLogin"),
                Map.of("password", "secret-val")
            );

            InfraDataSourceDto dto = service.createDataSource(request, "operator", null);

            assertThat(dto.connectorKey()).isEqualTo(presetKey);
            assertThat(dto.connectorName()).isEqualTo("Preset " + presetKey);
            assertThat(dto.props()).containsEntry("connectorKey", presetKey);
        }
    }

    @Test
    void createDataSource_fallsBackUnderscoreToHyphenWhenOnlyHyphenConnectorExists() {
        UUID id = UUID.randomUUID();
        when(connectorRepository.findByConnectorKeyIgnoreCase("http_api")).thenReturn(Optional.empty());
        when(connectorRepository.findByConnectorKeyIgnoreCase("http-api")).thenReturn(Optional.of(httpApiConnector()));
        when(dataSourceRepository.save(org.mockito.ArgumentMatchers.any(InfraDataSource.class))).thenAnswer(inv -> {
            InfraDataSource entity = inv.getArgument(0);
            entity.setId(id);
            return entity;
        });

        DataSourceRequest request = new DataSourceRequest(
            "legacy-http-api",
            "httpreader",
            "http_api",
            null,
            null,
            null,
            null,
            Map.of("baseUrl", "https://legacy.example.test", "authProvider", "none"),
            null
        );

        InfraDataSourceDto dto = service.createDataSource(request, "operator", null);

        assertThat(dto.connectorKey()).isEqualTo("http-api");
        assertThat(dto.connectorName()).isEqualTo("HTTP API");
    }

    @Test
    void createDataSource_treatsOpenGaussAndKingbase8AsJdbcRequests() {
        InfraConnector ogConnector = new InfraConnector();
        ogConnector.setConnectorKey("opengauss");
        ogConnector.setName("openGauss");
        ogConnector.setCategory("DATABASE");
        ogConnector.setStatus("ACTIVE");
        when(connectorRepository.findByConnectorKeyIgnoreCase("opengauss")).thenReturn(Optional.of(ogConnector));

        assertThatThrownBy(() ->
            service.createDataSource(
                new DataSourceRequest(
                    "OG missing url",
                    "opengauss",
                    "opengauss",
                    null,
                    "og_user",
                    null,
                    null,
                    Map.of(),
                    Map.of("password", "secret")
                ),
                "operator",
                null
            )
        )
            .isInstanceOfSatisfying(
                ResponseStatusException.class,
                ex -> assertThat(ex.getReason()).contains("JDBC 地址不能为空")
            );
    }

    private InfraConnector httpApiConnector() {
        InfraConnector connector = new InfraConnector();
        connector.setConnectorKey("http-api");
        connector.setName("HTTP API");
        connector.setCategory("api");
        connector.setDefaultEngine("api-http");
        return connector;
    }

    private InfraDataSource dataSource(String name, String ownerDept) {
        InfraDataSource source = new InfraDataSource();
        source.setId(UUID.randomUUID());
        source.setName(name);
        source.setType("postgresql");
        source.setStatus("ACTIVE");
        source.setOwnerDept(ownerDept);
        return source;
    }

    private void authenticateJwt(String authority, Map<String, Object> claims) {
        Jwt.Builder builder = Jwt
            .withTokenValue("test-token")
            .header("alg", "none")
            .subject("asset-manager")
            .claim("roles", List.of(authority));
        claims.forEach(builder::claim);
        Jwt jwt = builder.build();
        SecurityContextHolder
            .getContext()
            .setAuthentication(new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(authority))));
    }
}
