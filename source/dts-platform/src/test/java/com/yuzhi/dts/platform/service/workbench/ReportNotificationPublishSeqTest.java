package com.yuzhi.dts.platform.service.workbench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.visualization.BiReportLink;
import com.yuzhi.dts.platform.domain.workbench.PlatformNotificationRead;
import com.yuzhi.dts.platform.repository.explore.QueryDatasetAssetRepository;
import com.yuzhi.dts.platform.repository.visualization.BiReportLinkRepository;
import com.yuzhi.dts.platform.repository.visualization.BiReportVisitRepository;
import com.yuzhi.dts.platform.repository.workbench.PlatformNotificationReadRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.integration.ScreenReportLinkSyncService;
import com.yuzhi.dts.platform.service.integration.ScreenSyncClient;
import com.yuzhi.dts.platform.service.integration.dto.ScreenSummary;
import com.yuzhi.dts.platform.service.permission.DashboardAccessGuard;
import com.yuzhi.dts.platform.service.permission.DashboardCallerResolver;
import com.yuzhi.dts.platform.service.visualization.BiReportLinkService;
import com.yuzhi.dts.platform.service.visualization.dto.BiReportLinkRequest;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class ReportNotificationPublishSeqTest {

    @Test
    @DisplayName("GAP-02: 45天前创建的草稿报表今日发布后进入 NEW_REPORT 通知并使用今日 publishedAt")
    void draftCreated45DaysAgoPublishedTodayAppearsInNewReportNotifications() throws Exception {
        BiReportLinkRepository linkRepo = mock(BiReportLinkRepository.class);
        List<BiReportLink> store = new ArrayList<>();
        when(linkRepo.findFirstByCodeIgnoreCase(anyString())).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            return store.stream().filter(l -> code.equalsIgnoreCase(l.getCode())).findFirst();
        });
        when(linkRepo.findById(any(UUID.class))).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            return store.stream().filter(l -> id.equals(l.getId())).findFirst();
        });
        when(linkRepo.save(any(BiReportLink.class))).thenAnswer(inv -> {
            BiReportLink l = inv.getArgument(0);
            if (l.getId() == null) {
                l.setId(UUID.randomUUID());
            }
            if (!store.contains(l)) {
                store.add(l);
            }
            return l;
        });

        BiReportLinkService linkService = new BiReportLinkService(
            linkRepo,
            mock(BiReportVisitRepository.class),
            mock(QueryDatasetAssetRepository.class),
            mock(ClassificationUtils.class),
            mock(DashboardAccessGuard.class),
            mock(DashboardCallerResolver.class),
            mock(AuditService.class)
        );

        // 1. Create draft (enabled=false) -> publishedAt=null, publishSeq=0
        BiReportLinkRequest draftReq = buildRequest("rpt-old-draft", "采购执行分析报表", false);
        var draftDto = linkService.create(draftReq, "D01");
        BiReportLink entity = linkRepo.findById(draftDto.id()).orElseThrow();
        assertThat(entity.isEnabled()).isFalse();
        assertThat(entity.getPublishedAt()).isNull();
        assertThat(entity.getPublishSeq()).isZero();

        // Simulate draft created 45 days ago
        Instant fortyFiveDaysAgo = Instant.now().minus(45, ChronoUnit.DAYS);
        entity.setCreatedDate(fortyFiveDaysAgo);

        // 2. Publish today (enabled=false -> true) -> publishedAt=now, publishSeq=1
        Instant beforePublish = Instant.now();
        BiReportLinkRequest publishReq = buildRequest("rpt-old-draft", "采购执行分析报表", true);
        linkService.update(entity.getId(), publishReq, "D01");
        Instant firstPublishedAt = entity.getPublishedAt();
        assertThat(entity.isEnabled()).isTrue();
        assertThat(firstPublishedAt).isNotNull().isAfterOrEqualTo(beforePublish);
        assertThat(entity.getPublishSeq()).isEqualTo(1);

        // 3. Edit title while remaining enabled=true -> preserves publishedAt and publishSeq=1
        BiReportLinkRequest renameReq = buildRequest("rpt-old-draft", "采购执行分析报表（修订）", true);
        linkService.update(entity.getId(), renameReq, "D01");
        assertThat(entity.getPublishedAt()).isEqualTo(firstPublishedAt);
        assertThat(entity.getPublishSeq()).isEqualTo(1);

        // 4. Query notifications -> appears with today's publishedAt and plain id (v1 backward compatibility)
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        PlatformNotificationReadRepository readRepo = mock(PlatformNotificationReadRepository.class);
        when(readRepo.findByUserLogin("alice")).thenReturn(List.of());
        stubReportQuery(jdbcTemplate, List.of(reportResultSet(entity)));

        PlatformNotificationQueryService notificationService = new PlatformNotificationQueryService(jdbcTemplate, readRepo);
        List<Map<String, Object>> notifications = notificationService.list(
            "alice", "D01", List.of(AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL"), "NEW_REPORT", false, 20
        );

        assertThat(notifications).hasSize(1);
        Map<String, Object> item = notifications.get(0);
        assertThat(item.get("sourceType")).isEqualTo("NEW_REPORT");
        assertThat(item.get("sourceId")).isEqualTo(entity.getId().toString());
        assertThat(item.get("occurredAt")).isEqualTo(firstPublishedAt);
        assertThat(item.get("read")).isEqualTo(false);
    }

    @Test
    @DisplayName("GAP-02: 报表已读后下线再重新发布（publishSeq=2）以 id:v2 重新展示为未读通知")
    void republishedReportIncrementsPublishSeqAndAppearsUnreadWithVersionedSourceId() throws Exception {
        BiReportLinkRepository linkRepo = mock(BiReportLinkRepository.class);
        List<BiReportLink> store = new ArrayList<>();
        when(linkRepo.findFirstByCodeIgnoreCase(anyString())).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            return store.stream().filter(l -> code.equalsIgnoreCase(l.getCode())).findFirst();
        });
        when(linkRepo.findById(any(UUID.class))).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            return store.stream().filter(l -> id.equals(l.getId())).findFirst();
        });
        when(linkRepo.save(any(BiReportLink.class))).thenAnswer(inv -> {
            BiReportLink l = inv.getArgument(0);
            if (l.getId() == null) {
                l.setId(UUID.randomUUID());
            }
            if (!store.contains(l)) {
                store.add(l);
            }
            return l;
        });

        BiReportLinkService linkService = new BiReportLinkService(
            linkRepo,
            mock(BiReportVisitRepository.class),
            mock(QueryDatasetAssetRepository.class),
            mock(ClassificationUtils.class),
            mock(DashboardAccessGuard.class),
            mock(DashboardCallerResolver.class),
            mock(AuditService.class)
        );

        // 1. Create published (enabled=true) -> publishSeq=1
        var createdDto = linkService.create(buildRequest("rpt-repub", "合同履约看板", true), "D01");
        BiReportLink entity = linkRepo.findById(createdDto.id()).orElseThrow();
        entity.setCreatedDate(Instant.now().minus(10, ChronoUnit.DAYS));
        assertThat(entity.getPublishSeq()).isEqualTo(1);
        assertThat(entity.getPublishedAt()).isNotNull();

        // 2. User reads v1 notification (read receipt stored with plain id)
        List<PlatformNotificationRead> reads = new ArrayList<>();
        PlatformNotificationReadRepository readRepo = mock(PlatformNotificationReadRepository.class);
        when(readRepo.findByUserLogin("alice")).thenAnswer(inv -> List.copyOf(reads));
        when(readRepo.findByUserLoginAndSourceTypeAndSourceId(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            String login = inv.getArgument(0);
            String st = inv.getArgument(1);
            String sid = inv.getArgument(2);
            return reads
                .stream()
                .filter(r -> login.equals(r.getUserLogin()) && st.equals(r.getSourceType()) && sid.equals(r.getSourceId()))
                .findFirst();
        });
        when(readRepo.save(any(PlatformNotificationRead.class))).thenAnswer(inv -> {
            PlatformNotificationRead rec = inv.getArgument(0);
            reads.add(rec);
            return rec;
        });

        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        stubReportQuery(jdbcTemplate, List.of(reportResultSet(entity)));

        PlatformNotificationQueryService notificationService = new PlatformNotificationQueryService(jdbcTemplate, readRepo);
        List<Map<String, Object>> v1List = notificationService.list(
            "alice", "D01", List.of(AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL"), "NEW_REPORT", true, 20
        );
        assertThat(v1List).hasSize(1);
        assertThat(v1List.get(0).get("sourceId")).isEqualTo(entity.getId().toString());

        notificationService.markRead("alice", "NEW_REPORT", entity.getId().toString());
        assertThat(
            notificationService.list("alice", "D01", List.of(AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL"), "NEW_REPORT", true, 20)
        ).isEmpty();

        // 3. Disable (enabled=false) -> publishSeq stays 1
        linkService.delete(entity.getId());
        assertThat(entity.isEnabled()).isFalse();
        assertThat(entity.getPublishSeq()).isEqualTo(1);

        // 4. Re-publish (enabled=true) -> publishSeq=2, publishedAt refreshed
        Instant beforeRepublish = Instant.now();
        linkService.update(entity.getId(), buildRequest("rpt-repub", "合同履约看板", true), "D01");
        assertThat(entity.isEnabled()).isTrue();
        assertThat(entity.getPublishSeq()).isEqualTo(2);
        assertThat(entity.getPublishedAt()).isAfterOrEqualTo(beforeRepublish);

        // 5. Query notifications again -> appears UNREAD with sourceId = id + ":v2"
        stubReportQuery(jdbcTemplate, List.of(reportResultSet(entity)));
        List<Map<String, Object>> v2Unread = notificationService.list(
            "alice", "D01", List.of(AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL"), "NEW_REPORT", true, 20
        );
        assertThat(v2Unread).hasSize(1);
        assertThat(v2Unread.get(0).get("sourceId")).isEqualTo(entity.getId() + ":v2");
        assertThat(v2Unread.get(0).get("read")).isEqualTo(false);
        assertThat(v2Unread.get(0).get("occurredAt")).isEqualTo(entity.getPublishedAt());

        Map<String, Object> count = notificationService.unreadCount(
            "alice", "D01", List.of(AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL")
        );
        assertThat(count.get("unreadCount")).isEqualTo(1L);
    }

    @Test
    @DisplayName("GAP-02: ScreenReportLinkSyncService 同步创建/归档/重新上线大屏时正确维护 publishedAt 与 publishSeq")
    void screenSyncTracksPublishedAtAndPublishSeqOnCreateArchiveAndRepublish() {
        ScreenSyncClient client = mock(ScreenSyncClient.class);
        BiReportLinkRepository repo = mock(BiReportLinkRepository.class);
        List<BiReportLink> store = new ArrayList<>();
        when(repo.findAllByCodePrefix(ScreenReportLinkSyncService.CODE_PREFIX)).thenAnswer(inv -> new ArrayList<>(store));
        when(repo.save(any(BiReportLink.class))).thenAnswer(inv -> {
            BiReportLink l = inv.getArgument(0);
            if (!store.contains(l)) {
                store.add(l);
            }
            return l;
        });

        ScreenReportLinkSyncService syncService = new ScreenReportLinkSyncService(client, repo);

        // 1. Initially archived screen -> enabled=false, publishedAt=null, publishSeq=0
        when(client.listScreens()).thenReturn(
            List.of(new ScreenSummary(42L, "驾驶舱", "desc", "INTERNAL", "D01", true, Instant.now()))
        );
        syncService.reconcileOnce();
        assertThat(store).hasSize(1);
        BiReportLink link = store.get(0);
        assertThat(link.isEnabled()).isFalse();
        assertThat(link.getPublishedAt()).isNull();
        assertThat(link.getPublishSeq()).isZero();

        // 2. Screen published (archived=false) -> publishSeq=1, publishedAt set
        when(client.listScreens()).thenReturn(
            List.of(new ScreenSummary(42L, "驾驶舱", "desc", "INTERNAL", "D01", false, Instant.now()))
        );
        syncService.reconcileOnce();
        Instant firstPublishedAt = link.getPublishedAt();
        assertThat(link.isEnabled()).isTrue();
        assertThat(link.getPublishSeq()).isEqualTo(1);
        assertThat(firstPublishedAt).isNotNull();

        // 3. Title updated while still enabled -> publishedAt & publishSeq preserved
        when(client.listScreens()).thenReturn(
            List.of(new ScreenSummary(42L, "驾驶舱V2", "desc", "INTERNAL", "D01", false, Instant.now()))
        );
        syncService.reconcileOnce();
        assertThat(link.getPublishSeq()).isEqualTo(1);
        assertThat(link.getPublishedAt()).isEqualTo(firstPublishedAt);

        // 4. Screen archived -> enabled=false, publishSeq preserved at 1
        when(client.listScreens()).thenReturn(
            List.of(new ScreenSummary(42L, "驾驶舱V2", "desc", "INTERNAL", "D01", true, Instant.now()))
        );
        syncService.reconcileOnce();
        assertThat(link.isEnabled()).isFalse();
        assertThat(link.getPublishSeq()).isEqualTo(1);

        // 5. Screen re-published -> enabled=true, publishSeq=2, publishedAt updated
        when(client.listScreens()).thenReturn(
            List.of(new ScreenSummary(42L, "驾驶舱V2", "desc", "INTERNAL", "D01", false, Instant.now()))
        );
        syncService.reconcileOnce();
        assertThat(link.isEnabled()).isTrue();
        assertThat(link.getPublishSeq()).isEqualTo(2);
        assertThat(link.getPublishedAt()).isAfterOrEqualTo(firstPublishedAt);
    }

    private static BiReportLinkRequest buildRequest(String code, String title, boolean enabled) {
        BiReportLinkRequest req = new BiReportLinkRequest();
        req.setCode(code);
        req.setTitle(title);
        req.setUrl("/bi/dashboards/" + code);
        req.setEngine("HETU");
        req.setReportType("DASHBOARD");
        req.setDeptCodes(List.of("D01"));
        req.setRoleCodes(List.of("ROLE_EMPLOYEE"));
        req.setClassification("INTERNAL");
        req.setEnabled(enabled);
        return req;
    }

    @SuppressWarnings("unchecked")
    private static void stubReportQuery(JdbcTemplate jdbcTemplate, List<ResultSet> rows) {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            RowMapper<Map<String, Object>> mapper = inv.getArgument(1);
            if (!sql.contains("bi_report_link")) {
                return List.of();
            }
            assertThat(sql)
                .contains("published_at")
                .contains("publish_seq")
                .contains("coalesce(published_at, created_date)");
            List<Map<String, Object>> out = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                out.add(mapper.mapRow(rows.get(i), i));
            }
            return out;
        });
    }

    private static ResultSet reportResultSet(BiReportLink link) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject("id")).thenReturn(link.getId());
        when(rs.getString("code")).thenReturn(link.getCode());
        when(rs.getString("title")).thenReturn(link.getTitle());
        when(rs.getString("report_type")).thenReturn(link.getReportType());
        when(rs.getString("url")).thenReturn(link.getUrl());
        when(rs.getString("dept_codes")).thenReturn(link.getDeptCodes());
        when(rs.getString("role_codes")).thenReturn(link.getRoleCodes());
        when(rs.getString("classification")).thenReturn(link.getClassification());
        when(rs.getString("created_by")).thenReturn("admin");
        when(rs.getBoolean("enabled")).thenReturn(link.isEnabled());
        when(rs.getTimestamp("expires_at")).thenReturn(link.getExpiresAt() != null ? Timestamp.from(link.getExpiresAt()) : null);
        when(rs.getTimestamp("created_date")).thenReturn(
            link.getCreatedDate() != null ? Timestamp.from(link.getCreatedDate()) : Timestamp.from(Instant.now())
        );
        when(rs.getTimestamp("published_at")).thenReturn(
            link.getPublishedAt() != null ? Timestamp.from(link.getPublishedAt()) : null
        );
        when(rs.getObject("publish_seq")).thenReturn(link.getPublishSeq());
        return rs;
    }
}
