package com.yuzhi.dts.platform.service.security;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.security.SecurityMaskingJob;
import com.yuzhi.dts.platform.domain.security.SecurityMaskingRun;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.security.SecurityMaskingJobRepository;
import com.yuzhi.dts.platform.repository.security.SecurityMaskingRunRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class BatchMaskingJobAuthorizationAndIntegrityTest {

    private SecurityMaskingJobRepository jobRepo;
    private SecurityMaskingRunRepository runRepo;
    private CatalogDatasetRepository datasetRepo;
    private AccessChecker accessChecker;
    private JdbcTemplate jdbcTemplate;
    private AuditService auditService;
    private BatchMaskingJobService service;

    @BeforeEach
    void setUp() {
        jobRepo = mock(SecurityMaskingJobRepository.class);
        runRepo = mock(SecurityMaskingRunRepository.class);
        datasetRepo = mock(CatalogDatasetRepository.class);
        accessChecker = mock(AccessChecker.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        auditService = mock(AuditService.class);

        service = new BatchMaskingJobService(
            jobRepo,
            runRepo,
            datasetRepo,
            accessChecker,
            jdbcTemplate,
            new ObjectMapper(),
            auditService
        );
        when(jobRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(runRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsMissingDatasetIdAndUnauthorizedDatasetAccess() {
        // Missing datasetId
        assertThatThrownBy(() ->
            service.createJob(
                Map.of("name", "no-dataset", "sourceTable", "ods.customer", "targetTable", "ods.customer_masked"),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("sourceDatasetId");

        // Dataset exists, but accessChecker denies read
        CatalogDataset dataset = dataset("ods", "customer", "D01");
        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(accessChecker.canRead(dataset)).thenReturn(false);

        assertThatThrownBy(() ->
            service.createJob(
                Map.of(
                    "name", "unauth-read",
                    "sourceDatasetId", dataset.getId().toString(),
                    "targetTable", "ods.customer_masked",
                    "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
                ),
                "alice"
            )
        ).isInstanceOf(AccessDeniedException.class);

        // Dataset readable, but department check fails
        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowedExact(eq(dataset), any())).thenReturn(false);

        assertThatThrownBy(() ->
            service.createJob(
                Map.of(
                    "name", "unauth-dept",
                    "sourceDatasetId", dataset.getId().toString(),
                    "targetTable", "ods.customer_masked",
                    "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
                ),
                "alice"
            )
        ).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void blocksArbitraryPhysicalSourceTableAndUnsafeTargets() {
        CatalogDataset dataset = dataset("ods", "customer", "D01");
        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowedExact(eq(dataset), any())).thenReturn(true);

        // Caller tries to override sourceTable to a different physical table
        assertThatThrownBy(() ->
            service.createJob(
                Map.of(
                    "name", "spoof-source",
                    "sourceDatasetId", dataset.getId().toString(),
                    "sourceTable", "public.jhi_user",
                    "targetTable", "ods.customer_masked",
                    "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
                ),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("禁止绕过数据集");

        // OVERWRITE targeting source table itself
        assertThatThrownBy(() ->
            service.createJob(
                Map.of(
                    "name", "overwrite-self",
                    "sourceDatasetId", dataset.getId().toString(),
                    "targetTable", "ods.customer",
                    "writeMode", "OVERWRITE",
                    "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
                ),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("不能指向源表本身");

        // System schema target rejected
        assertThatThrownBy(() ->
            service.createJob(
                Map.of(
                    "name", "sys-schema",
                    "sourceDatasetId", dataset.getId().toString(),
                    "targetTable", "pg_catalog.pg_class",
                    "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
                ),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("系统 Schema");

        // Unmanaged schema target rejected
        assertThatThrownBy(() ->
            service.createJob(
                Map.of(
                    "name", "unmanaged-schema",
                    "sourceDatasetId", dataset.getId().toString(),
                    "targetTable", "random_schema.out_tbl",
                    "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
                ),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("受管脱敏范围");

        // Public table alias check (public.raw_sales vs raw_sales)
        CatalogDataset publicDs = dataset("public", "raw_sales", "D01");
        when(datasetRepo.findById(publicDs.getId())).thenReturn(Optional.of(publicDs));
        when(accessChecker.canRead(publicDs)).thenReturn(true);
        when(accessChecker.departmentAllowedExact(eq(publicDs), any())).thenReturn(true);
        assertThatThrownBy(() ->
            service.createJob(
                Map.of(
                    "name", "public-self",
                    "sourceDatasetId", publicDs.getId().toString(),
                    "targetTable", "raw_sales",
                    "writeMode", "OVERWRITE",
                    "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
                ),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("不能指向源表本身");

        // Protected platform table rejected even when source is in public
        assertThatThrownBy(() ->
            service.createJob(
                Map.of(
                    "name", "platform-table",
                    "sourceDatasetId", publicDs.getId().toString(),
                    "targetTable", "public.catalog_dataset",
                    "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
                ),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("受保护表");
    }

    @Test
    void failsWithoutCopyingUnmaskedDataWhenZeroRulesMatchSourceColumns() {
        CatalogDataset dataset = dataset("ods", "customer", "D01");
        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowedExact(eq(dataset), any())).thenReturn(true);

        SecurityMaskingJob job = service.createJob(
            Map.of(
                "name", "bad-rules",
                "sourceDatasetId", dataset.getId().toString(),
                "targetTable", "ods.customer_masked",
                "columnRules", List.of(Map.of("column", "non_existent_column", "strategy", "PHONE_MASK"))
            ),
            "alice"
        );
        when(jobRepo.findById(job.getId())).thenReturn(Optional.of(job));
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq("ods"), eq("customer")))
            .thenReturn(List.of("id", "phone", "email"));

        SecurityMaskingRun run = service.runJob(job.getId(), "alice");
        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(run.getErrorMessage()).contains("未匹配到源表");
        assertThat(job.getLastRunStatus()).isEqualTo("FAILED");
        // Strictly zero DDL / TRUNCATE / INSERT executed!
        verify(jdbcTemplate, never()).execute(anyString());
    }

    @Test
    void succeedsAndAppliesCaseInsensitiveMaskingExpressionWhenRulesMatch() {
        CatalogDataset dataset = dataset("ods", "customer", "D01");
        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowedExact(eq(dataset), any())).thenReturn(true);

        SecurityMaskingJob job = service.createJob(
            Map.of(
                "name", "valid-mask",
                "sourceDatasetId", dataset.getId().toString(),
                "targetTable", "ods.customer_masked",
                "columnRules", List.of(Map.of("column", "PHONE", "strategy", "PHONE_MASK"))
            ),
            "alice"
        );
        assertThat(job.getSourceTable()).isEqualTo("ods.customer");
        when(jobRepo.findById(job.getId())).thenReturn(Optional.of(job));
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq("ods"), eq("customer")))
            .thenReturn(List.of("id", "phone"));
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq("ods"), eq("customer_masked")))
            .thenReturn(List.of());
        when(jdbcTemplate.queryForObject(contains("SELECT count(*)"), eq(Long.class))).thenReturn(42L);

        SecurityMaskingRun run = service.runJob(job.getId(), "alice");
        assertThat(run.getStatus()).isEqualTo("SUCCESS");
        assertThat(run.getRowsProcessed()).isEqualTo(42L);
        verify(jdbcTemplate).execute(argThat((String sql) ->
            sql.startsWith("CREATE TABLE \"ods\".\"customer_masked\" AS SELECT ") &&
            sql.contains("left(\"phone\"::text, 3)")
        ));
    }

    @Test
    void rejectsExistingRegisteredTargetDatasetWithoutUpdateOrDeptPermission() {
        CatalogDataset sourceDs = dataset("ods", "customer", "D01");
        CatalogDataset targetDs = dataset("dwd", "finance_customer", "D02");
        when(datasetRepo.findById(sourceDs.getId())).thenReturn(Optional.of(sourceDs));
        when(accessChecker.canRead(sourceDs)).thenReturn(true);
        when(accessChecker.departmentAllowedExact(eq(sourceDs), any())).thenReturn(true);
        when(datasetRepo.findByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase("dwd", "finance_customer"))
            .thenReturn(List.of(targetDs));

        // 1. Target dataset registered, but caller lacks UPDATE permission -> rejected on createJob
        when(accessChecker.canPerform(targetDs, AssetAction.UPDATE)).thenReturn(false);
        assertThatThrownBy(() ->
            service.createJob(
                Map.of(
                    "name", "overwrite-other-dept",
                    "sourceDatasetId", sourceDs.getId().toString(),
                    "targetTable", "dwd.finance_customer",
                    "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
                ),
                "alice"
            )
        ).isInstanceOf(AccessDeniedException.class);

        // 2. Caller has UPDATE on createJob, but loses department ownership before runJob (State-Pull)
        when(accessChecker.canPerform(targetDs, AssetAction.UPDATE)).thenReturn(true);
        when(accessChecker.departmentAllowedExact(eq(targetDs), any())).thenReturn(true);
        SecurityMaskingJob job = service.createJob(
            Map.of(
                "name", "state-pull-check",
                "sourceDatasetId", sourceDs.getId().toString(),
                "targetTable", "dwd.finance_customer",
                "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
            ),
            "alice"
        );
        when(jobRepo.findById(job.getId())).thenReturn(Optional.of(job));

        // Revoke target department permission before runJob
        when(accessChecker.departmentAllowedExact(eq(targetDs), any())).thenReturn(false);
        assertThatThrownBy(() -> service.runJob(job.getId(), "alice"))
            .isInstanceOf(AccessDeniedException.class);
        verify(jdbcTemplate, never()).execute(anyString());
        verify(jdbcTemplate, never()).update(anyString());
    }

    @Test
    void rejectsUnregisteredExistingTableOutsideDedicatedMaskingSchemaUnlessOwnedByJob() {
        CatalogDataset sourceDs = dataset("ods", "customer", "D01");
        when(datasetRepo.findById(sourceDs.getId())).thenReturn(Optional.of(sourceDs));
        when(accessChecker.canRead(sourceDs)).thenReturn(true);
        when(accessChecker.departmentAllowedExact(eq(sourceDs), any())).thenReturn(true);
        when(datasetRepo.findByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase("ods", "preexisting_raw"))
            .thenReturn(List.of());

        SecurityMaskingJob job = service.createJob(
            Map.of(
                "name", "unregistered-existing",
                "sourceDatasetId", sourceDs.getId().toString(),
                "targetTable", "ods.preexisting_raw",
                "writeMode", "APPEND",
                "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
            ),
            "alice"
        );
        when(jobRepo.findById(job.getId())).thenReturn(Optional.of(job));
        when(runRepo.findTop50ByJobIdOrderByStartedAtDesc(job.getId())).thenReturn(List.of());
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq("ods"), eq("customer")))
            .thenReturn(List.of("id", "phone"));
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq("ods"), eq("preexisting_raw")))
            .thenReturn(List.of("id", "phone"));

        // Existing unregistered physical table in ods with no prior run -> fail closed
        SecurityMaskingRun blockedRun = service.runJob(job.getId(), "alice");
        assertThat(blockedRun.getStatus()).isEqualTo("FAILED");
        assertThat(blockedRun.getErrorMessage()).isEqualTo("目标物理表已存在且未登记为授权脱敏目标，拒绝覆写或追加");
        verify(jdbcTemplate, never()).execute(anyString());
        verify(jdbcTemplate, never()).update(anyString());

        // When a prior SUCCESS run of this exact job owns ods.preexisting_raw, APPEND succeeds
        SecurityMaskingRun priorRun = new SecurityMaskingRun();
        priorRun.setId(UUID.randomUUID());
        priorRun.setJobId(job.getId());
        priorRun.setStatus("SUCCESS");
        priorRun.setLogText("源数据集=" + sourceDs.getId() + ", 源表=ods.customer, 目标表=ods.preexisting_raw, 模式=OVERWRITE\n");
        when(runRepo.findTop50ByJobIdOrderByStartedAtDesc(job.getId())).thenReturn(List.of(priorRun));
        when(jdbcTemplate.update(startsWith("INSERT INTO \"ods\".\"preexisting_raw\""))).thenReturn(5);

        SecurityMaskingRun ownedRun = service.runJob(job.getId(), "alice");
        assertThat(ownedRun.getStatus()).isEqualTo("SUCCESS");
        assertThat(ownedRun.getRowsProcessed()).isEqualTo(5L);
    }

    @Test
    void countsOnlyNewlyInsertedRowsOnAppendAndOverwriteNotHistoricalRows() {
        CatalogDataset sourceDs = dataset("ods", "customer", "D01");
        when(datasetRepo.findById(sourceDs.getId())).thenReturn(Optional.of(sourceDs));
        when(accessChecker.canRead(sourceDs)).thenReturn(true);
        when(accessChecker.departmentAllowedExact(eq(sourceDs), any())).thenReturn(true);

        // APPEND into existing table in dedicated masking schema (historical 100 rows exist; only 7 inserted)
        SecurityMaskingJob appendJob = service.createJob(
            Map.of(
                "name", "append-delta",
                "sourceDatasetId", sourceDs.getId().toString(),
                "targetTable", "masked.customer_append",
                "writeMode", "APPEND",
                "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
            ),
            "alice"
        );
        when(jobRepo.findById(appendJob.getId())).thenReturn(Optional.of(appendJob));
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq("ods"), eq("customer")))
            .thenReturn(List.of("id", "phone"));
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq("masked"), eq("customer_append")))
            .thenReturn(List.of("id", "phone"));
        when(jdbcTemplate.update(startsWith("INSERT INTO \"masked\".\"customer_append\""))).thenReturn(7);
        when(jdbcTemplate.queryForObject(contains("SELECT count(*)"), eq(Long.class))).thenReturn(107L);

        SecurityMaskingRun appendRun = service.runJob(appendJob.getId(), "alice");
        assertThat(appendRun.getStatus()).isEqualTo("SUCCESS");
        assertThat(appendRun.getRowsProcessed()).isEqualTo(7L);
        verify(jdbcTemplate, never()).queryForObject(contains("SELECT count(*)"), eq(Long.class));

        // OVERWRITE into existing table in dedicated masking schema -> TRUNCATE + update() delta count
        SecurityMaskingJob overwriteJob = service.createJob(
            Map.of(
                "name", "overwrite-delta",
                "sourceDatasetId", sourceDs.getId().toString(),
                "targetTable", "dts_masked.customer_overwrite",
                "writeMode", "OVERWRITE",
                "columnRules", List.of(Map.of("column", "phone", "strategy", "PHONE_MASK"))
            ),
            "alice"
        );
        when(jobRepo.findById(overwriteJob.getId())).thenReturn(Optional.of(overwriteJob));
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq("dts_masked"), eq("customer_overwrite")))
            .thenReturn(List.of("id", "phone"));
        when(jdbcTemplate.update(startsWith("INSERT INTO \"dts_masked\".\"customer_overwrite\""))).thenReturn(12);

        SecurityMaskingRun overwriteRun = service.runJob(overwriteJob.getId(), "alice");
        assertThat(overwriteRun.getStatus()).isEqualTo("SUCCESS");
        assertThat(overwriteRun.getRowsProcessed()).isEqualTo(12L);
        verify(jdbcTemplate).execute("TRUNCATE TABLE \"dts_masked\".\"customer_overwrite\"");
        verify(jdbcTemplate, never()).queryForObject(contains("SELECT count(*)"), eq(Long.class));
    }

    private CatalogDataset dataset(String schema, String table, String ownerDept) {
        CatalogDataset ds = new CatalogDataset();
        ds.setId(UUID.randomUUID());
        ds.setName(table);
        ds.setHiveDatabase(schema);
        ds.setHiveTable(table);
        ds.setOwnerDept(ownerDept);
        ds.setEnabled(Boolean.TRUE);
        return ds;
    }
}
