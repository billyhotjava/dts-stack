package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogLifecycleRequest;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogLifecycleRequestRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.CatalogLifecycleControlService.ActionView;
import com.yuzhi.dts.platform.service.catalog.CatalogLifecycleControlService.SubmitCommand;
import com.yuzhi.dts.platform.service.catalog.request.LifecycleRequestCreateRequest;
import com.yuzhi.dts.platform.service.catalog.request.LifecycleRequestDecisionRequest;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

class CatalogLifecycleGap14And37Test {

    private static final String CHECKSUM = "b".repeat(64);

    private InMemoryLifecycleJdbcTemplate jdbc;
    private CatalogDatasetRepository datasetRepo;
    private CatalogClassificationService classificationService;
    private CatalogClassificationPropagationService propagationService;
    private AccessChecker accessChecker;
    private CatalogDatasetVolumeResolver volumeResolver;
    private CatalogLifecycleControlService controlService;
    private GovernanceProperties governance;
    private CatalogDataset dataset;
    private CatalogClassificationSnapshot seal;

    @BeforeEach
    void setUp() {
        jdbc = new InMemoryLifecycleJdbcTemplate();
        datasetRepo = mock(CatalogDatasetRepository.class);
        classificationService = mock(CatalogClassificationService.class);
        propagationService = mock(CatalogClassificationPropagationService.class);
        accessChecker = mock(AccessChecker.class);
        volumeResolver = mock(CatalogDatasetVolumeResolver.class);

        dataset = new CatalogDataset();
        dataset.setId(UUID.randomUUID());
        dataset.setName("orders_fact");
        dataset.setType("postgresql");
        dataset.setOwner("alice");
        dataset.setOwnerDept("D01");
        dataset.setClassification("INTERNAL");
        dataset.setHiveDatabase("public");
        dataset.setHiveTable("orders_fact");
        dataset.setEnabled(true);
        dataset.setLifecycleStatus("ACTIVE");

        seal = new CatalogClassificationSnapshot();
        seal.setId(UUID.randomUUID());
        seal.setRecordVersion(2L);
        seal.setEffectiveLevel("INTERNAL");
        seal.setPropagationStatus(CatalogClassificationService.STATUS_PROPAGATED);

        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(datasetRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(classificationService.resolve(any(), any())).thenReturn(Optional.of(seal));
        when(accessChecker.canPerform(any(), any())).thenReturn(true);
        when(volumeResolver.resolveVolume(dataset.getId())).thenReturn(65536L);
        when(volumeResolver.resolveVolume(dataset)).thenReturn(65536L);

        controlService = new CatalogLifecycleControlService(
            jdbc,
            datasetRepo,
            classificationService,
            propagationService,
            List.of(),
            new ObjectMapper().findAndRegisterModules(),
            accessChecker
        );
        controlService.setVolumeResolver(volumeResolver);
        governance = new GovernanceProperties();
        governance.setRelaxed(false);
        ReflectionTestUtils.setField(controlService, "governanceProperties", governance);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void firstTrashSavesSnapshotSecondTrashIsBlockedAndRestoreRecoversOriginalState() {
        // 1) First TRASH
        ActionView first = controlService.submit(command("TRASH"), "alice");
        assertThat(first.status()).isEqualTo("PENDING");
        ActionView executed = controlService.approve(first.id(), "bob", "approved").action();

        assertThat(executed.status()).isEqualTo("EXECUTED");
        assertThat(dataset.getEnabled()).isFalse();
        assertThat(dataset.getLifecycleStatus()).isEqualTo("TRASHED");
        assertThat(jdbc.trashFact).isNotNull();
        assertThat(jdbc.trashFact.status).isEqualTo("TRASHED");
        assertThat(jdbc.trashFact.previousEnabled).isTrue();
        assertThat(jdbc.trashFact.previousLifecycleStatus).isEqualTo("ACTIVE");
        assertThat(jdbc.lastTrashUpsertSql).contains("where catalog_lifecycle_trash_fact.status = 'RESTORED'");
        String upsertWhereClause = jdbc.lastTrashUpsertSql.substring(jdbc.lastTrashUpsertSql.indexOf("where "));
        assertThat(upsertWhereClause)
            .doesNotContain("'TRASHED'")
            .doesNotContain("'DESTRUCTION_CANDIDATE'");

        // 2) Second TRASH via submit() must be rejected without overwriting snapshot
        assertThatThrownBy(() -> controlService.submit(command("TRASH"), "alice"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("不能重复提交临时销毁");
        assertThat(jdbc.trashFact.previousEnabled).isTrue();
        assertThat(jdbc.trashFact.previousLifecycleStatus).isEqualTo("ACTIVE");

        // 3) Second TRASH via recordLegacyTrash() must also be rejected
        assertThatThrownBy(() ->
            controlService.recordLegacyTrash(dataset.getId(), UUID.randomUUID(), "alice", "bob", 30)
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("不能重复提交临时销毁");

        // 4) RESTORE recovers enabled=true & lifecycleStatus='ACTIVE'
        ActionView restoreReq = controlService.submit(command("RESTORE"), "alice");
        ActionView restored = controlService.approve(restoreReq.id(), "bob", "restore").action();
        assertThat(restored.status()).isEqualTo("EXECUTED");
        assertThat(dataset.getEnabled()).isTrue();
        assertThat(dataset.getLifecycleStatus()).isEqualTo("ACTIVE");
        assertThat(jdbc.trashFact.status).isEqualTo("RESTORED");
    }

    @Test
    void secondConcurrentPendingTrashIsRejectedAtApproveAndAtomicZeroUpdateRollsBack() {
        // Two TRASH actions submitted while dataset is still ACTIVE
        ActionView first = controlService.submit(command("TRASH"), "alice");
        ActionView second = controlService.submit(command("TRASH"), "alice");

        controlService.approve(first.id(), "bob", "first approved");
        assertThat(dataset.getLifecycleStatus()).isEqualTo("TRASHED");

        // Approving the second pending TRASH is rejected by the state-machine guard
        assertThatThrownBy(() -> controlService.approve(second.id(), "bob", "second approved"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("不能重复提交临时销毁");
        assertThat(jdbc.trashFact.previousEnabled).isTrue();
        assertThat(jdbc.trashFact.previousLifecycleStatus).isEqualTo("ACTIVE");

        // Even if dataset state were stale in memory, DB ON CONFLICT WHERE status='RESTORED' returning 0 throws
        dataset.setLifecycleStatus("ACTIVE");
        dataset.setEnabled(true);
        jdbc.simulateTrashFactAlreadyTrashedOnUpdateOnly = true;
        ActionView third = controlService.submit(command("TRASH"), "alice");
        assertThatThrownBy(() -> controlService.approve(third.id(), "bob", "race"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("拒绝覆盖首次恢复前状态");
    }

    @Test
    void archiveDisablesDatasetRevokesGrantsAndCancelsJobsAndWritesRealDataVolume() {
        ActionView submitted = controlService.submit(command("ARCHIVE"), "alice");
        ActionView executed = controlService.approve(submitted.id(), "bob", "archive approved").action();

        assertThat(executed.status()).isEqualTo("EXECUTED");
        assertThat(dataset.getEnabled()).isFalse();
        assertThat(dataset.getLifecycleStatus()).isEqualTo("ARCHIVED");
        assertThat(jdbc.revokedDatasetGrants).isEqualTo(1);
        assertThat(jdbc.revokedAssetGrants).isEqualTo(1);
        assertThat(jdbc.cancelledJobs).isEqualTo(1);
        assertThat(jdbc.events).hasSize(3);
        assertThat(jdbc.events)
            .extracting(e -> e.dataVolume)
            .containsOnly(65536L);
    }

    @Test
    void legacyArchiveRequestBridgesToControlServiceDisablesDatasetAndRecordsEvent() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "bob",
                "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
            )
        );
        CatalogLifecycleRequestRepository reqRepo = mock(CatalogLifecycleRequestRepository.class);
        AtomicReference<CatalogLifecycleRequest> stored = new AtomicReference<>();
        when(reqRepo.save(any())).thenAnswer(inv -> {
            CatalogLifecycleRequest r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(UUID.randomUUID());
            }
            if (r.getCreatedBy() == null) {
                r.setCreatedBy("alice");
            }
            stored.set(r);
            return r;
        });
        when(reqRepo.findById(any())).thenAnswer(inv -> Optional.ofNullable(stored.get()));
        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowed(dataset, "D01")).thenReturn(true);

        CatalogLifecycleRequestService requestService = new CatalogLifecycleRequestService(
            datasetRepo,
            reqRepo,
            accessChecker,
            mock(OrganizationVisibilityService.class),
            mock(AuditService.class),
            controlService
        );
        ReflectionTestUtils.setField(requestService, "governanceProperties", governance);

        LifecycleRequestCreateRequest createReq = new LifecycleRequestCreateRequest();
        createReq.setDatasetId(dataset.getId());
        createReq.setRequestType("ARCHIVE");
        var pending = requestService.submit(createReq, "alice", "D01");
        assertThat(pending.getStatus()).isEqualTo("PENDING");

        LifecycleRequestDecisionRequest decision = new LifecycleRequestDecisionRequest();
        decision.setApproved(true);
        var approved = requestService.decide(pending.getId(), decision, "bob", "D01");
        assertThat(approved.getStatus()).isEqualTo("APPROVED");
        assertThat(dataset.getEnabled()).isFalse();
        assertThat(dataset.getLifecycleStatus()).isEqualTo("ARCHIVED");
        assertThat(jdbc.revokedDatasetGrants).isEqualTo(1);
        assertThat(jdbc.revokedAssetGrants).isEqualTo(1);
        assertThat(jdbc.cancelledJobs).isEqualTo(1);
        assertThat(jdbc.events)
            .anySatisfy(e -> {
                assertThat(e.stage).isEqualTo("ARCHIVE");
                assertThat(e.eventType).isEqualTo("ARCHIVE_EXECUTED");
                assertThat(e.dataVolume).isEqualTo(65536L);
            });

        // Strict mode recordLegacyArchive also blocks self-approval
        assertThatThrownBy(() ->
            controlService.recordLegacyArchive(dataset.getId(), UUID.randomUUID(), "alice", "alice")
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Requester cannot approve");

        // Duplicate legacy DISPOSE submission on already TRASHED dataset is blocked
        dataset.setLifecycleStatus("TRASHED");
        LifecycleRequestCreateRequest dupDispose = new LifecycleRequestCreateRequest();
        dupDispose.setDatasetId(dataset.getId());
        dupDispose.setRequestType("DISPOSE");
        assertThatThrownBy(() -> requestService.submit(dupDispose, "alice", "D01"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("不能重复提交临时销毁");
    }

    @Test
    void volumeResolverPullsFromMetadataTablesAndReturnsNullWhenUnknown() {
        UUID dsId = dataset.getId();
        JdbcTemplate fakeJdbc = new JdbcTemplate() {
            @Override
            public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
                if (sql.contains("to_regclass")) {
                    String table = String.valueOf(args[0]);
                    return requiredType.cast(Set.of("gov_quality_run", "query_execution").contains(table));
                }
                return null;
            }

            @Override
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
                try {
                    if (sql.contains("from gov_quality_run")) {
                        ResultSet rs = mock(ResultSet.class);
                        when(rs.getLong("volume")).thenReturn(12345L);
                        when(rs.wasNull()).thenReturn(false);
                        return List.of(rowMapper.mapRow(rs, 0));
                    }
                    return List.of();
                } catch (SQLException ex) {
                    throw new IllegalStateException(ex);
                }
            }
        };
        CatalogDatasetVolumeResolver resolver = new CatalogDatasetVolumeResolver(fakeJdbc, new ObjectMapper());
        assertThat(resolver.resolveVolume(dsId)).isEqualTo(12345L);
        assertThat(resolver.resolveVolume((UUID) null)).isNull();

        JdbcTemplate emptyJdbc = new JdbcTemplate() {
            @Override
            public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
                return requiredType == Boolean.class ? requiredType.cast(Boolean.FALSE) : null;
            }
        };
        assertThat(new CatalogDatasetVolumeResolver(emptyJdbc).resolveVolume(dsId)).isNull();
    }

    @Test
    void localPostgresStatsVolumeResolverUsesStrictManagedCopyTagMatching() {
        UUID dsId = dataset.getId();
        List<String> capturedSql = new ArrayList<>();
        AtomicReference<String> currentTags = new AtomicReference<>("{\"dts-managed-copy\":false}");
        JdbcTemplate pgStatsJdbc = new JdbcTemplate() {
            @Override
            public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
                if (sql.contains("to_regclass")) {
                    String table = String.valueOf(args[0]);
                    return requiredType.cast("catalog_dataset".equals(table));
                }
                return null;
            }

            @Override
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
                capturedSql.add(sql);
                try {
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getLong("volume")).thenReturn(8192L);
                    when(rs.wasNull()).thenReturn(false);
                    when(rs.getString("dataset_type")).thenReturn("mysql");
                    when(rs.getString("dataset_tags")).thenReturn(currentTags.get());
                    return List.of(rowMapper.mapRow(rs, 0));
                } catch (SQLException ex) {
                    throw new IllegalStateException(ex);
                }
            }
        };

        CatalogDatasetVolumeResolver resolver = new CatalogDatasetVolumeResolver(pgStatsJdbc, new ObjectMapper());
        assertThat(resolver.resolveVolume(dsId)).isNull();
        assertThat(capturedSql).singleElement().asString().doesNotContain("like '%dts-managed-copy%'");

        currentTags.set("dts-managed-copy-legacy,tier=gold");
        assertThat(resolver.resolveVolume(dsId)).isNull();

        currentTags.set("tier=gold dts-managed-copy = false");
        assertThat(resolver.resolveVolume(dsId)).isNull();

        currentTags.set("{\"dts-managed-copy\":true}");
        assertThat(resolver.resolveVolume(dsId)).isEqualTo(8192L);
    }

    @Test
    void usageRecorderPersistsResolvedDataVolumeColumn() {
        List<String> capturedSql = new ArrayList<>();
        List<Object[]> capturedArgs = new ArrayList<>();
        JdbcTemplate recordingJdbc = new JdbcTemplate() {
            @Override
            public int update(String sql, Object... args) {
                capturedSql.add(sql);
                capturedArgs.add(args);
                return 1;
            }
        };
        CatalogLifecycleUsageRecorder recorder = new CatalogLifecycleUsageRecorder(
            recordingJdbc,
            classificationService,
            volumeResolver
        );

        recorder.record(dataset, "DATA_QUERIED", "analyst");

        assertThat(capturedSql).singleElement().asString().contains("data_volume");
        assertThat(capturedArgs).singleElement().satisfies(args -> {
            assertThat(args).contains(65536L);
            assertThat(args).contains("DATA_QUERIED");
            assertThat(args).contains("analyst");
        });
    }

    @Test
    void volumeResolverExtractsBytesAndRowCountsFromOpenMetadataJsonAndHandlesUnknownGracefully() {
        CatalogDatasetVolumeResolver resolver = new CatalogDatasetVolumeResolver(mock(JdbcTemplate.class), new ObjectMapper());
        assertThat(resolver.extractVolumeFromJson("{\"sizeInByte\":4096,\"rowCount\":120}")).isEqualTo(4096L);
        assertThat(resolver.extractVolumeFromJson("{\"rowCount\":520}")).isEqualTo(520L);
        assertThat(resolver.extractVolumeFromJson("{\"sizeInByte\":0,\"rowCount\":300}")).isEqualTo(300L);
        assertThat(resolver.extractVolumeFromJson("{\"profile\":{\"sizeInByte\":8192}}")).isEqualTo(8192L);
        assertThat(resolver.extractVolumeFromJson("{\"tableProfile\":{\"rowCount\":\"987\"}}")).isEqualTo(987L);
        assertThat(resolver.extractVolumeFromJson("{\"sizeInByte\":-5}")).isNull();
        assertThat(resolver.extractVolumeFromJson("not-json")).isNull();
        assertThat(resolver.extractVolumeFromJson(null)).isNull();
    }

    @Test
    void governanceWorkbenchLifecycleMetricsKeepsBytesAndRowsSeparate() {
        List<String> capturedQueries = new ArrayList<>();
        JdbcTemplate recordingJdbc = new JdbcTemplate() {
            @Override
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
                capturedQueries.add(sql);
                return List.of();
            }
        };
        CatalogGovernanceWorkbenchService workbench = new CatalogGovernanceWorkbenchService(
            recordingJdbc,
            classificationService,
            mock(CatalogLifecycleProjectionService.class),
            controlService,
            propagationService
        );

        workbench.lifecycleMetrics("D01", "INTERNAL", 30);

        assertThat(capturedQueries).hasSize(2);
        assertThat(capturedQueries.get(0))
            .contains("sum(known_bytes) as known_bytes, sum(known_rows) as known_rows")
            .contains("coalesce(m.known_rows, q.known_rows) as known_rows")
            .contains("known_bytes is null and known_rows is null")
            .doesNotContain("query_execution", "catalog_lifecycle_event");
        assertThat(capturedQueries.get(1))
            .contains("sum(v.known_bytes) as known_bytes, sum(v.known_rows) as known_rows")
            .doesNotContain("e.data_volume");
    }

