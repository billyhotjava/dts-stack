package com.yuzhi.dts.platform.service.workbench;

import com.yuzhi.dts.platform.domain.workbench.PlatformNotificationRead;
import com.yuzhi.dts.platform.repository.workbench.PlatformNotificationReadRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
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

    private final JdbcTemplate jdbcTemplate;
    private final PlatformNotificationReadRepository readRepo;

    public PlatformNotificationQueryService(
        JdbcTemplate jdbcTemplate,
        PlatformNotificationReadRepository readRepo
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.readRepo = readRepo;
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
        boolean maintainer = isMaintainer(authorities);

        // 1. NEW_REPORT from bi_report_link (last 30 days)
        safeQuery(() -> {
            List<Map<String, Object>> rows = jdbcTemplate.query(
                """
                select id, code, title, report_type, url, dept_codes, role_codes, created_date
                  from bi_report_link
                 where enabled = true
                   and created_date >= current_timestamp - interval '30' day
                 order by created_date desc nulls last
                 limit 20
                """,
                (rs, rowNum) -> {
                    String deptCodes = rs.getString("dept_codes");
                    if (StringUtils.hasText(deptCodes) && StringUtils.hasText(userDept)) {
                        if (!deptCodes.toLowerCase(Locale.ROOT).contains(userDept.toLowerCase(Locale.ROOT))) {
                            return null;
                        }
                    }
                    String reportType = nonBlank(rs.getString("report_type"), "报表");
                    String rawUrl = rs.getString("url");
                    String route = resolveReportRoute(rawUrl, reportType);
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("sourceType", "NEW_REPORT");
                    m.put("sourceId", String.valueOf(rs.getObject("id")));
                    m.put("title", "新报表发布：" + nonBlank(rs.getString("title"), rs.getString("code")));
                    m.put("summary", "类型：" + reportType);
                    m.put("severity", "INFO");
                    m.put("route", route);
                    m.put("occurredAt", toInstant(rs.getTimestamp("created_date")));
                    return m;
                }
            );
            for (Map<String, Object> r : rows) {
                if (r != null) items.add(r);
            }
        });

        // 2. QUALITY_ALERT from gov_quality_run (FAILED/WARNING, last 14 days)
        safeQuery(() -> {
            List<Map<String, Object>> rows = jdbcTemplate.query(
                """
                select r.id, r.status, r.message, r.created_date, coalesce(rl.name, '质量规则') as rule_name
                  from gov_quality_run r
                  left join gov_rule rl on rl.id = r.rule_id
                 where upper(coalesce(r.status, '')) in ('FAILED', 'WARNING')
                   and r.created_date >= current_timestamp - interval '14' day
                 order by r.created_date desc nulls last
                 limit 20
                """,
                (rs, rowNum) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("sourceType", "QUALITY_ALERT");
                    m.put("sourceId", String.valueOf(rs.getObject("id")));
                    m.put("title", "质量告警：" + rs.getString("rule_name"));
                    m.put("summary", nonBlank(rs.getString("message"), rs.getString("status")));
                    m.put("severity", "FAILED".equalsIgnoreCase(rs.getString("status")) ? "ERROR" : "WARNING");
                    m.put("route", "/governance/quality");
                    m.put("occurredAt", toInstant(rs.getTimestamp("created_date")));
                    return m;
                }
            );
            items.addAll(rows);
        });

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

    private boolean isMaintainer(List<String> authorities) {
        if (authorities == null || authorities.isEmpty()) return false;
        Set<String> allowed = Set.of(AuthoritiesConstants.CATALOG_MAINTAINERS);
        for (String auth : authorities) {
            if (allowed.contains(auth)) return true;
        }
        return false;
    }

    private static Instant toInstant(Timestamp ts) {
        return ts != null ? ts.toInstant() : Instant.EPOCH;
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
