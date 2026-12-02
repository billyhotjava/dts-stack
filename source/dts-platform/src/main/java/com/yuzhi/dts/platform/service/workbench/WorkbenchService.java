package com.yuzhi.dts.platform.service.workbench;

import com.yuzhi.dts.platform.domain.catalog.CatalogSchemaDriftEvent;
import com.yuzhi.dts.platform.domain.catalog.CatalogDatasetAccessRequest;
import com.yuzhi.dts.platform.domain.catalog.CatalogDatasetAccessTask;
import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetAccessRequestRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogSchemaDriftEventRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.security.DatasetDataAccessApprovalService;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@Transactional(readOnly = true)
public class WorkbenchService {

    private static final Logger log = LoggerFactory.getLogger(WorkbenchService.class);

    private final CatalogDatasetRepository datasetRepository;
    private final CatalogSchemaDriftEventRepository driftRepository;
    private final GovQualityRunRepository qualityRunRepository;
    private final DatasetDataAccessApprovalService accessApprovalService;
    private final CatalogDatasetAccessRequestRepository accessRequestRepository;

    @Autowired(required = false)
    private JdbcTemplate jdbcTemplate;

    public WorkbenchService(
        CatalogDatasetRepository datasetRepository,
        CatalogSchemaDriftEventRepository driftRepository,
        GovQualityRunRepository qualityRunRepository,
        DatasetDataAccessApprovalService accessApprovalService,
        CatalogDatasetAccessRequestRepository accessRequestRepository
    ) {
        this.datasetRepository = datasetRepository;
        this.driftRepository = driftRepository;
        this.qualityRunRepository = qualityRunRepository;
        this.accessApprovalService = accessApprovalService;
        this.accessRequestRepository = accessRequestRepository;
    }

    public Map<String, Object> overview(String userLogin) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("generatedAt", Instant.now().toString());
        String user = normalize(userLogin);

        if (StringUtils.hasText(user)) {
            data.put("myAssets", datasetRepository.countByCreatedBy(user));
        } else {
            data.put("myAssets", 0);
        }

        Instant todayStart = LocalDate.now(ZoneId.systemDefault()).atStartOfDay(ZoneId.systemDefault()).toInstant();
        data.put("todayNewAssets", datasetRepository.countByCreatedDateAfter(todayStart));

