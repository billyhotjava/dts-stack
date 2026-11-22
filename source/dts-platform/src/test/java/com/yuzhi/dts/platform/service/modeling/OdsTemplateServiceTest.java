package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.PlatformInboundServiceAuthProperties;
import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository;
import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository.StoredTemplate;
import com.yuzhi.dts.platform.security.ServiceDependencyAuthenticationFilter;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateColumn;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateDiff;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateView;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.UpsertCommand;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.UpsertResult;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Column;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SemanticMetadata;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SqlArtifact;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class OdsTemplateServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void parsesColumnLengthPrecisionScaleAndDetectsWideningVsNarrowingDiffs() {
        var c1 = OdsTemplateColumn.of("id", "主键", "bigint", false, true, true, null, "主键");
        var c2 = OdsTemplateColumn.of("subject_code", "科目编码", "varchar(500)", true, false, false, null, "科目编码");
        var c3 = OdsTemplateColumn.of("amount", "金额", "numeric(12, 2)", true, false, false, null, "金额");
        var c4 = OdsTemplateColumn.of("legacy_flag", "旧标志", "integer", true, false, false, null, "旧标志");

        assertThat(c2.length()).isEqualTo(500);
        assertThat(c3.precision()).isEqualTo(12);
        assertThat(c3.scale()).isEqualTo(2);

        var v2 = List.of(
            c1,
            OdsTemplateColumn.of("subject_code", "科目编码", "varchar(1000)", true, false, false, null, "科目编码"),
            OdsTemplateColumn.of("amount", "金额", "numeric(18, 4)", true, false, false, null, "金额"),
            OdsTemplateColumn.of("extra_note", "备注", "text", true, false, false, null, "备注")
        );
        OdsTemplateDiff diff = OdsTemplateService.computeDiff(1, List.of(c1, c2, c3, c4), 2, v2);
        assertThat(diff.addedColumns()).extracting(OdsTemplateColumn::name).containsExactly("extra_note");
        assertThat(diff.widenedColumns()).extracting(OdsTemplateContract.ColumnChange::name).containsExactly("subject_code", "amount");
        assertThat(diff.removedColumns()).extracting(OdsTemplateColumn::name).containsExactly("legacy_flag");
        assertThat(diff.narrowedColumns()).isEmpty();

        OdsTemplateDiff narrowedDiff = OdsTemplateService.computeDiff(
            2,
            v2,
            3,
            List.of(
                c1,
                OdsTemplateColumn.of("subject_code", "科目编码", "varchar(200)", true, false, false, null, "科目编码"),
                OdsTemplateColumn.of("amount", "金额", "numeric(10, 2)", true, false, false, null, "金额"),
                OdsTemplateColumn.of("extra_note", "备注", "text", true, false, false, null, "备注")
            )
        );
        assertThat(narrowedDiff.narrowedColumns()).extracting(OdsTemplateContract.ColumnChange::name).containsExactly("subject_code", "amount");
    }

    @Test
    void recognizesAllFiveRealModelPackagesOdsFilesWithoutModifyingPackages() throws Exception {
        Path modelingRoot = Path.of("worklog/v2.2.4/s10/datagovernance/03-modeling");
        if (!Files.isDirectory(modelingRoot)) {
            modelingRoot = Path.of("../../worklog/v2.2.4/s10/datagovernance/03-modeling");
        }
        assertThat(Files.isDirectory(modelingRoot)).isTrue();
        OdsTemplateService service = new OdsTemplateService(mock(OdsTemplateRepository.class), mapper, "default");

        int recognizedCount = 0;
        for (String pkg : List.of("finance", "pjm", "eqp", "patent", "research-contract")) {
            Path odsDir = modelingRoot.resolve(pkg).resolve("dbt/models/ods");
            assertThat(Files.isDirectory(odsDir)).as("ods dir for package " + pkg).isTrue();
            try (var files = Files.list(odsDir)) {
                List<Path> sqlFiles = files.filter(p -> p.toString().endsWith(".sql")).toList();
                assertThat(sqlFiles).as("ods sql files in " + pkg).isNotEmpty();
                for (Path sqlFile : sqlFiles) {
                    String sql = Files.readString(sqlFile);
                    assertThat(ModelOdsStructureSupport.isOdsLandingSql(sql))
                        .as("recognize ODS landing template: " + sqlFile)
                        .isTrue();
                    String name = sqlFile.getFileName().toString().replace(".sql", "");
                    PackageModel model = new PackageModel(
                        "model." + pkg + "." + name,
                        name,
                        "test desc",
                        "models/ods/" + name + ".sql",
                        new SqlArtifact(sql, "a".repeat(64), null, null, sql, "a".repeat(64), "raw"),
                        "dts_schema_only",
                        Map.of("dts_ods_landing", true, "materialized", "dts_schema_only"),
                        List.of("ODS", pkg),
                        List.of(new Column("id", "自增主键", "bigint", "KEY", List.of("not_null"))),
                        List.of(),
                        List.of(),
                        new SemanticMetadata("SOURCE", "ODS", null, null, null, pkg.toUpperCase(), List.of(), List.of(), Map.of(), null, null, null, null, false),
                        null
                    );
                    assertThat(ModelOdsStructureSupport.isOdsLandingTemplate(model)).isTrue();
                    UpsertCommand cmd = service.extractCommand("default", model, pkg, "b".repeat(64), "2026-11-22", null, null, "DEPT_FIN", "tester");
                    assertThat(cmd.tableName()).isEqualTo(name);
                    assertThat(cmd.columns()).isNotEmpty();
                    assertThat(cmd.primaryKeys()).contains("id");
                    recognizedCount++;
                }
            }
        }
        assertThat(recognizedCount).isGreaterThanOrEqualTo(5);
    }

    @Test
    void upsertIsIdempotentWhenUnchangedAndBumpsRevisionWithDiffWhenChanged() {
        OdsTemplateRepository repo = mock(OdsTemplateRepository.class);
        OdsTemplateService service = new OdsTemplateService(repo, mapper, "default");
        AtomicReference<StoredTemplate> state = new AtomicReference<>();

        when(repo.findByPackageAndTable(eq("default"), eq("finance"), eq("ods_finance_budget")))
            .thenAnswer(inv -> Optional.ofNullable(state.get()));
        when(repo.findById(eq("default"), any()))
            .thenAnswer(inv -> Optional.ofNullable(state.get()));
        org.mockito.Mockito.doAnswer(inv -> {
            UUID id = inv.getArgument(0);
            String code = inv.getArgument(2);
            String pkg = inv.getArgument(3);
            String schema = inv.getArgument(4);
            String table = inv.getArgument(5);
            String displayName = inv.getArgument(6);
            String desc = inv.getArgument(7);
            UUID domainId = inv.getArgument(8);
            String domainCode = inv.getArgument(9);
            UUID planId = inv.getArgument(10);
            String ownerDept = inv.getArgument(11);
            List<String> tags = inv.getArgument(12);
            List<OdsTemplateColumn> cols = inv.getArgument(13);
            List<String> pks = inv.getArgument(14);
            int rev = inv.getArgument(15);
            String checksum = inv.getArgument(16);
            String origin = inv.getArgument(17);
            state.set(new StoredTemplate(
                new OdsTemplateView(id, code, pkg, schema, table, displayName, desc, domainId, domainCode, planId, ownerDept, rev, cols, pks, tags, origin, null, null, Instant.now()),
                checksum,
                null
            ));
            return null;
        }).when(repo).insertTemplate(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), anyList(), anyList(), anyList(), anyInt(), any(), any(), any(), any(), any(), any(), any());
        org.mockito.Mockito.doAnswer(inv -> {
            StoredTemplate prev = state.get();
            List<OdsTemplateColumn> cols = inv.getArgument(10);
            int rev = inv.getArgument(12);
            String checksum = inv.getArgument(13);
            OdsTemplateView v = prev.view();
            state.set(new StoredTemplate(
                new OdsTemplateView(v.id(), v.code(), v.packageKey(), v.schemaName(), v.tableName(), v.displayName(), v.description(), v.domainId(), v.domainCode(), v.planId(), v.ownerDept(), rev, cols, v.primaryKeys(), v.tags(), v.sourceOrigin(), null, null, Instant.now()),
                checksum,
                null
            ));
            return null;
        }).when(repo).updateTemplate(any(), any(), any(), any(), any(), any(), any(), any(), any(), anyList(), anyList(), anyList(), anyInt(), any(), any(), any(), any(), any(), any(), any());

        List<OdsTemplateColumn> v1Cols = List.of(
            OdsTemplateColumn.of("id", "主键", "bigint", false, true, true, null, null),
            OdsTemplateColumn.of("budget_no", "预算号", "varchar(200)", true, false, false, null, null)
        );
        UpsertCommand cmd1 = new UpsertCommand("default", "finance", "public", "ods_finance_budget", "预算", null, null, "FIN", null, "DEPT_FIN", v1Cols, List.of("id"), List.of("ODS"), "PACKAGE_IMPORT", null, null, null, "u1");
        UpsertResult r1 = service.upsert(cmd1);
        assertThat(r1.created()).isTrue();
        assertThat(r1.template().revision()).isEqualTo(1);

        // Same content -> no revision bump
        UpsertResult r2 = service.upsert(cmd1);
        assertThat(r2.created()).isFalse();
        assertThat(r2.revisionBumped()).isFalse();
        assertThat(r2.template().revision()).isEqualTo(1);

        // Widened column + new column -> revision 2 with diff
        List<OdsTemplateColumn> v2Cols = List.of(
            OdsTemplateColumn.of("id", "主键", "bigint", false, true, true, null, null),
            OdsTemplateColumn.of("budget_no", "预算号", "varchar(500)", true, false, false, null, null),
            OdsTemplateColumn.of("dept_name", "部门", "varchar(200)", true, false, false, null, null)
        );
        UpsertCommand cmd2 = new UpsertCommand("default", "finance", "public", "ods_finance_budget", "预算", null, null, "FIN", null, "DEPT_FIN", v2Cols, List.of("id"), List.of("ODS"), "PACKAGE_IMPORT", null, null, null, "u1");
        UpsertResult r3 = service.upsert(cmd2);
        assertThat(r3.revisionBumped()).isTrue();
        assertThat(r3.template().revision()).isEqualTo(2);
        assertThat(r3.diff().addedColumns()).extracting(OdsTemplateColumn::name).containsExactly("dept_name");
        assertThat(r3.diff().widenedColumns()).extracting(OdsTemplateContract.ColumnChange::name).containsExactly("budget_no");
    }

    @Test
    void enforcesDepartmentVisibilityForUserApiAndAllowsIngestionServiceOnInternalFilter() throws Exception {
        OdsTemplateRepository repo = mock(OdsTemplateRepository.class);
        OdsTemplateService service = new OdsTemplateService(repo, mapper, "default");
        UUID id = UUID.randomUUID();
        OdsTemplateView otherDeptTemplate = new OdsTemplateView(
            id, "finance:ods_fin", "finance", "public", "ods_fin", "财务", null,
            null, "FIN", null, "DEPT_FIN", 1, List.of(), List.of(), List.of(), "PACKAGE_IMPORT", null, null, Instant.now()
        );
        when(repo.findByCodeOrTableName("default", id.toString()))
            .thenReturn(Optional.of(new StoredTemplate(otherDeptTemplate, "a".repeat(64), null)));
        when(repo.canDepartmentRead("default", otherDeptTemplate, null)).thenReturn(false);

        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("deptUser", null, List.of(new SimpleGrantedAuthority("ROLE_DEPT_DATA_DEV")))
        );
        assertThatThrownBy(() -> service.getForCurrentUser(id.toString()))
            .isInstanceOf(ModelSpecException.class)
            .hasMessageContaining("ODS 模板不存在或无权访问");

        // Internal service authentication filter allows dts-ingestion on /api/internal/modeling/ods-templates/**
        PlatformInboundServiceAuthProperties props = new PlatformInboundServiceAuthProperties();
        props.setEnabled(true);
        props.setTrustedServices(Map.of("dts-ingestion", "ing-token", "dts-analytics", "ana-token"));
        ServiceDependencyAuthenticationFilter filter = new ServiceDependencyAuthenticationFilter(props);

        SecurityContextHolder.clearContext();
        MockHttpServletRequest okReq = new MockHttpServletRequest("GET", "/api/internal/modeling/ods-templates/ods_finance_budget");
        okReq.addHeader("X-DTS-Service", "dts-ingestion");
        okReq.addHeader("X-DTS-Service-Token", "ing-token");
        filter.doFilter(okReq, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo("service:dts-ingestion");

        SecurityContextHolder.clearContext();
        MockHttpServletRequest deniedReq = new MockHttpServletRequest("GET", "/api/internal/modeling/ods-templates");
        deniedReq.addHeader("X-DTS-Service", "dts-analytics");
        deniedReq.addHeader("X-DTS-Service-Token", "ana-token");
        filter.doFilter(deniedReq, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void liquibaseMasterRegistersOdsTemplateChangelogWithExpectedTables() throws Exception {
        String master;
        try (var in = getClass().getResourceAsStream("/config/liquibase/master.xml")) {
            assertThat(in).isNotNull();
            master = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        assertThat(master)
            .contains("config/liquibase/changelog/20261122_01_modeling_ods_template.xml")
            .contains("relativeToChangelogFile=\"false\"");

        String changelog;
        try (var in = getClass().getResourceAsStream("/config/liquibase/changelog/20261122_01_modeling_ods_template.xml")) {
            assertThat(in).isNotNull();
            changelog = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        assertThat(changelog)
            .contains("modeling_ods_template")
            .contains("modeling_ods_template_revision")
            .contains("modeling_ods_table_readiness_confirmation");
    }
}
