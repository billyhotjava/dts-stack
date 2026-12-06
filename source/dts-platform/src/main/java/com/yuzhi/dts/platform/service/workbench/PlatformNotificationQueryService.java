package com.yuzhi.dts.platform.service.workbench;

import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.domain.visualization.BiReportLink;
import com.yuzhi.dts.platform.domain.workbench.PlatformNotificationRead;
import com.yuzhi.dts.platform.repository.workbench.PlatformNotificationReadRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.service.permission.DashboardAccessGuard;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Pure State-Pull notification aggregator (v2.2.5 S11/T02):
 * reads published/alert/pending states from each source module on demand without cross-module push coupling.
 */
@Service
public class PlatformNotificationQueryService {

    private static final Logger log = LoggerFactory.getLogger(PlatformNotificationQueryService.class);
    private static final Set<String> SCREEN_SUPERUSER_ROLES = Set.of(AuthoritiesConstants.ADMIN, AuthoritiesConstants.OP_ADMIN);

    private final JdbcTemplate jdbcTemplate;
    private final PlatformNotificationReadRepository readRepo;
    private final DashboardAccessGuard dashboardAccessGuard;
    private final ClassificationUtils classificationUtils;

    public PlatformNotificationQueryService(
        JdbcTemplate jdbcTemplate,
        PlatformNotificationReadRepository readRepo
    ) {
        this(jdbcTemplate, readRepo, null, null);
    }