        return data;
    }

    public List<Map<String, Object>> todoItems(String activeDept) {
        List<Map<String, Object>> items = new ArrayList<>();

        List<CatalogDatasetAccessTask> tasks = accessApprovalService.listPendingTasksForCurrentUser(activeDept);
        for (CatalogDatasetAccessTask task : tasks) {
            CatalogDatasetAccessRequest req = task.getRequestId() != null
                ? accessRequestRepository.findById(task.getRequestId()).orElse(null)
                : null;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("type", "ACCESS_APPROVAL");
            row.put("title", req != null && StringUtils.hasText(req.getDatasetName()) ? req.getDatasetName() : "数据集访问申请");
            row.put("status", task.getStatus());
            row.put("createdAt", task.getCreatedDate());
            row.put("taskId", task.getId());
            row.put("requestId", task.getRequestId());
            row.put("requester", req != null ? req.getRequesterName() : null);
            row.put("datasetId", req != null ? req.getDatasetId() : null);
            items.add(row);
        }

        String currentUser = SecurityUtils.getCurrentUserLogin().orElse("");
        boolean isQualityInstituteMaintainer =
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES) ||
            SecurityUtils.isOpAdminAccount();

        List<GovQualityRun> alertCandidates = new ArrayList<>();
        List<GovQualityRun> failedRuns = qualityRunRepository.findTop100ByStatusOrderByCreatedDateDesc("FAILED");
        if (failedRuns != null) {
            alertCandidates.addAll(failedRuns);
        }
        List<GovQualityRun> warningRuns = qualityRunRepository.findTop100ByStatusOrderByCreatedDateDesc("WARNING");
        if (warningRuns != null) {
            alertCandidates.addAll(warningRuns);
        }
        for (GovQualityRun run : alertCandidates) {
            if (!isActiveQualityTodoForUser(run, currentUser, isQualityInstituteMaintainer)) {
                continue;
            }
            if (isSupersededBySuccessfulRun(run)) {
                continue;
            }
            GovRule rule = run.getRule();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("type", "QUALITY");
            row.put("id", run.getId() != null ? run.getId().toString() : null);
            row.put("title", rule != null && StringUtils.hasText(rule.getName()) ? rule.getName() : "质量规则");
            row.put("status", run.getStatus());
            row.put("alertStatus", run.getAlertStatus());
            row.put("alertOwnerLogin", resolveAlertTargetOwner(run));
            row.put("createdAt", run.getCreatedDate());
            row.put("datasetId", run.getDatasetId());
            row.put("message", run.getMessage());
            row.put("route", "/governance/quality");
            items.add(row);
            if (items.size() >= 50) break;
        }

        List<CatalogSchemaDriftEvent> driftEvents = driftRepository
            .findAll(PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "createdDate")))
            .getContent();
        for (CatalogSchemaDriftEvent event : driftEvents) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("type", "SCHEMA_DRIFT");
            row.put("title", buildDriftTitle(event));
            row.put("status", "PENDING");
            row.put("createdAt", event.getCreatedDate());
            row.put("datasetId", event.getDatasetId());
            row.put("details", event.getDetailsJson());
            items.add(row);
            if (items.size() >= 80) break;
        }

        if (jdbcTemplate != null) {
            appendStatePullTodos(items, activeDept);
        }

        return items;
    }

    private void appendStatePullTodos(List<Map<String, Object>> items, String activeDept) {
        String currentUser = SecurityUtils.getCurrentUserLogin().orElse("");
        boolean isMaintainer =
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.CATALOG_MAINTAINERS) ||
            SecurityUtils.isOpAdminAccount();

        if (isMaintainer) {
            // 1. Standard attachment approvals
            safePull(() -> {
                List<Map<String, Object>> rows = jdbcTemplate.query(
                    """
                    select id, standard_id, original_file_name, approval_status, submitted_by, coalesce(last_modified_date, created_date) as ts
                      from data_standard_attachment
                     where upper(coalesce(approval_status, '')) like 'PENDING_%'
                     order by coalesce(last_modified_date, created_date) desc nulls last
                     limit 20
                    """,
                    (rs, n) -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("type", "STANDARD_ATTACHMENT_APPROVAL");
                        row.put("id", String.valueOf(rs.getObject("id")));
                        row.put("standardId", String.valueOf(rs.getObject("standard_id")));
                        row.put("title", "标准附件审批：" + nonNull(rs.getString("original_file_name"), "附件"));
                        row.put("status", rs.getString("approval_status"));
                        row.put("requester", rs.getString("submitted_by"));
                        row.put("createdAt", toInstant(rs.getTimestamp("ts")));
                        row.put("route", "/data-modeling/standards/fields?tab=documents");
                        return row;
                    }
                );
                items.addAll(rows);
            });

            // 2. Metadata staging approvals
            safePull(() -> {
                List<Map<String, Object>> rows = jdbcTemplate.query(
                    """
                    select id, batch_no, asset_name, action_type, status, submitted_by, submitted_at
                      from catalog_metadata_staging
                     where upper(coalesce(status, '')) = 'PENDING'
                     order by submitted_at desc nulls last
                     limit 20
                    """,
                    (rs, n) -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("type", "METADATA_APPROVAL");
                        row.put("id", String.valueOf(rs.getObject("id")));
                        row.put("title", "元数据审批：" + nonNull(rs.getString("asset_name"), rs.getString("batch_no")));
                        row.put("status", rs.getString("status"));
                        row.put("actionType", rs.getString("action_type"));
                        row.put("requester", rs.getString("submitted_by"));
                        row.put("createdAt", toInstant(rs.getTimestamp("submitted_at")));
                        row.put("route", "/catalog/metadata");
                        return row;
                    }
                );
                items.addAll(rows);
            });

            // 3. Lifecycle requests
            safePull(() -> {
                List<Map<String, Object>> rows = jdbcTemplate.query(
                    """
                    select r.id, r.dataset_id, coalesce(d.name, cast(r.dataset_id as varchar)) as dataset_name,
                           r.request_type, r.status, r.created_by, r.created_date
                      from catalog_lifecycle_request r
                      left join catalog_dataset d on d.id = r.dataset_id
                     where upper(coalesce(r.status, '')) = 'PENDING'
                     order by r.created_date desc nulls last
                     limit 20
                    """,
                    (rs, n) -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("type", "LIFECYCLE_APPROVAL");
                        row.put("id", String.valueOf(rs.getObject("id")));
                        row.put("datasetId", rs.getObject("dataset_id"));
                        row.put("title", "生命周期审批：" + nonNull(rs.getString("dataset_name"), "数据资产") + " (" + nonNull(rs.getString("request_type"), "") + ")");
                        row.put("status", rs.getString("status"));
                        row.put("requester", rs.getString("created_by"));
                        row.put("createdAt", toInstant(rs.getTimestamp("created_date")));
                        row.put("route", "/catalog/assets");
                        return row;
                    }
                );
                items.addAll(rows);
            });

            // 4. Requirement feedback pending handling
            safePull(() -> {
                List<Map<String, Object>> rows = jdbcTemplate.query(
                    """
                    select id, title, category, status, submitter_login, updated_at
                      from workbench_requirement_feedback
                     where upper(coalesce(status, '')) in ('SUBMITTED', 'IN_PROGRESS')
                     order by updated_at desc nulls last
                     limit 20
                    """,
                    (rs, n) -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("type", "REQUIREMENT_FEEDBACK");
                        row.put("id", String.valueOf(rs.getObject("id")));
                        row.put("title", "需求反馈：" + nonNull(rs.getString("title"), "需求"));
                        row.put("status", rs.getString("status"));
                        row.put("category", rs.getString("category"));
                        row.put("requester", rs.getString("submitter_login"));
                        row.put("createdAt", toInstant(rs.getTimestamp("updated_at")));
                        row.put("route", "/workbench");
                        return row;
                    }
                );
                items.addAll(rows);
            });
        }

        // 5. Open data filling tasks for current user / dept
        safePull(() -> {
            List<Map<String, Object>> rows = jdbcTemplate.query(
                """
                select id, title, period_key, status, assignee_login, assignee_dept, created_at
                  from fill_task
                 where upper(coalesce(status, '')) = 'OPEN'
                 order by created_at desc nulls last
                 limit 20
                """,
                (rs, n) -> {
                    String al = rs.getString("assignee_login");
                    String ad = rs.getString("assignee_dept");
                    boolean match =
                        (!StringUtils.hasText(al) && !StringUtils.hasText(ad)) ||
                        (StringUtils.hasText(al) && al.equalsIgnoreCase(currentUser)) ||
                        (StringUtils.hasText(ad) && StringUtils.hasText(activeDept) && ad.equalsIgnoreCase(activeDept));
                    if (!match) return null;
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("type", "FILL_TASK");
                    row.put("id", String.valueOf(rs.getObject("id")));
                    row.put("title", "数据填报：" + nonNull(rs.getString("title"), "填报任务"));
                    row.put("status", rs.getString("status"));
                    row.put("periodKey", rs.getString("period_key"));
                    row.put("createdAt", toInstant(rs.getTimestamp("created_at")));
                    row.put("route", "/foundation/data-sources/filling");
                    return row;
                }
            );
            for (Map<String, Object> r : rows) {
                if (r != null) items.add(r);
            }
        });

        // 6. External system todos (OA/etc.)
        safePull(() -> {
            List<Map<String, Object>> rows = jdbcTemplate.query(
                """
                select id, source_system, external_task_id, title, assignee_login, assignee_dept, status, external_url, due_at, updated_at
                  from workbench_external_todo
                 where upper(coalesce(status, '')) = 'OPEN'
                 order by updated_at desc nulls last
                 limit 30
                """,
                (rs, n) -> {
                    String al = rs.getString("assignee_login");
                    String ad = rs.getString("assignee_dept");
                    boolean match =
                        isMaintainer ||
                        (StringUtils.hasText(al) && al.equalsIgnoreCase(currentUser)) ||
                        (StringUtils.hasText(ad) && StringUtils.hasText(activeDept) && ad.equalsIgnoreCase(activeDept));
                    if (!match) return null;
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("type", "EXTERNAL_TODO");
                    row.put("id", String.valueOf(rs.getObject("id")));
                    row.put("sourceSystem", rs.getString("source_system"));
                    row.put("externalTaskId", rs.getString("external_task_id"));
                    row.put("title", "[" + nonNull(rs.getString("source_system"), "外部系统") + "] " + nonNull(rs.getString("title"), "外部待办"));
                    row.put("status", rs.getString("status"));
                    row.put("externalUrl", rs.getString("external_url"));
                    row.put("dueAt", toInstant(rs.getTimestamp("due_at")));
                    row.put("createdAt", toInstant(rs.getTimestamp("updated_at")));
                    return row;
                }
            );
            for (Map<String, Object> r : rows) {
                if (r != null) items.add(r);
            }
        });
    }

    private void safePull(Runnable runnable) {
        try {
            runnable.run();
        } catch (Exception ex) {
            log.debug("Workbench state-pull skipped: {}", ex.getMessage());
        }
    }

    boolean isActiveQualityTodoForUser(GovQualityRun run, String currentUser, boolean isQualityInstituteMaintainer) {
        if (run == null) {
            return false;
        }
        if (!"ALERTED".equalsIgnoreCase(run.getAlertStatus() != null ? run.getAlertStatus().trim() : "")) {
            return false;
        }
        if ("DRY_RUN".equalsIgnoreCase(run.getTriggerType() != null ? run.getTriggerType().trim() : "")) {
            return false;
        }
        GovRule rule = run.getRule();
        if (rule != null) {
            if (Boolean.FALSE.equals(rule.getEnabled()) || Boolean.FALSE.equals(rule.getAlertEnabled())) {
                return false;
            }
        }
        if (isQualityInstituteMaintainer) {
            return true;
        }
        String targetOwner = resolveAlertTargetOwner(run);
        return StringUtils.hasText(targetOwner) &&
            StringUtils.hasText(currentUser) &&
            targetOwner.equalsIgnoreCase(currentUser.trim());
    }

    private String resolveAlertTargetOwner(GovQualityRun run) {
        if (run == null) {
            return null;
        }
        if (StringUtils.hasText(run.getAlertOwnerLogin())) {
            return run.getAlertOwnerLogin().trim();
        }
        GovRule rule = run.getRule();
        if (rule != null) {
            if (StringUtils.hasText(rule.getAlertOwnerLogin())) {
                return rule.getAlertOwnerLogin().trim();
            }
            if (StringUtils.hasText(rule.getOwner())) {
                return rule.getOwner().trim();
            }
        }
        return null;
    }

    private boolean isSupersededBySuccessfulRun(GovQualityRun run) {
        if (
            jdbcTemplate == null ||
            run == null ||
            run.getRule() == null ||
            run.getRule().getId() == null ||
            run.getCreatedDate() == null
        ) {
            return false;
        }
        try {
            Long newerSuccessCount = run.getDatasetId() != null
                ? jdbcTemplate.queryForObject(
                    """
                    select count(*)
                      from gov_quality_run
                     where rule_id = ?
                       and dataset_id = ?
                       and upper(coalesce(status, '')) = 'SUCCEEDED'
                       and upper(coalesce(trigger_type, '')) <> 'DRY_RUN'
                       and created_date > ?
                    """,
                    Long.class,
                    run.getRule().getId(),
                    run.getDatasetId(),
                    Timestamp.from(run.getCreatedDate())
                )
                : jdbcTemplate.queryForObject(
                    """
                    select count(*)
                      from gov_quality_run
                     where rule_id = ?
                       and dataset_id is null
                       and upper(coalesce(status, '')) = 'SUCCEEDED'
                       and upper(coalesce(trigger_type, '')) <> 'DRY_RUN'
                       and created_date > ?
                    """,
                    Long.class,
                    run.getRule().getId(),
                    Timestamp.from(run.getCreatedDate())
                );
            return newerSuccessCount != null && newerSuccessCount > 0L;
        } catch (Exception ex) {
            log.debug("Quality todo recovery check skipped: {}", ex.getMessage());
            return false;
        }
    }

    private static Instant toInstant(Timestamp ts) {
        return ts != null ? ts.toInstant() : null;
    }

    private static String nonNull(String primary, String fallback) {
        if (StringUtils.hasText(primary)) return primary.trim();
        return fallback != null ? fallback : "";
    }

    private String buildDriftTitle(CatalogSchemaDriftEvent event) {
        if (event == null) return "Schema Drift";
        String table = Optional.ofNullable(event.getHiveTable()).orElse("").trim();
        String database = Optional.ofNullable(event.getHiveDatabase()).orElse("").trim();
        if (!database.isEmpty() && !table.isEmpty()) {
            return database + "." + table;
        }
        return !table.isEmpty() ? table : "Schema Drift";
    }

    private String normalize(String value) {
        if (!StringUtils.hasText(value)) return null;
        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }
}
