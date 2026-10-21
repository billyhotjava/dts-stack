package com.yuzhi.dts.analytics.service.projectcockpit;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class ProjectCockpitWarehouseGateway {
    private static final Logger log = LoggerFactory.getLogger(ProjectCockpitWarehouseGateway.class);
    private static final List<String> READY_STATUSES = List.of("MODELED", "READY", "SUCCESS");
    private final ProjectCockpitWarehouseProperties properties;
    private final JdbcTemplate jdbcTemplate;
    private final ProjectCockpitSourceAccess sourceAccess;

    public ProjectCockpitWarehouseGateway(
            ProjectCockpitWarehouseProperties properties,
            @Qualifier("projectCockpitWarehouseJdbcTemplate") ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
            ProjectCockpitSourceAccess sourceAccess) {
        this.properties = properties;
        this.jdbcTemplate = jdbcTemplateProvider.getIfAvailable();
        this.sourceAccess = sourceAccess;
        if (this.jdbcTemplate != null) this.jdbcTemplate.setQueryTimeout(30);
    }

    /** Current delivery uses model source bindings rather than the retired topic-binding API. */
    public SourceModelState currentSourceState() {
        if (!properties.isEnabled() || jdbcTemplate == null) {
            return new SourceModelState("DISABLED", "项目数仓读取未配置，请先配置项目数仓连接。");
        }
        try {
            Boolean installed = jdbcTemplate.queryForObject("""
                select to_regclass('public.ods_project_subject_domain_v2') is not null
                   and to_regclass('public.biz_dwd_project_node_v2') is not null
                """, Boolean.class);
            if (!Boolean.TRUE.equals(installed)) {
                return new SourceModelState("MODEL_NOT_INSTALLED",
                    "项目模型尚未安装或构建，请在模型工作台导入并构建项目管理模型，确认数仓连接与模型所在数据库一致。");
            }
            if (properties.getPlatformSourceId() == null) {
                return new SourceModelState("SOURCE_BINDING_REQUIRED", "项目模型已安装，项目数仓尚未关联平台数据源，请先完成来源关联。");
            }
            return new SourceModelState("READY", "项目模型来源已配置，使用当前交付的项目节点明细。");
        } catch (DataAccessException ex) {
            log.warn("Project cockpit source check failed: {}", ex.getClass().getSimpleName());
            return new SourceModelState("QUERY_FAILED", "项目模型来源读取失败，请检查数仓连接和查询权限后重试。");
        }
    }

    public ProjectCockpitWarehouseSnapshot loadSnapshot() {
        SourceModelState source = currentSourceState();
        if ("DISABLED".equals(source.status())) {
            return ProjectCockpitWarehouseSnapshot.disabled();
        }
        if (!"READY".equals(source.status())) {
            return new ProjectCockpitWarehouseSnapshot(true, null, List.of(), source.status(), source.message());
        }
        var access = sourceAccess.authorize();
        if (!access.allowed()) {
            return new ProjectCockpitWarehouseSnapshot(true, null, List.of(), access.status(), access.message());
        }
        try {
            List<ProjectCockpitWarehouseNode> rows = loadNodeRows();
            ProjectCockpitBatchSummary batch = loadLatestBatch();
            return new ProjectCockpitWarehouseSnapshot(true, batch, rows,
                rows.isEmpty() ? "EMPTY" : "READY",
                rows.isEmpty() ? "项目模型已安装，当前节点明细无数据，请检查来源接入与模型构建结果。"
                    : "已读取项目节点模型；按项目编号和分系统分组，独立项目主数据尚未接入。");
        } catch (DataAccessException ex) {
            log.warn("Project cockpit current model query failed: {}", ex.getClass().getSimpleName());
            return new ProjectCockpitWarehouseSnapshot(true, null, List.of(), "QUERY_FAILED",
                "项目模型查询失败，请核对当前交付模型的字段结构、数仓连接和查询权限后重试。");
        }
    }

    public List<ProjectCockpitRawMetricRow> loadRawMetricRows() {
        if (!"READY".equals(currentSourceState().status())) {
            return List.of();
        }
        if (!sourceAccess.authorize().allowed()) {
            return List.of();
        }
        // Read the actual ODS rows, including invalid dates that the DWD excludes.
        return jdbcTemplate.query("""
            select o.project_no, o.subsystem, o.node_task, o.node_type, o.owner, o.dept,
                   o.plan_date, o.actual_date, o.completion_status, o.risk_level,
                   nullif(trim(o.project_no), '') as major_project_id,
                   nullif(trim(o.project_no), '') as major_project_name,
                   case when nullif(trim(o.subsystem), '') is not null
                        then 'subproject:' || md5(json_build_array(nullif(trim(o.project_no), ''), nullif(trim(o.subsystem), ''))::text)
                   end as subproject_id,
                   nullif(trim(o.subsystem), '') as subproject_name
              from public.ods_project_subject_domain_v2 o
             order by o.project_no, o.subsystem, o.id
            """,
            (rs, rowNum) -> new ProjectCockpitRawMetricRow(
                rs.getString("project_no"), rs.getString("subsystem"), rs.getString("node_task"),
                rs.getString("node_type"), rs.getString("owner"), rs.getString("dept"),
                rs.getString("plan_date"), rs.getString("actual_date"), rs.getString("completion_status"),
                rs.getString("risk_level"), rs.getString("major_project_id"), rs.getString("major_project_name"),
                rs.getString("subproject_id"), rs.getString("subproject_name")));
    }

    private ProjectCockpitBatchSummary loadLatestBatch() {
        // The current package has no upload-batch ledger or original file-name column.
        // Report model refresh/coverage evidence; do not invent a file or batch identifier.
        return jdbcTemplate.queryForObject("""
            with source as (
                select count(*) as total_rows, max(_dts_import_time) as uploaded_at
                  from public.ods_project_subject_domain_v2
            )
            select source.total_rows, source.uploaded_at, count(d.node_id) as valid_rows,
                   max(d.etl_time) as refreshed_at,
                   greatest(source.total_rows - count(d.node_id), 0) as excluded_rows,
                   case when source.total_rows = 0 then 0
                        else least(1.0, count(d.node_id)::numeric / source.total_rows) end as coverage_rate,
                   count(d.node_id) filter (where nullif(trim(d.subsystem), '') is null) as unmapped_count
              from source
              left join public.biz_dwd_project_node_v2 d on true
             group by source.total_rows, source.uploaded_at
            """,
            (rs, rowNum) -> new ProjectCockpitBatchSummary(
                "", "", toLocalDateTime(rs.getTimestamp("uploaded_at")),
                toLocalDateTime(rs.getTimestamp("refreshed_at")), "READY",
                rs.getInt("total_rows"), rs.getInt("valid_rows"), rs.getInt("excluded_rows"),
                rs.getInt("excluded_rows"), rs.getDouble("coverage_rate"),
                rs.getInt("unmapped_count"), rs.getInt("valid_rows")));
    }

    private List<ProjectCockpitWarehouseNode> loadNodeRows() {
        return jdbcTemplate.query("""
            select node_id, project_no, subsystem, node_task, node_type_label as node_type,
                   owner, dept, project_manager, plan_date, original_plan_date, delay_expected_date,
                   actual_date, completion_status_label as completion_status, risk_level_label as risk_level,
                   delay_days, null::text as delay_reason_category,
                   project_no as major_project_id, project_no as major_project_name,
                   case when nullif(trim(subsystem), '') is not null
                        then 'subproject:' || md5(json_build_array(project_no, subsystem)::text)
                   end as subproject_id,
                   nullif(trim(subsystem), '') as subproject_name,
                   incomplete_reason, delay_impact,
                   (coalesce(is_important_node, false) or coalesce(is_major_node, false)) as is_key_node,
                   is_milestone_node as is_milestone,
                   null::text as major_project_owner_dept, null::text as major_project_owner_leader,
                   null::text as subproject_owner_dept, null::text as subproject_owner_user
              from public.biz_dwd_project_node_v2
             order by project_no, subsystem, plan_date, node_id
            """,
            (rs, rowNum) -> new ProjectCockpitWarehouseNode(
                rs.getString("node_id"), rs.getString("project_no"), rs.getString("subsystem"),
                rs.getString("node_task"), rs.getString("node_type"), rs.getString("owner"), rs.getString("dept"),
                rs.getString("project_manager"), toLocalDate(rs.getDate("plan_date")),
                toLocalDate(rs.getDate("original_plan_date")), toLocalDate(rs.getDate("delay_expected_date")),
                toLocalDate(rs.getDate("actual_date")), rs.getString("completion_status"), rs.getString("risk_level"),
                rs.getInt("delay_days"), rs.getString("delay_reason_category"), rs.getString("major_project_id"),
                rs.getString("major_project_name"), rs.getString("subproject_id"), rs.getString("subproject_name"),
                rs.getString("incomplete_reason"), rs.getString("delay_impact"), rs.getBoolean("is_key_node"),
                rs.getBoolean("is_milestone"), rs.getString("major_project_owner_dept"),
                rs.getString("major_project_owner_leader"), rs.getString("subproject_owner_dept"),
                rs.getString("subproject_owner_user")));
    }

    private LocalDate toLocalDate(Date value) {
        return value == null ? null : value.toLocalDate();
    }

    private LocalDateTime toLocalDateTime(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    public record SourceModelState(String status, String message) {}

    public record ProjectCockpitWarehouseSnapshot(
            boolean warehouseEnabled,
            ProjectCockpitBatchSummary batch,
            List<ProjectCockpitWarehouseNode> nodes,
            String status,
            String message) {
        public ProjectCockpitWarehouseSnapshot(
                boolean warehouseEnabled, ProjectCockpitBatchSummary batch, List<ProjectCockpitWarehouseNode> nodes) {
            this(warehouseEnabled, batch, nodes, warehouseEnabled ? (nodes.isEmpty() ? "EMPTY" : "READY") : "DISABLED",
                warehouseEnabled ? "已读取项目模型。" : "项目数仓读取未配置，请先配置项目数仓连接。");
        }

        static ProjectCockpitWarehouseSnapshot disabled() {
            return new ProjectCockpitWarehouseSnapshot(false, null, List.of());
        }

        static ProjectCockpitWarehouseSnapshot enabled(ProjectCockpitBatchSummary batch, List<ProjectCockpitWarehouseNode> nodes) {
            return new ProjectCockpitWarehouseSnapshot(true, batch, nodes);
        }

        public boolean ready() {
            return "READY".equals(status) && batch != null && batch.modeled() && !nodes.isEmpty();
        }
    }

    public record ProjectCockpitBatchSummary(
            String batchId,
            String sourceFileName,
            LocalDateTime uploadedAt,
            LocalDateTime refreshedAt,
            String status,
            int totalRows,
            int validRows,
            int issueRows,
            int issueCount,
            double coverageRate,
            int unmappedSubprojectCount,
            int unknownDelayReasonCount) {

        public boolean modeled() {
            return READY_STATUSES.contains(Optional.ofNullable(status).orElse("").toUpperCase());
        }
    }

    public record ProjectCockpitWarehouseNode(
            String nodeId,
            String projectNo,
            String subsystem,
            String nodeTask,
            String nodeType,
            String owner,
            String dept,
            String projectManager,
            LocalDate planDate,
            LocalDate originalPlanDate,
            LocalDate delayExpectedDate,
            LocalDate actualDate,
            String completionStatus,
            String riskLevel,
            int delayDays,
            String delayReasonCategory,
            String majorProjectId,
            String majorProjectName,
            String subprojectId,
            String subprojectName,
            String incompleteReason,
            String delayImpact,
            boolean keyNode,
            boolean milestone,
            String majorProjectOwnerDept,
            String majorProjectOwnerLeader,
            String subprojectOwnerDept,
            String subprojectOwnerUser) {}

    public record ProjectCockpitRawMetricRow(
            String projectNo,
            String subsystem,
            String nodeTask,
            String nodeType,
            String owner,
            String dept,
            String planDate,
            String actualDate,
            String completionStatus,
            String riskLevel,
            String majorProjectId,
            String majorProjectName,
            String subprojectId,
            String subprojectName) {}
}