    @Autowired
    public PlatformNotificationQueryService(
        JdbcTemplate jdbcTemplate,
        PlatformNotificationReadRepository readRepo,
        @Nullable DashboardAccessGuard dashboardAccessGuard,
        @Nullable ClassificationUtils classificationUtils
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.readRepo = readRepo;
        this.dashboardAccessGuard = dashboardAccessGuard;
        this.classificationUtils = classificationUtils;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(
        String userLogin,
        String userDept,
        List<String> authorities,
        String sourceType,
        boolean unreadOnly,
        int limit
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        Set<String> readKeys = loadReadKeys(userLogin);
        List<Map<String, Object>> all = pullAllSources(userLogin, userDept, authorities);

        String normType = StringUtils.hasText(sourceType) ? sourceType.trim().toUpperCase(Locale.ROOT) : null;
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> item : all) {
            String st = String.valueOf(item.get("sourceType"));
            String sid = String.valueOf(item.get("sourceId"));
            if (normType != null && !normType.equalsIgnoreCase(st)) {
                continue;
            }
            boolean isRead = readKeys.contains(st + ":" + sid);
            if (unreadOnly && isRead) {
                continue;
            }
            item.put("read", isRead);
            result.add(item);
        }
        result.sort(
            Comparator.comparing(
                (Map<String, Object> m) -> (Instant) m.getOrDefault("occurredAt", Instant.EPOCH),
                Comparator.reverseOrder()
            )
        );
        if (result.size() > safeLimit) {
            return result.subList(0, safeLimit);
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> unreadCount(String userLogin, String userDept, List<String> authorities) {
        Set<String> readKeys = loadReadKeys(userLogin);
        List<Map<String, Object>> all = pullAllSources(userLogin, userDept, authorities);
        long unread = 0;
        Map<String, Long> byType = new LinkedHashMap<>();
        for (Map<String, Object> item : all) {
            String st = String.valueOf(item.get("sourceType"));
            String sid = String.valueOf(item.get("sourceId"));
            if (!readKeys.contains(st + ":" + sid)) {
                unread++;
                byType.merge(st, 1L, Long::sum);
            }
        }
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("unreadCount", unread);
        resp.put("byType", byType);
        return resp;
    }

    @Transactional
    public int markRead(String userLogin, String sourceType, String sourceId) {
        if (!StringUtils.hasText(userLogin) || !StringUtils.hasText(sourceType) || !StringUtils.hasText(sourceId)) {
            return 0;
        }
        String st = sourceType.trim().toUpperCase(Locale.ROOT);
        String sid = sourceId.trim();
        if (readRepo.findByUserLoginAndSourceTypeAndSourceId(userLogin, st, sid).isPresent()) {
            return 0;
        }
        PlatformNotificationRead rec = new PlatformNotificationRead();
        rec.setId(UUID.randomUUID());
        rec.setUserLogin(userLogin);
        rec.setSourceType(st);
        rec.setSourceId(sid);
        rec.setReadAt(Instant.now());
        readRepo.save(rec);
        return 1;
    }

    @Transactional
    public int markAllRead(String userLogin, String userDept, List<String> authorities) {
        Set<String> readKeys = loadReadKeys(userLogin);
        List<Map<String, Object>> all = pullAllSources(userLogin, userDept, authorities);
        int count = 0;
        for (Map<String, Object> item : all) {
            String st = String.valueOf(item.get("sourceType"));
            String sid = String.valueOf(item.get("sourceId"));
            String key = st + ":" + sid;
            if (!readKeys.contains(key)) {
                PlatformNotificationRead rec = new PlatformNotificationRead();
                rec.setId(UUID.randomUUID());
                rec.setUserLogin(userLogin);
                rec.setSourceType(st);
                rec.setSourceId(sid);
                rec.setReadAt(Instant.now());
                readRepo.save(rec);
                readKeys.add(key);
                count++;
            }
        }
        return count;
    }

    private Set<String> loadReadKeys(String userLogin) {
        Set<String> keys = new HashSet<>();
        if (!StringUtils.hasText(userLogin)) return keys;
        for (PlatformNotificationRead r : readRepo.findByUserLogin(userLogin)) {
            keys.add(r.getSourceType() + ":" + r.getSourceId());
        }
        return keys;
    }

    private List<Map<String, Object>> pullAllSources(
        String userLogin,
        String userDept,
        List<String> authorities
    ) {
        List<Map<String, Object>> items = new ArrayList<>();
        Set<String> normalizedRoles = normalizeRoles(authorities);
        boolean maintainer = isMaintainer(normalizedRoles);
        boolean institutePrivileged = isInstitutePrivileged(normalizedRoles);
        Set<String> allowedClassifications = resolveAllowedClassifications(normalizedRoles);
        Instant now = Instant.now();

        // 1. NEW_REPORT from bi_report_link (published/enabled, not expired, last 30 days since published_at)
        safeQuery(() -> {
            List<Map<String, Object>> rows = jdbcTemplate.query(
                """
                select id, code, title, report_type, url, dept_codes, role_codes,
                       classification, created_by, enabled, expires_at, created_date,
                       published_at, publish_seq
                  from bi_report_link
                 where enabled = true
                   and (expires_at is null or expires_at >= current_timestamp)
                   and coalesce(published_at, created_date) >= current_timestamp - interval '30' day
                 order by coalesce(published_at, created_date) desc nulls last
                 limit 100
                """,
                (rs, rowNum) -> {
                    boolean enabled = rs.getBoolean("enabled");
                    Instant expiresAt = toNullableInstant(rs.getTimestamp("expires_at"));
                    String code = rs.getString("code");
                    String reportType = rs.getString("report_type");
                    String deptCodes = rs.getString("dept_codes");
                    String roleCodes = rs.getString("role_codes");
                    String classification = rs.getString("classification");
                    String createdBy = rs.getString("created_by");
                    if (
                        !isReportNotificationVisible(
                            code,
                            reportType,
                            deptCodes,
                            roleCodes,
                            classification,
                            createdBy,
                            enabled,
                            expiresAt,
                            now,
                            userLogin,
                            userDept,
                            normalizedRoles,
                            allowedClassifications,
                            institutePrivileged,
                            maintainer
                        )
                    ) {
                        return null;
                    }
                    String displayReportType = nonBlank(reportType, "报表");
                    String rawUrl = rs.getString("url");
                    String route = resolveReportRoute(rawUrl, displayReportType);
                    String rawId = String.valueOf(rs.getObject("id"));
                    Integer publishSeq = toNullableInteger(rs.getObject("publish_seq"));
                    String sourceId = formatReportNotificationSourceId(rawId, publishSeq);
                    Timestamp occurredTs = rs.getTimestamp("published_at");
                    if (occurredTs == null) {
                        occurredTs = rs.getTimestamp("created_date");
                    }
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("sourceType", "NEW_REPORT");
                    m.put("sourceId", sourceId);
                    m.put("title", "新报表发布：" + nonBlank(rs.getString("title"), code));
                    m.put("summary", "类型：" + displayReportType);
                    m.put("severity", "INFO");
                    m.put("route", route);
                    m.put("occurredAt", toInstant(occurredTs));
                    return m;
                }
            );
            int added = 0;
            for (Map<String, Object> r : rows) {
                if (r != null) {
                    items.add(r);
                    if (++added >= 20) break;
                }
            }
        });

        // 2. QUALITY_ALERT from gov_quality_run (active ALERTED only, enabled rule, owner/reassigned ticket assignee/institute maintainer isolated)
        String qualityActorLogin = StringUtils.hasText(userLogin) ? userLogin.trim() : "";
        if (institutePrivileged || !qualityActorLogin.isEmpty()) {
            safeQuery(() -> {
                String ticketAssignedExistsSql =
                    """
                    exists (
                        select 1
                          from gov_issue_ticket t
                         where upper(coalesce(t.status, '')) in ('OPEN', 'IN_PROGRESS', 'NEW', 'PROCESSING', 'REOPENED')
                           and nullif(trim(t.assigned_to), '') is not null
                           and lower(trim(t.assigned_to)) = lower(?)
                           and (
                               (upper(coalesce(t.source_type, '')) = 'QUALITY_RUN' and (t.source_ref_id = r.id or t.source_id = r.id))
                               or (upper(coalesce(t.source_type, '')) in ('QUALITY_RUN', 'QUALITY_RULE', 'QUALITY') and r.rule_id is not null and t.source_ref_id = r.rule_id)
                               or (r.dataset_id is not null and r.binding_id is not null and t.problem_key like 'quality:' || cast(r.dataset_id as varchar) || ':' || cast(r.binding_id as varchar) || ':%')
                               or (r.dataset_id is not null and r.binding_id is null and r.rule_id is not null and t.problem_key like 'quality:' || cast(r.dataset_id as varchar) || ':rule-' || cast(r.rule_id as varchar) || ':%')
                           )
                    )
                    """;
                StringBuilder sql = new StringBuilder();
                sql.append(
                    """
                    select r.id, r.status, r.message, r.created_date,
                           r.alert_status,
                           coalesce(nullif(trim(r.alert_owner_login), ''), nullif(trim(rl.alert_owner_login), ''), nullif(trim(rl.owner), ''), nullif(trim(d.owner), '')) as alert_target_owner,
                           coalesce(rl.name, '质量规则') as rule_name,
                           coalesce(rl.enabled, true) as rule_enabled,
                           coalesce(rl.alert_enabled, true) as rule_alert_enabled,
                    """
                );
                sql.append(ticketAssignedExistsSql).append(" as ticket_assigned_to_actor\n");
                sql.append(
                    """
                      from gov_quality_run r
                      left join gov_rule rl on rl.id = r.rule_id
                      left join catalog_dataset d on d.id = r.dataset_id
                     where upper(coalesce(r.alert_status, '')) = 'ALERTED'
                       and upper(coalesce(r.status, '')) in ('FAILED', 'WARNING')
                       and upper(coalesce(r.trigger_type, '')) <> 'DRY_RUN'
                       and (r.rule_id is null or (coalesce(rl.enabled, true) = true and coalesce(rl.alert_enabled, true) = true))
                       and r.created_date >= current_timestamp - interval '14' day
                       and not exists (
                           select 1
                             from gov_quality_run newer
                            where newer.rule_id = r.rule_id
                              and (newer.dataset_id = r.dataset_id or (newer.dataset_id is null and r.dataset_id is null))
                              and upper(coalesce(newer.status, '')) = 'SUCCEEDED'
                              and upper(coalesce(newer.trigger_type, '')) <> 'DRY_RUN'
                              and newer.created_date > r.created_date
                       )
                    """
                );
                Object[] queryArgs;
                if (!institutePrivileged) {
                    sql.append(
                        """
                           and (
                               lower(coalesce(nullif(trim(r.alert_owner_login), ''), nullif(trim(rl.alert_owner_login), ''), nullif(trim(rl.owner), ''), nullif(trim(d.owner), ''))) = lower(?)
                               or
                        """
                    );
                    sql.append(ticketAssignedExistsSql).append(")\n");
                    queryArgs = new Object[] { qualityActorLogin, qualityActorLogin, qualityActorLogin };
                } else {
                    queryArgs = new Object[] { qualityActorLogin };
                }
                sql.append(
                    """
                     order by r.created_date desc nulls last
                     limit 100
                    """
                );

                List<Map<String, Object>> rows = jdbcTemplate.query(
                    sql.toString(),
                    (rs, rowNum) -> {
                        String alertStatus = rs.getString("alert_status");
                        boolean ruleEnabled = rs.getBoolean("rule_enabled");
                        boolean ruleAlertEnabled = rs.getBoolean("rule_alert_enabled");
                        String alertTargetOwner = rs.getString("alert_target_owner");
                        boolean ticketAssignedToActor = rs.getBoolean("ticket_assigned_to_actor");
                        if (
                            !isQualityAlertVisible(
                                alertStatus,
                                ruleEnabled,
                                ruleAlertEnabled,
                                alertTargetOwner,
                                ticketAssignedToActor,
                                userLogin,
                                institutePrivileged
                            )
                        ) {
                            return null;
                        }
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("sourceType", "QUALITY_ALERT");
                        m.put("sourceId", String.valueOf(rs.getObject("id")));
                        m.put("title", "质量告警：" + rs.getString("rule_name"));
                        m.put("summary", nonBlank(rs.getString("message"), rs.getString("status")));
                        m.put("severity", "FAILED".equalsIgnoreCase(rs.getString("status")) ? "ERROR" : "WARNING");
                        Object runIdObj = rs.getObject("id");
                        m.put("route", runIdObj != null ? "/governance/rules/runs/" + runIdObj : "/governance/rules/runs");
                        m.put("occurredAt", toInstant(rs.getTimestamp("created_date")));
                        return m;
                    },
                    queryArgs
                );
                int added = 0;
                for (Map<String, Object> r : rows) {
                    if (r != null) {
                        items.add(r);
                        if (++added >= 20) break;
                    }
                }
            });
        }

        // 3. OPS_ALERT from ops_alert_event (OPEN)
        safeQuery(() -> {
            List<Map<String, Object>> rows = jdbcTemplate.query(
                """
                select id, severity, title, message, occurred_at
                  from ops_alert_event
                 where upper(coalesce(status, '')) = 'OPEN'
                 order by occurred_at desc nulls last
                 limit 20
                """,
                (rs, rowNum) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("sourceType", "OPS_ALERT");
                    m.put("sourceId", String.valueOf(rs.getObject("id")));
                    m.put("title", "运维告警：" + nonBlank(rs.getString("title"), "监控告警"));
                    m.put("summary", nonBlank(rs.getString("message"), ""));
                    m.put("severity", nonBlank(rs.getString("severity"), "WARNING"));
                    m.put("route", "/ops/alerts");
                    m.put("occurredAt", toInstant(rs.getTimestamp("occurred_at")));
                    return m;
                }
            );
            items.addAll(rows);
        });

        // 4. FILL_TASK from fill_task (OPEN)
        safeQuery(() -> {
            List<Map<String, Object>> rows = jdbcTemplate.query(
                """
                select id, title, period_key, assignee_login, assignee_dept, created_at
                  from fill_task
                 where upper(coalesce(status, '')) = 'OPEN'
                 order by created_at desc nulls last
                 limit 20
                """,
                (rs, rowNum) -> {
                    String al = rs.getString("assignee_login");
                    String ad = rs.getString("assignee_dept");
                    boolean match =
                        (!StringUtils.hasText(al) && !StringUtils.hasText(ad)) ||
                        (StringUtils.hasText(al) && al.equalsIgnoreCase(userLogin)) ||
                        (StringUtils.hasText(ad) && StringUtils.hasText(userDept) && ad.equalsIgnoreCase(userDept));
                    if (!match) return null;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("sourceType", "FILL_TASK");
                    m.put("sourceId", String.valueOf(rs.getObject("id")));
                    m.put("title", "待填报任务：" + nonBlank(rs.getString("title"), "数据填报"));
                    m.put("summary", "期次：" + nonBlank(rs.getString("period_key"), "-"));
                    m.put("severity", "INFO");
                    m.put("route", "/foundation/data-sources/filling");
                    m.put("occurredAt", toInstant(rs.getTimestamp("created_at")));
                    return m;
                }
            );
            for (Map<String, Object> r : rows) {
                if (r != null) items.add(r);
            }
        });

        // 5. REQUIREMENT_REPLY for current submitter
        if (StringUtils.hasText(userLogin)) {
            safeQuery(() -> {
                List<Map<String, Object>> rows = jdbcTemplate.query(
                    """
                    select id, title, status, reply_comment, updated_at
                      from workbench_requirement_feedback
                     where lower(submitter_login) = lower(?)
                       and upper(status) in ('IN_PROGRESS', 'RESOLVED', 'REJECTED')
                     order by updated_at desc nulls last
                     limit 20
                    """,
                    (rs, rowNum) -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("sourceType", "REQUIREMENT_REPLY");
                        m.put("sourceId", String.valueOf(rs.getObject("id")));
                        m.put("title", "需求反馈更新：" + nonBlank(rs.getString("title"), "需求反馈"));
                        m.put("summary", nonBlank(rs.getString("reply_comment"), "状态：" + rs.getString("status")));
                        m.put("severity", "INFO");
                        m.put("route", "/workbench");
                        m.put("occurredAt", toInstant(rs.getTimestamp("updated_at")));
                        return m;
                    },
                    userLogin
                );
                items.addAll(rows);
            });
        }

        // 6. APPROVAL_PENDING for maintainers
        if (maintainer) {
            safeQuery(() -> {
                List<Map<String, Object>> rows = jdbcTemplate.query(
                    """
                    select id, original_file_name, approval_status, last_modified_date, created_date
                      from data_standard_attachment
                     where upper(coalesce(approval_status, '')) like 'PENDING_%'
                     order by coalesce(last_modified_date, created_date) desc nulls last
                     limit 15
                    """,
                    (rs, rowNum) -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("sourceType", "APPROVAL_PENDING");
                        m.put("sourceId", "STD_ATT:" + rs.getObject("id"));
                        m.put("title", "标准附件待审批：" + nonBlank(rs.getString("original_file_name"), "附件"));
                        m.put("summary", "状态：" + rs.getString("approval_status"));
                        m.put("severity", "WARNING");
                        m.put("route", "/data-modeling/standards/fields?tab=documents");
                        Timestamp ts = rs.getTimestamp("last_modified_date");
                        if (ts == null) ts = rs.getTimestamp("created_date");
                        m.put("occurredAt", toInstant(ts));
                        return m;
                    }
                );
                items.addAll(rows);
            });

            safeQuery(() -> {
                List<Map<String, Object>> rows = jdbcTemplate.query(
                    """
                    select id, batch_no, asset_name, action_type, submitted_at
                      from catalog_metadata_staging
                     where upper(coalesce(status, '')) = 'PENDING'
                     order by submitted_at desc nulls last
                     limit 15
                    """,
                    (rs, rowNum) -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("sourceType", "APPROVAL_PENDING");
                        m.put("sourceId", "META:" + rs.getObject("id"));
                        m.put("title", "元数据变更待审批：" + nonBlank(rs.getString("asset_name"), rs.getString("batch_no")));
                        m.put("summary", "操作：" + nonBlank(rs.getString("action_type"), "SYNC"));
                        m.put("severity", "WARNING");
                        m.put("route", "/catalog/metadata");
                        m.put("occurredAt", toInstant(rs.getTimestamp("submitted_at")));
                        return m;
                    }
                );
                items.addAll(rows);
            });
        }

        return items;
    }

    private void safeQuery(Runnable action) {
        try {
            action.run();
        } catch (Exception ex) {
            log.debug("Notification state-pull source skipped: {}", ex.getMessage());
        }
    }

    boolean isQualityAlertVisible(
        String alertStatus,
        boolean ruleEnabled,
        boolean ruleAlertEnabled,
        String alertTargetOwner,
        String userLogin,
        boolean institutePrivileged
    ) {
        return isQualityAlertVisible(
            alertStatus,
            ruleEnabled,
            ruleAlertEnabled,
            alertTargetOwner,
            false,
            userLogin,
            institutePrivileged
        );
    }

    boolean isQualityAlertVisible(
        String alertStatus,
        boolean ruleEnabled,
        boolean ruleAlertEnabled,
        String alertTargetOwner,
        boolean ticketAssignedToActor,
        String userLogin,
        boolean institutePrivileged
    ) {
        if (!"ALERTED".equalsIgnoreCase(alertStatus != null ? alertStatus.trim() : "")) {
            return false;
        }
        if (!ruleEnabled || !ruleAlertEnabled) {
            return false;
        }
        if (institutePrivileged) {
            return true;
        }
        if (ticketAssignedToActor && StringUtils.hasText(userLogin)) {
            return true;
        }
        return StringUtils.hasText(alertTargetOwner) &&
            StringUtils.hasText(userLogin) &&
            alertTargetOwner.trim().equalsIgnoreCase(userLogin.trim());
    }

    boolean isReportNotificationVisible(
        String code,
        String reportType,
        String deptCodes,
        String roleCodes,
        String classification,
        String createdBy,
        boolean enabled,
        Instant expiresAt,
        Instant now,
        String userLogin,
        String userDept,
        Set<String> normalizedRoles,
        Set<String> allowedClassifications,
        boolean institutePrivileged,
        boolean superAdmin
    ) {
        if (!enabled) {
            return false;
        }
        if (expiresAt != null && now != null && expiresAt.isBefore(now)) {
            return false;
        }
        boolean screenReport = isScreenReport(code, reportType);
        boolean owner = isOwner(createdBy, userLogin);
        if (dashboardAccessGuard != null) {
            BiReportLink link = new BiReportLink();
            link.setCode(code);
            link.setReportType(reportType);
            link.setDeptCodes(deptCodes);
            link.setRoleCodes(roleCodes);
            link.setClassification(classification);
            link.setCreatedBy(createdBy);
            link.setEnabled(enabled);
            link.setExpiresAt(expiresAt);
            DashboardAccessGuard.Caller caller = new DashboardAccessGuard.Caller(
                userLogin,
                allowedClassifications,
                normalizedRoles,
                userDept,
                institutePrivileged,
                superAdmin
            );
            if (!dashboardAccessGuard.canView(link, caller).allow()) {
                return false;
            }
            if (!screenReport && !superAdmin && !owner) {
                if (StringUtils.hasText(deptCodes) && !institutePrivileged && !matchesDeptCode(deptCodes, userDept)) {
                    return false;
                }
                if (StringUtils.hasText(roleCodes) && !matchesRoleCode(roleCodes, normalizedRoles)) {
                    return false;
                }
            }
            return true;
        }

        if (screenReport) {
            boolean screenSuper = superAdmin && normalizedRoles.stream().anyMatch(SCREEN_SUPERUSER_ROLES::contains);
            return screenSuper || owner;
        }
        String normClass = SecurityLevelCatalog.normalizeDataCode(classification);
        if (normClass == null) {
            return false;
        }
        if (superAdmin) {
            return true;
        }
        boolean deptOk = !StringUtils.hasText(deptCodes) || institutePrivileged || matchesDeptCode(deptCodes, userDept);
        boolean roleOk = !StringUtils.hasText(roleCodes) || matchesRoleCode(roleCodes, normalizedRoles);
        if ("PUBLIC".equalsIgnoreCase(normClass)) {
            return owner || (deptOk && roleOk);
        }
        boolean configuredBaseAccess = StringUtils.hasText(deptCodes) || StringUtils.hasText(roleCodes);
        boolean baseAccess = owner || (configuredBaseAccess && deptOk && roleOk);
        if (!baseAccess) {
            return false;
        }
        return hasLevelClearance(allowedClassifications, normClass);
    }

    static boolean matchesDeptCode(String deptCodesCsv, String userDept) {
        if (!StringUtils.hasText(deptCodesCsv)) {
            return true;
        }
        if (!StringUtils.hasText(userDept)) {
            return false;
        }
        String target = userDept.trim().toUpperCase(Locale.ROOT);
        for (String token : deptCodesCsv.split("[,;\\s]+")) {
            if (StringUtils.hasText(token) && target.equals(token.trim().toUpperCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    static boolean matchesRoleCode(String roleCodesCsv, Set<String> normalizedUserRoles) {
        if (!StringUtils.hasText(roleCodesCsv)) {
            return true;
        }
        if (normalizedUserRoles == null || normalizedUserRoles.isEmpty()) {
            return false;
        }
        for (String token : roleCodesCsv.split("[,;\\s]+")) {
            String required = normalizeRole(token);
            if (required != null && normalizedUserRoles.contains(required)) {
                return true;
            }
        }
        return false;
    }

    private Set<String> resolveAllowedClassifications(Set<String> normalizedRoles) {
        if (classificationUtils != null && SecurityContextHolder.getContext().getAuthentication() != null) {
            Set<String> fromContext = classificationUtils.currentAllowedClassifications();
            if (fromContext != null && !fromContext.isEmpty()) {
                return fromContext;
            }
        }
        String maxCode;
        if (normalizedRoles.contains("ROLE_CONFIDENTIAL") || normalizedRoles.contains("ROLE_TOP_SECRET")) {
            maxCode = SecurityLevelCatalog.DataSecurityLevel.CONFIDENTIAL.code();
        } else if (normalizedRoles.contains("ROLE_SECRET")) {
            maxCode = SecurityLevelCatalog.DataSecurityLevel.SECRET.code();
        } else if (normalizedRoles.contains("ROLE_INTERNAL")) {
            maxCode = SecurityLevelCatalog.DataSecurityLevel.INTERNAL.code();
        } else if (normalizedRoles.contains("ROLE_PUBLIC")) {
            maxCode = SecurityLevelCatalog.DataSecurityLevel.PUBLIC.code();
        } else {
            maxCode = SecurityLevelCatalog.DEFAULT_DATA_SECURITY_LEVEL.code();
        }
        List<String> order = SecurityLevelCatalog.dataCodesInOrder();
        int idx = order.indexOf(maxCode);
        if (idx < 0) {
            return Set.of("PUBLIC");
        }
        return new LinkedHashSet<>(order.subList(0, idx + 1));
    }

    private static boolean hasLevelClearance(Set<String> allowed, String normalizedClassification) {
        if (normalizedClassification == null || allowed == null || allowed.isEmpty()) {
            return false;
        }
        return allowed
            .stream()
            .map(SecurityLevelCatalog::normalizeDataCode)
            .anyMatch(normalizedClassification::equals);
    }

    private static boolean isScreenReport(String code, String reportType) {
        if (StringUtils.hasText(code) && code.trim().toLowerCase(Locale.ROOT).startsWith("screen-")) {
            return true;
        }
        return StringUtils.hasText(reportType) && "SCREEN".equalsIgnoreCase(reportType.trim());
    }

    private static boolean isOwner(String createdBy, String userLogin) {
        return StringUtils.hasText(createdBy) &&
            StringUtils.hasText(userLogin) &&
            createdBy.trim().equalsIgnoreCase(userLogin.trim());
    }

    private static Set<String> normalizeRoles(List<String> authorities) {
        if (authorities == null || authorities.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String auth : authorities) {
            String norm = normalizeRole(auth);
            if (norm != null) {
                out.add(norm);
            }
        }
        return out;
    }

    private static String normalizeRole(String role) {
        if (!StringUtils.hasText(role)) {
            return null;
        }
        String upper = role.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith("ROLE_") ? upper : "ROLE_" + upper;
    }

    private boolean isMaintainer(Set<String> normalizedRoles) {
        if (normalizedRoles == null || normalizedRoles.isEmpty()) return false;
        Set<String> allowed = Set.of(AuthoritiesConstants.CATALOG_MAINTAINERS);
        for (String auth : normalizedRoles) {
            if (allowed.contains(auth)) return true;
        }
        return false;
    }

    private boolean isInstitutePrivileged(Set<String> normalizedRoles) {
        if (normalizedRoles == null || normalizedRoles.isEmpty()) return false;
        Set<String> allowed = Set.of(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES);
        for (String auth : normalizedRoles) {
            if (allowed.contains(auth)) return true;
        }
        return false;
    }

    private static Instant toInstant(Timestamp ts) {
        return ts != null ? ts.toInstant() : Instant.EPOCH;
    }

    private static Instant toNullableInstant(Timestamp ts) {
        return ts != null ? ts.toInstant() : null;
    }

    private static Integer toNullableInteger(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.valueOf(raw.toString().trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static String formatReportNotificationSourceId(String reportId, Integer publishSeq) {
        if (publishSeq != null && publishSeq > 1) {
            return reportId + ":v" + publishSeq;
        }
        return reportId;
    }

    private static String resolveReportRoute(String rawUrl, String reportType) {
        if (StringUtils.hasText(rawUrl)) {
            String trimmed = rawUrl.trim();
            if (trimmed.startsWith("/") && !trimmed.startsWith("//")) {
                return trimmed;
            }
        }
        String type = reportType == null ? "" : reportType.trim().toUpperCase(Locale.ROOT);
        if (type.contains("SCREEN") || type.contains("大屏") || type.contains("驾驶舱")) {
            return "/bi/screens";
        }
        if (type.contains("DASHBOARD") || type.contains("看板")) {
            return "/bi/dashboards";
        }
        return "/bi/portal";
    }

    private static String nonBlank(String primary, String fallback) {
        if (StringUtils.hasText(primary)) return primary.trim();
        return fallback != null ? fallback : "";
    }
}
