package com.yuzhi.dts.analytics.service.projectcockpit;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.config.AnalyticsOutboundPlatformProperties;
import com.yuzhi.dts.analytics.service.ProjectCockpitService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Exercises the current PJM delivery contract without installing any retired tables. */
@EnabledIfSystemProperty(named = "dts.cockpit.test.jdbc", matches = ".+")
class ProjectCockpitCurrentDeliveryPostgresTest {
    private JdbcTemplate jdbc;
    private ProjectCockpitWarehouseProperties properties;
    private ProjectCockpitWarehouseGateway warehouse;
    private ProjectCockpitSourceAccess access;

    @BeforeEach
    void prepareCurrentContract() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
            System.getProperty("dts.cockpit.test.jdbc"), "postgres", ""));
        assertThat(jdbc.queryForObject("select current_database()", String.class)).isEqualTo("cockpit_contract_test");
        jdbc.execute("drop schema if exists public cascade; create schema public");
        // Names and types exposed by the current package's ODS/DWD models.
        jdbc.execute("""
            create table ods_project_subject_domain_v2 (
                id bigint primary key, project_no text, subsystem text, node_task text,
                node_type text, owner text, dept text, plan_date text, actual_date text,
                completion_status text, risk_level text, _dts_import_time timestamptz
            );
            create table biz_dwd_project_node_v2 (
                node_id text, source_row_id bigint, project_no text, subsystem text, node_task text,
                node_type_label text, owner text, dept text, project_manager text,
                plan_date date, original_plan_date date, delay_expected_date date, actual_date date,
                completion_status_label text, risk_level_label text, delay_days int,
                incomplete_reason text, delay_impact text, is_important_node boolean,
                is_major_node boolean, is_milestone_node boolean,
                source_imported_at timestamptz, etl_time timestamptz
            )
            """);
        properties = new ProjectCockpitWarehouseProperties();
        properties.setEnabled(true);
        properties.setPlatformSourceId(java.util.UUID.fromString("11111111-1111-1111-1111-111111111111"));
        var beans = new StaticListableBeanFactory();
        beans.addBean("projectCockpitWarehouseJdbcTemplate", jdbc);
        access = org.mockito.Mockito.mock(ProjectCockpitSourceAccess.class);
        org.mockito.Mockito.when(access.authorize()).thenReturn(new ProjectCockpitSourceAccess.Decision(true, "READY", ""));
        warehouse = new ProjectCockpitWarehouseGateway(properties, beans.getBeanProvider(JdbcTemplate.class), access);
    }

    @Test
    void readsNodesFromTheCurrentDeliveryWithoutLegacyEnrichmentOrBatchTables() {
        insertNode();
        var snapshot = warehouse.loadSnapshot();
        assertThat(snapshot.ready()).isTrue();
        assertThat(snapshot.nodes()).singleElement().satisfies(node -> {
            assertThat(node.nodeId()).isEqualTo("project_node:1");
            assertThat(node.projectNo()).isEqualTo("PJM-01");
            assertThat(node.nodeTask()).isEqualTo("设备验收");
            assertThat(node.actualDate()).isEqualTo(java.time.LocalDate.parse("2026-10-20"));
        });
    }

    @Test
    void rawComparisonKeepsInvalidPlanDatesAndDoesNotDependOnLegacyTables() {
        insertNode();
        jdbc.update("""
            insert into ods_project_subject_domain_v2
            (id, project_no, subsystem, node_task, plan_date) values (2, 'PJM-01', '测量', '坏日期', '未确定')
            """);
        assertThat(warehouse.loadRawMetricRows()).hasSize(2).anySatisfy(row -> {
            assertThat(row.nodeTask()).isEqualTo("坏日期");
            assertThat(row.planDate()).isEqualTo("未确定");
        });
    }

    @Test
    void missingModelsAreReportedAsNotInstalledInsteadOfEmptyBusinessData() {
        jdbc.execute("drop table biz_dwd_project_node_v2");
        assertThat(payload().path("dataState").path("status").asText()).isEqualTo("MODEL_NOT_INSTALLED");
        assertThat(payload().path("dataState").path("message").asText()).contains("项目模型", "构建");
    }

    @Test
    void anInstalledEmptyModelIsDistinguishedFromMissingModels() {
        assertThat(payload().path("dataState").path("status").asText()).isEqualTo("EMPTY");
        assertThat(payload().path("dataState").path("message").asText()).contains("无数据");
    }

    @Test
    void incompatibleColumnsAreReportedAsQueryFailureInsteadOfEmptyData() {
        jdbc.execute("alter table biz_dwd_project_node_v2 drop column node_id");
        assertThat(payload().path("dataState").path("status").asText()).isEqualTo("QUERY_FAILED");
    }

    @Test
    void disabledWarehouseDoesNotAttemptQueries() {
        properties.setEnabled(false);
        jdbc.execute("drop schema public cascade");
        assertThat(payload().path("dataState").path("status").asText()).isEqualTo("DISABLED");
    }

    @Test
    void sourceStatusUsesTheInstalledModelRatherThanTheRemovedPlatformEndpoint() {
        try (var context = new AnnotationConfigApplicationContext()) {
            var outbound = new AnalyticsOutboundPlatformProperties();
            outbound.setBaseUrl("http://127.0.0.1:1");
            context.registerBean(RestTemplateBuilder.class, () -> new RestTemplateBuilder());
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.registerBean(AnalyticsOutboundPlatformProperties.class, () -> outbound);
            context.registerBean(ProjectCockpitWarehouseGateway.class, () -> warehouse);
            context.registerBean(ProjectCockpitTopicBindingGateway.class);
            context.refresh();
            var state = context.getBean(ProjectCockpitTopicBindingGateway.class).currentProjectManagementState();
            assertThat(state.bound()).isTrue();
            assertThat(state.status()).isEqualTo("已配置");
            assertThat(state.tableName()).isEqualTo("biz_dwd_project_node_v2");
        }
    }

    @Test
    void supportPageNamesOnlyTheDeliveredModelsAndExplainsProjectGrouping() {
        insertNode();
        String text = payload().toString();
        assertThat(text).contains("biz_dwd_project_node_v2", "ods_project_subject_domain_v2", "项目编号", "分系统");
        assertThat(text).doesNotContain("pm_ods_project_progress_batch", "biz_dwd_project_node_enriched", "pm_dim_major_project");
    }

    @Test
    void installedModelsStillRequireARegisteredSourceBinding() {
        insertNode();
        properties.setPlatformSourceId(null);
        var snapshot = warehouse.loadSnapshot();
        assertThat(snapshot.ready()).isFalse();
        assertThat(snapshot.status()).isEqualTo("SOURCE_BINDING_REQUIRED");
        assertThat(snapshot.nodes()).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(access);
    }

    @Test
    void deniedReadersDoNotReachEitherBusinessQuery() {
        insertNode();
        // A business SELECT would fail; authorization must take precedence.
        jdbc.execute("alter table biz_dwd_project_node_v2 drop column node_id");
        org.mockito.Mockito.when(access.authorize()).thenReturn(
            new ProjectCockpitSourceAccess.Decision(false, "PERMISSION_DENIED", "无查看权限"));
        var snapshot = warehouse.loadSnapshot();
        assertThat(snapshot.status()).isEqualTo("PERMISSION_DENIED");
        assertThat(snapshot.nodes()).isEmpty();
        assertThat(warehouse.loadRawMetricRows()).isEmpty();
    }

    @Test
    void missingJdbcConfigurationCannotReadBusinessRows() {
        var beans = new StaticListableBeanFactory();
        var unconfigured = new ProjectCockpitWarehouseGateway(properties, beans.getBeanProvider(JdbcTemplate.class), access);
        assertThat(unconfigured.loadSnapshot().status()).isEqualTo("DISABLED");
        org.mockito.Mockito.verifyNoInteractions(access);
    }

    @Test
    void sourceWhitespaceDoesNotChangeTheNormalizedProjectGroupingIdentity() {
        insertNode();
        jdbc.update("update ods_project_subject_domain_v2 set project_no = ' PJM-01 ', subsystem = ' 测量 '");
        var raw = warehouse.loadRawMetricRows().getFirst();
        var normalized = warehouse.loadSnapshot().nodes().getFirst();
        assertThat(raw.majorProjectId()).isEqualTo(normalized.majorProjectId());
        assertThat(raw.subprojectId()).isEqualTo(normalized.subprojectId());
    }

    private com.fasterxml.jackson.databind.node.ObjectNode payload() {
        var topics = org.mockito.Mockito.mock(ProjectCockpitTopicBindingGateway.class);
        var service = new ProjectCockpitService(new ObjectMapper(), new ProjectCockpitMasterDataGateway(), topics, warehouse);
        return service.dataSupport(new ProjectCockpitService.Filters(null, null, null, null, null));
    }

    private void insertNode() {
        jdbc.execute("""
            insert into ods_project_subject_domain_v2
            (id,project_no,subsystem,node_task,node_type,owner,dept,plan_date,actual_date,completion_status,risk_level,_dts_import_time)
            values (1,'PJM-01','测量','设备验收','里程碑','张工','信息部','2026-10-19','2026-10-20','已完成','高','2026-10-18T00:00:00Z');
            insert into biz_dwd_project_node_v2
            (node_id,source_row_id,project_no,subsystem,node_task,node_type_label,owner,dept,project_manager,
             plan_date,actual_date,completion_status_label,risk_level_label,delay_days,is_important_node,
             is_major_node,is_milestone_node,source_imported_at,etl_time)
            values ('project_node:1',1,'PJM-01','测量','设备验收','里程碑','张工','信息部','王工',
             '2026-10-19','2026-10-20','已完成','高',1,false,false,true,'2026-10-18T00:00:00Z','2026-10-21T00:00:00Z')
            """);
    }
}