    private SubmitCommand command(String actionType) {
        return new SubmitCommand(
            dataset.getId(),
            actionType,
            CHECKSUM,
            seal.getId(),
            seal.getRecordVersion(),
            "D01",
            "unit test",
            30
        );
    }

    private static final class InMemoryLifecycleJdbcTemplate extends JdbcTemplate {

        final Map<UUID, ActionRecord> actions = new LinkedHashMap<>();
        final List<EventRecord> events = new ArrayList<>();
        TrashRecord trashFact;
        String lastTrashUpsertSql;
        int revokedDatasetGrants;
        int revokedAssetGrants;
        int cancelledJobs;
        boolean simulateTrashFactAlreadyTrashedOnUpdateOnly;

        @Override
        public int update(String sql, Object... args) {
            String lower = sql.toLowerCase(Locale.ROOT);
            if (lower.contains("insert into catalog_lifecycle_control_action")) {
                UUID id = (UUID) args[0];
                UUID datasetId = (UUID) args[1];
                boolean legacy = lower.contains("'legacy lifecycle request adapter'");
                String actionType = legacy ? (lower.contains("'archive'") ? "ARCHIVE" : "TRASH") : (String) args[2];
                String stage = legacy ? (lower.contains("'archive'") ? "ARCHIVE" : "DESTROY") : (String) args[3];
                String status = legacy ? "APPROVED" : "PENDING";
                String checksum = legacy ? (String) args[2] : (String) args[4];
                UUID sealId = legacy ? (UUID) args[3] : (UUID) args[5];
                long sealVersion = legacy ? (Long) args[4] : (Long) args[6];
                String level = legacy ? (String) args[5] : (String) args[7];
                String requester = legacy ? (String) args[6] : (String) args[8];
                String firstApprovedBy = legacy ? (String) args[7] : null;
                Timestamp expiresAt = legacy ? (Timestamp) args[9] : (Timestamp) args[11];
                String evidenceJson = legacy ? (String) args[10] : (String) args[12];
                actions.put(
                    id,
                    new ActionRecord(
                        id,
                        datasetId,
                        actionType,
                        stage,
                        status,
                        checksum,
                        sealId,
                        sealVersion,
                        level,
                        requester,
                        firstApprovedBy,
                        null,
                        expiresAt,
                        evidenceJson,
                        0L
                    )
                );
                return 1;
            }
            if (lower.contains("update catalog_lifecycle_control_action") && lower.contains("set status='approved'")) {
                UUID id = (UUID) args[8];
                ActionRecord row = actions.get(id);
                row.status = "APPROVED";
                if (row.firstApprovedBy == null) {
                    row.firstApprovedBy = (String) args[0];
                }
                row.recordVersion++;
                return 1;
            }
            if (lower.contains("update catalog_lifecycle_control_action") && lower.contains("set status='executed'")) {
                UUID id = (UUID) args[5];
                ActionRecord row = actions.get(id);
                row.status = "EXECUTED";
                row.recordVersion++;
                return 1;
            }
            if (lower.contains("insert into catalog_lifecycle_trash_fact")) {
                lastTrashUpsertSql = sql;
                if (trashFact == null) {
                    trashFact = new TrashRecord(
                        (UUID) args[1],
                        "TRASHED",
                        (Boolean) args[3],
                        (String) args[4],
                        (Timestamp) args[5],
                        (UUID) args[6],
                        (Long) args[7],
                        (String) args[8]
                    );
                    return 1;
                }
                if ("RESTORED".equals(trashFact.status)) {
                    trashFact.status = "TRASHED";
                    trashFact.previousEnabled = (Boolean) args[3];
                    trashFact.previousLifecycleStatus = (String) args[4];
                    trashFact.retainUntil = (Timestamp) args[5];
                    return 1;
                }
                return 0;
            }
            if (lower.contains("update catalog_lifecycle_trash_fact") && lower.contains("set status='restored'")) {
                if (trashFact != null) {
                    trashFact.status = "RESTORED";
                }
                return 1;
            }
            if (lower.contains("update catalog_dataset_grant")) {
                revokedDatasetGrants++;
                return 1;
            }
            if (lower.contains("update asset_grant")) {
                revokedAssetGrants++;
                return 1;
            }
            if (lower.contains("update catalog_dataset_job")) {
                cancelledJobs++;
                return 1;
            }
            if (lower.contains("insert into catalog_lifecycle_event")) {
                events.add(new EventRecord((UUID) args[1], (String) args[2], (String) args[3], (Long) args[10]));
                return 1;
            }
            return 1;
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            String lower = sql.toLowerCase(Locale.ROOT);
            try {
                if (lower.contains("select status from catalog_lifecycle_trash_fact")) {
                    if (trashFact == null || simulateTrashFactAlreadyTrashedOnUpdateOnly) {
                        return List.of();
                    }
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getString("status")).thenReturn(trashFact.status);
                    return List.of(rowMapper.mapRow(rs, 0));
                }
                if (lower.contains("from catalog_lifecycle_trash_fact") && lower.contains("for update")) {
                    if (trashFact == null) {
                        return List.of();
                    }
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("dataset_id", UUID.class)).thenReturn(trashFact.datasetId);
                    when(rs.getString("status")).thenReturn(trashFact.status);
                    when(rs.getBoolean("previous_enabled")).thenReturn(trashFact.previousEnabled);
                    when(rs.getString("previous_lifecycle_status")).thenReturn(trashFact.previousLifecycleStatus);
                    when(rs.getTimestamp("retain_until")).thenReturn(trashFact.retainUntil);
                    when(rs.getObject("seal_id", UUID.class)).thenReturn(trashFact.sealId);
                    when(rs.getLong("seal_version")).thenReturn(trashFact.sealVersion);
                    when(rs.getString("effective_level")).thenReturn(trashFact.effectiveLevel);
                    return List.of(rowMapper.mapRow(rs, 0));
                }
                if (lower.contains("from catalog_lifecycle_control_action")) {
                    UUID id = (UUID) args[0];
                    ActionRecord row = actions.get(id);
                    if (row == null) {
                        return List.of();
                    }
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(row.id);
                    when(rs.getObject("dataset_id", UUID.class)).thenReturn(row.datasetId);
                    when(rs.getString("action_type")).thenReturn(row.actionType);
                    when(rs.getString("stage")).thenReturn(row.stage);
                    when(rs.getString("status")).thenReturn(row.status);
                    when(rs.getString("payload_checksum")).thenReturn(row.payloadChecksum);
                    when(rs.getObject("seal_id", UUID.class)).thenReturn(row.sealId);
                    when(rs.getLong("seal_version")).thenReturn(row.sealVersion);
                    when(rs.getString("effective_level")).thenReturn(row.effectiveLevel);
                    when(rs.getString("requester")).thenReturn(row.requester);
                    when(rs.getString("first_approved_by")).thenReturn(row.firstApprovedBy);
                    when(rs.getString("second_approved_by")).thenReturn(row.secondApprovedBy);
                    when(rs.getTimestamp("expires_at")).thenReturn(row.expiresAt);
                    when(rs.getString("evidence_json")).thenReturn(row.evidenceJson);
                    when(rs.getLong("record_version")).thenReturn(row.recordVersion);
                    return List.of(rowMapper.mapRow(rs, 0));
                }
                return List.of();
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            if (requiredType == Integer.class) {
                return requiredType.cast(0);
            }
            return null;
        }
    }

    private static final class ActionRecord {
        final UUID id;
        final UUID datasetId;
        final String actionType;
        final String stage;
        String status;
        final String payloadChecksum;
        final UUID sealId;
        final long sealVersion;
        final String effectiveLevel;
        final String requester;
        String firstApprovedBy;
        String secondApprovedBy;
        final Timestamp expiresAt;
        final String evidenceJson;
        long recordVersion;

        ActionRecord(
            UUID id,
            UUID datasetId,
            String actionType,
            String stage,
            String status,
            String payloadChecksum,
            UUID sealId,
            long sealVersion,
            String effectiveLevel,
            String requester,
            String firstApprovedBy,
            String secondApprovedBy,
            Timestamp expiresAt,
            String evidenceJson,
            long recordVersion
        ) {
            this.id = id;
            this.datasetId = datasetId;
            this.actionType = actionType;
            this.stage = stage;
            this.status = status;
            this.payloadChecksum = payloadChecksum;
            this.sealId = sealId;
            this.sealVersion = sealVersion;
            this.effectiveLevel = effectiveLevel;
            this.requester = requester;
            this.firstApprovedBy = firstApprovedBy;
            this.secondApprovedBy = secondApprovedBy;
            this.expiresAt = expiresAt;
            this.evidenceJson = evidenceJson;
            this.recordVersion = recordVersion;
        }
    }

    private static final class TrashRecord {
        final UUID datasetId;
        String status;
        boolean previousEnabled;
        String previousLifecycleStatus;
        Timestamp retainUntil;
        final UUID sealId;
        final long sealVersion;
        final String effectiveLevel;

        TrashRecord(
            UUID datasetId,
            String status,
            boolean previousEnabled,
            String previousLifecycleStatus,
            Timestamp retainUntil,
            UUID sealId,
            long sealVersion,
            String effectiveLevel
        ) {
            this.datasetId = datasetId;
            this.status = status;
            this.previousEnabled = previousEnabled;
            this.previousLifecycleStatus = previousLifecycleStatus;
            this.retainUntil = retainUntil;
            this.sealId = sealId;
            this.sealVersion = sealVersion;
            this.effectiveLevel = effectiveLevel;
        }
    }

    private record EventRecord(UUID datasetId, String stage, String eventType, Long dataVolume) {}
}
