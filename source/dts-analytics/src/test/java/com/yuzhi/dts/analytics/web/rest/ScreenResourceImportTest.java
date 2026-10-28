package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenImport;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDashboardCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsMetricRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenAccessRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenImportRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsSemanticModelRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsTableRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import com.yuzhi.dts.analytics.service.AnalyticsClassificationClient;
import com.yuzhi.dts.analytics.service.AnalyticsConsumerClassificationService;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.PublicLinkService;
import com.yuzhi.dts.analytics.service.ScreenAiGenerationService;
import com.yuzhi.dts.analytics.service.ScreenAuditService;
import com.yuzhi.dts.analytics.service.ScreenComplianceService;
import com.yuzhi.dts.analytics.service.ScreenEditLockService;
import com.yuzhi.dts.analytics.service.ScreenImportService;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService;
import com.yuzhi.dts.analytics.service.ScreenPermissionService;
import com.yuzhi.dts.analytics.service.ScreenServerRenderExportService;
import com.yuzhi.dts.analytics.service.ScreenSpecValidator;
import com.yuzhi.dts.analytics.service.ScreenWarmupService;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

/** Sprint108 F1-T02: import records, merge and revert through the real controller and import service. */
class ScreenResourceImportTest {
    private static final String R3 = "{\"id\":\"gpmc-eqp-tracking\",\"name\":\"设备跟踪\",\"components\":[]}";
    private static final String R4 = "{\"id\":\"gpmc-eqp-tracking\",\"name\":\"设备跟踪 r4\",\"components\":[]}";

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final AnalyticsSessionService session = mock(AnalyticsSessionService.class);
    private final AnalyticsScreenRepository screens = mock(AnalyticsScreenRepository.class);
    private final AnalyticsScreenImportRepository imports = mock(AnalyticsScreenImportRepository.class);
    private final ScreenPermissionService permissions = mock(ScreenPermissionService.class);
    private final ScreenEditLockService editLocks = mock(ScreenEditLockService.class);
    private final ScreenSpecValidator validator = mock(ScreenSpecValidator.class);
    private final ScreenAuditService audit = mock(ScreenAuditService.class);
    private final AnalyticsClassificationClient client = mock(AnalyticsClassificationClient.class);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final Map<Long, AnalyticsScreenImport> rows = new TreeMap<>();
    private final AtomicLong nextImportId = new AtomicLong(1);
    private final AtomicReference<AnalyticsScreen> stored = new AtomicReference<>();
    /** What the platform derives for the screen; "secret_table" in the draft raises it to SECRET. */
    private final AtomicReference<String> derivedLevel = new AtomicReference<>();
    private AnalyticsUser owner;
    private ScreenResource resource;

    @BeforeEach
    void setup() {
        owner = new AnalyticsUser();
        owner.setId(7L);
        owner.setPlatformUsername("zhangsan");
        when(session.resolveUser(request)).thenReturn(Optional.of(owner));
        when(permissions.snapshot(any(AnalyticsScreen.class), eq(owner), any(PlatformContext.class)))
            .thenReturn(ScreenPermissionService.PermissionSnapshot.all());
        when(validator.validateForWrite(any())).thenReturn(new ScreenSpecValidator.ValidationResult(List.of(), List.of()));
        when(screens.save(any(AnalyticsScreen.class))).thenAnswer(invocation -> {
            AnalyticsScreen screen = invocation.getArgument(0);
            if (screen.getId() == null) {
                screen.setId(3L);
                ReflectionTestUtils.invokeMethod(screen, "onCreate");
            } else {
                ReflectionTestUtils.invokeMethod(screen, "onUpdate");
            }
            stored.set(screen);
            return screen;
        });
        when(screens.findById(3L)).thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        when(screens.findByIdForUpdate(3L)).thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        when(client.derive(eq("SCREEN"), eq("screen:3"), anyString(), anyList(), anyString())).thenAnswer(invocation -> {
            String floor = invocation.getArgument(2);
            String level = stored.get().getComponentsJson().contains("secret_table") ? "SECRET" : floor;
            derivedLevel.set(level);
            return new AnalyticsClassificationClient.ClassificationResult(
                "SCREEN", "screen:3", level, "snapshot-" + System.nanoTime(), 1L, List.of(), floor, List.of());
        });
        inMemoryImports();

        AnalyticsConsumerClassificationService classification = new AnalyticsConsumerClassificationService(
            client, mock(AnalyticsCardRepository.class), mock(AnalyticsDashboardCardRepository.class),
            mock(AnalyticsMetricRepository.class), screens, mock(AnalyticsTableRepository.class),
            mock(AnalyticsDatabaseRepository.class), mock(AnalyticsSemanticModelRepository.class), mapper
        );
        resource = new ScreenResource(
            session, screens, mock(AnalyticsScreenAccessRepository.class), mock(AnalyticsScreenVersionRepository.class),
            mock(AnalyticsUserRepository.class), permissions, mock(ScreenOwnershipService.class), audit, editLocks,
            mock(ScreenWarmupService.class), mock(ScreenAiGenerationService.class), mock(ScreenComplianceService.class),
            mock(ScreenServerRenderExportService.class), validator, mock(PublicLinkService.class), classification,
            new ScreenImportService(imports, mapper), mapper
        );
    }

    /* ---------- TC14 / TC15: create from a file ---------- */

    @Test
    void createWithImportSourceRecordsTheFileAsTheFirstBase() {
        assertThat(createFromFile("gpmc-eqp-tracking-20261026-r3.json", R3).getStatusCode()).isEqualTo(HttpStatus.OK);

        AnalyticsScreenImport record = rows.get(1L);
        assertThat(record.getBaseSource()).isEqualTo("create");
        assertThat(record.getSourceKey()).isEqualTo("gpmc-eqp-tracking");
        assertThat(record.getRevision()).isEqualTo("gpmc-eqp-tracking-20261026-r3");
        assertThat(record.getPackageText()).isEqualTo(R3);
        assertThat(record.getBeforeConfigJson()).isNull();
        assertThat(record.getPackageSha256()).hasSize(64);
        JsonNode audited = auditAfter("screen.import.create");
        assertThat(audited.path("importId").asLong()).isEqualTo(1L);
        assertThat(audited.toString()).doesNotContain("packageText").doesNotContain("设备跟踪");
        assertThat(audited.path("summary").path("classification").path("effectiveBefore").isNull()).isTrue();
    }

    @Test
    void createWithoutImportSourceKeepsTheOldBehaviour() {
        ObjectNode body = mapper.createObjectNode().put("name", "大屏").put("classification", "INTERNAL");
        body.putArray("components");
        assertThat(resource.create(body, request).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rows).isEmpty();
    }

    @Test
    void invalidImportSourceIsRejectedBeforeAnythingIsWritten() {
        ObjectNode body = mapper.createObjectNode().put("name", "大屏").put("classification", "INTERNAL");
        body.putObject("importSource").put("fileName", "x.json").put("packageText", "[1,2]");
        ResponseEntity<?> response = resource.create(body, request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(code(response)).isEqualTo("INVALID_PACKAGE");
        verify(screens, never()).save(any());
    }

    /* ---------- TC11: merge ---------- */

    @Test
    void mergeWritesTheDraftAndRecordsTheImport() {
        createFromFile("r3.json", R3);
        String createdSha = rows.get(1L).getAfterConfigSha256();

        ResponseEntity<?> response = merge("gpmc-eqp-tracking-20261028-r4.json", R4, "stored", 1L, draft("设备跟踪 r4", "[]"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode body = body(response);
        assertThat(body.path("import").path("baseSource").asText()).isEqualTo("stored");
        assertThat(body.path("import").path("baseImportId").asLong()).isEqualTo(1L);
        assertThat(body.path("import").path("revertible").asBoolean()).isTrue();
        assertThat(body.path("import").path("importedBy").path("name").asText()).isEqualTo("用户 7");
        assertThat(body.path("screen").path("name").asText()).isEqualTo("设备跟踪 r4");
        assertThat(stored.get().getName()).isEqualTo("设备跟踪 r4");
        AnalyticsScreenImport record = rows.get(2L);
        assertThat(sha(record.getBeforeConfigJson())).isEqualTo(createdSha);
        assertThat(record.getSummaryJson()).contains("\"takeIncoming\":1");
        verify(screens, org.mockito.Mockito.atLeastOnce()).findByIdForUpdate(3L);
        verify(audit, never()).log(eq(3L), eq(7L), eq("screen.update"), any(), any(), any());
        assertThat(auditAfter("screen.import.merge").toString()).doesNotContain("packageText");
    }

    @Test
    void mergeIsRefusedWithoutWritePermission() {
        createFromFile("r3.json", R3);
        when(permissions.snapshot(any(AnalyticsScreen.class), eq(owner), any(PlatformContext.class)))
            .thenReturn(new ScreenPermissionService.PermissionSnapshot(true, false, false, false));
        assertThat(merge("r4.json", R4, "stored", 1L, draft("x", "[]")).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(rows).hasSize(1);
    }

    @Test
    void mergeIsRefusedWhileAnotherEditorHoldsTheLock() {
        createFromFile("r3.json", R3);
        Instant now = Instant.now();
        when(editLocks.currentBlockingLock(3L, 7L)).thenReturn(
            new ScreenEditLockService.LockSnapshot(true, 3L, 9L, "lisi", false, "req", now, now, now.plusSeconds(60), 60));
        ResponseEntity<?> response = merge("r4.json", R4, "stored", 1L, draft("x", "[]"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(response)).isEqualTo("SCREEN_EDIT_LOCKED");
    }

    @Test
    void mergeIsRefusedWhenTheDraftOrTheBaseChanged() {
        createFromFile("r3.json", R3);
        ObjectNode stale = mergeBody("r4.json", R4, "stored", 1L, draft("x", "[]"));
        stale.put("expectedUpdatedAt", stored.get().getUpdatedAt().minusSeconds(5).toString());
        ResponseEntity<?> changed = resource.mergeImport(3L, stale, request);
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(changed)).isEqualTo("SCREEN_CHANGED");

        ResponseEntity<?> baseChanged = merge("r4.json", R4, "stored", 99L, draft("x", "[]"));
        assertThat(code(baseChanged)).isEqualTo("BASE_CHANGED");

        ObjectNode noBaseId = mergeBody("r4.json", R4, "stored", null, draft("x", "[]"));
        ResponseEntity<?> invalidBase = resource.mergeImport(3L, noBaseId, request);
        assertThat(invalidBase.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(code(invalidBase)).isEqualTo("INVALID_BASE");
        assertThat(stored.get().getName()).isEqualTo("设备跟踪");
        assertThat(rows).hasSize(1);
    }

    @Test
    void mergeRejectsBadPackagesAndInvalidConfigs() {
        createFromFile("r3.json", R3);
        ResponseEntity<?> notJson = merge("r4.json", "{oops", "none", null, draft("x", "[]"));
        assertThat(code(notJson)).isEqualTo("INVALID_PACKAGE");

        String huge = "{\"id\":\"big\",\"pad\":\"" + "x".repeat(ScreenImportService.MAX_PACKAGE_BYTES) + "\"}";
        ResponseEntity<?> tooLarge = merge("big.json", huge, "none", null, draft("x", "[]"));
        assertThat(tooLarge.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);

        when(validator.validateForWrite(any())).thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid"));
        assertThatThrownBy(() -> merge("r4.json", R4, "stored", 1L, draft("x", "[]")))
            .isInstanceOf(ResponseStatusException.class);
        assertThat(rows).hasSize(1);
    }

    /* ---------- TC27: classification ---------- */

    @Test
    void mergeKeepsTheManualFloorAndReDerivesTheEffectiveLevel() {
        createFromFile("r3.json", R3);
        ObjectNode higher = draft("设备跟踪", "[{\"id\":\"t\",\"type\":\"table\",\"config\":{\"note\":\"secret_table\"}}]");
        higher.put("classification", "PUBLIC");
        merge("r4.json", R4, "stored", 1L, higher);

        AnalyticsScreen screen = stored.get();
        assertThat(screen.getManualClassificationFloor()).isEqualTo("INTERNAL");
        assertThat(screen.getClassification()).isEqualTo("SECRET");
        JsonNode summary = summary(2L).path("classification");
        assertThat(summary.path("manualFloor").asText()).isEqualTo("INTERNAL");
        assertThat(summary.path("effectiveBefore").asText()).isEqualTo("INTERNAL");
        assertThat(summary.path("effectiveAfter").asText()).isEqualTo("SECRET");
        assertThat(summary.path("status").asText()).isEqualTo("OK");

        merge("r5.json", R4.replace("r4", "r5"), "stored", 2L, draft("设备跟踪", "[]"));
        assertThat(stored.get().getClassification()).isEqualTo("INTERNAL");
        assertThat(summary(3L).path("classification").path("effectiveAfter").asText()).isEqualTo("INTERNAL");
    }

    @Test
    void anUnboundDatabasePlaceholderBlocksTheClassification() {
        createFromFile("r3.json", R3);
        merge("r4.json", R4, "stored", 1L, draft("设备跟踪", """
            [{"id":"g","type":"gantt-chart","dataSource":{"type":"sql","sqlConfig":{
              "databaseId":"{{DATABASE_ID}}","query":"select * from public.biz_ads_eqp_tracking_board"}}}]
            """));
        JsonNode summary = summary(2L).path("classification");
        assertThat(summary.path("status").asText()).isEqualTo("BLOCKED_UNRESOLVED");
        assertThat(summary.path("reason").asText()).contains("数据来源");
        assertThat(stored.get().getClassificationSnapshotId()).isNull();
    }

    /* ---------- TC13 / TC29: revert ---------- */

    @Test
    void revertsStepByStepWhileTheDraftIsUnchanged() {
        createFromFile("r3.json", R3);
        String afterCreate = sha(contentOf());
        merge("r4.json", R4, "stored", 1L, draft("r4 草稿", "[{\"id\":\"a\",\"type\":\"title\"}]"));
        String afterR4 = sha(contentOf());
        merge("r5.json", R4.replace("r4", "r5"), "stored", 2L, draft("r5 草稿", "[]"));

        ResponseEntity<?> r5 = resource.revertImport(3L, 3L, request);
        assertThat(r5.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(body(r5).path("import").path("revertedAt").isNull()).isFalse();
        assertThat(stored.get().getName()).isEqualTo("r4 草稿");
        assertThat(sha(contentOf())).isEqualTo(afterR4);
        assertThat(code(resource.revertImport(3L, 3L, request))).isEqualTo("NOT_LATEST");

        assertThat(resource.revertImport(3L, 2L, request).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sha(contentOf())).isEqualTo(afterCreate);
        assertThat(stored.get().getName()).isEqualTo("设备跟踪");
        ResponseEntity<?> create = resource.revertImport(3L, 1L, request);
        assertThat(code(create)).isEqualTo("NOT_REVERTIBLE");
        assertThat(body(create).path("reason").asText()).isEqualTo("CREATE_RECORD");
        assertThat(auditAfter("screen.import.revert").path("revertClassification").isObject()).isTrue();
    }

    @Test
    void revertIsRefusedOnceTheDraftWasSavedAgainButNotAfterAPublish() {
        createFromFile("r3.json", R3);
        merge("r4.json", R4, "stored", 1L, draft("r4 草稿", "[]"));
        ReflectionTestUtils.invokeMethod(stored.get(), "onUpdate");
        assertThat(resource.listImports(3L, 0, 10, request).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(body(resource.latestImport(3L, request)).path("revertible").asBoolean()).isTrue();

        resource.update(3L, draft("现场又改了", "[]"), request);
        assertThat(body(resource.latestImport(3L, request)).path("revertible").asBoolean()).isFalse();
        assertThat(code(resource.revertImport(3L, 2L, request))).isEqualTo("SCREEN_CHANGED");
    }

    @Test
    void anImportAfterARevertUsesThePreviousBase() {
        createFromFile("r3.json", R3);
        merge("r4.json", R4, "stored", 1L, draft("r4", "[]"));
        resource.revertImport(3L, 2L, request);
        JsonNode latest = body(resource.latestImport(3L, request));
        assertThat(latest.path("id").asLong()).isEqualTo(1L);
        assertThat(latest.path("packageText").asText()).isEqualTo(R3);
        assertThat(code(merge("r6.json", R4, "stored", 2L, draft("r6", "[]")))).isEqualTo("BASE_CHANGED");
        assertThat(merge("r6.json", R4, "stored", 1L, draft("r6", "[]")).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /* ---------- TC12 / TC30: cleanup ---------- */

    @Test
    void keepsTwentyFullImportsAndOneMorePackage() {
        createFromFile("r0.json", R3);
        for (long i = 1; i <= 21; i++) {
            merge("r" + i + ".json", R3, "stored", i, draft("r" + i, "[]"));
        }
        assertThat(rows).hasSize(22);
        for (long id = 3; id <= 22; id++) {
            assertThat(rows.get(id).getPackageText()).isNotNull();
            assertThat(rows.get(id).getBeforeConfigJson()).isNotNull();
        }
        assertThat(rows.get(2L).getPackageText()).isNotNull();
        assertThat(rows.get(2L).getBeforeConfigJson()).isNull();
        assertThat(rows.get(1L).getPackageText()).isNull();
        JsonNode page = body(resource.listImports(3L, 0, 10, request));
        assertThat(page.path("items")).hasSize(10);
        assertThat(page.path("total").asLong()).isEqualTo(22);
        assertThat(page.path("items").get(0).path("revertible").asBoolean()).isTrue();
        assertThat(page.path("items").get(1).path("revertible").asBoolean()).isFalse();
    }

    @Test
    void revertsAllTwentyAndStillHasABaseWithItsPackage() {
        createFromFile("r0.json", R3);
        for (long i = 1; i <= 21; i++) {
            merge("r" + i + ".json", R3, "stored", i, draft("r" + i, "[]"));
        }
        for (long id = 22; id >= 3; id--) {
            assertThat(resource.revertImport(3L, id, request).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        ResponseEntity<?> last = resource.revertImport(3L, 2L, request);
        assertThat(body(last).path("reason").asText()).isEqualTo("BEFORE_CLEARED");
        JsonNode latest = body(resource.latestImport(3L, request));
        assertThat(latest.path("id").asLong()).isEqualTo(2L);
        assertThat(latest.path("packageAvailable").asBoolean()).isTrue();

        merge("r22.json", R3, "stored", 2L, draft("r22", "[]"));
        assertThat(rows.values().stream().filter(row -> row.getRevertedAt() != null)
            .allMatch(row -> row.getPackageText() == null && row.getBeforeConfigJson() == null)).isTrue();
    }

    @Test
    void aClearedBasePackageIsReportedAsUnavailable() {
        createFromFile("r3.json", R3);
        rows.get(1L).setPackageText(null);
        JsonNode latest = body(resource.latestImport(3L, request));
        assertThat(latest.path("packageAvailable").asBoolean()).isFalse();
        assertThat(latest.path("packageText").isNull()).isTrue();
    }

    /* ---------- TC31: saves against an old base ---------- */

    @Test
    void anOlderEditorSaveKeepsTheMergedPagesUnlessBothChangedThem() {
        createFromFile("r3.json", R3);
        ObjectNode before = baseOf();
        ObjectNode merged = draft("设备跟踪", "[{\"id\":\"a\",\"type\":\"title\"}]");
        merged.set("pages", json("[{\"id\":\"p1\",\"name\":\"新版页\",\"components\":[]}]"));
        merge("r4.json", R4, "stored", 1L, merged);

        ObjectNode untouched = draft("设备跟踪", "[{\"id\":\"a\",\"type\":\"title\"},{\"id\":\"b\",\"type\":\"title\"}]");
        untouched.set("pages", json("[]"));
        untouched.set("_conflict", conflictBase(before));
        assertThat(resource.update(3L, untouched, request).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(stored.get().getPagesJson()).contains("新版页");
        assertThat(stored.get().getComponentsJson()).contains("\"b\"");

        ObjectNode bothChanged = draft("设备跟踪", "[]");
        bothChanged.set("pages", json("[{\"id\":\"p9\",\"name\":\"旧标签页\",\"components\":[]}]"));
        bothChanged.set("_conflict", conflictBase(before));
        ResponseEntity<?> conflict = resource.update(3L, bothChanged, request);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(body(conflict).path("fields").toString()).contains("pages");
    }

    @Test
    void anEditorWithoutThePageBaseKeepsTheOldBehaviour() {
        createFromFile("r3.json", R3);
        ObjectNode before = baseOf();
        ObjectNode merged = draft("设备跟踪", "[]");
        merged.set("pages", json("[{\"id\":\"p1\",\"name\":\"新版页\",\"components\":[]}]"));
        merge("r4.json", R4, "stored", 1L, merged);

        ObjectNode old = draft("设备跟踪", "[]");
        old.set("pages", json("[]"));
        ObjectNode conflict = conflictBase(before);
        conflict.remove(List.of("basePages", "baseCarouselConfig", "baseV2Spec"));
        old.set("_conflict", conflict);
        assertThat(resource.update(3L, old, request).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(stored.get().getPagesJson()).isEqualTo("[]");
    }

    @Test
    void secondOfTwoMergesFromTheSameDraftIsRefused() {
        createFromFile("r3.json", R3);
        ObjectNode first = mergeBody("r4.json", R4, "stored", 1L, draft("甲", "[]"));
        ObjectNode second = mergeBody("r4.json", R4, "stored", 1L, draft("乙", "[]"));
        assertThat(resource.mergeImport(3L, first, request).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<?> late = resource.mergeImport(3L, second, request);
        assertThat(late.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(late)).isIn("SCREEN_CHANGED", "BASE_CHANGED");
        assertThat(stored.get().getName()).isEqualTo("甲");
    }

    @Test
    void importSourcesListsReadableScreensWhoseCurrentBaseCameFromTheFile() {
        createFromFile("r3.json", R3);
        JsonNode sources = body(resource.importSources("gpmc-eqp-tracking", request));
        assertThat(sources).hasSize(1);
        assertThat(sources.get(0).path("screenId").asLong()).isEqualTo(3L);
        assertThat(sources.get(0).path("revision").asText()).isEqualTo("r3");
        assertThat(code(resource.importSources("Bad Key", request))).isEqualTo("INVALID_SOURCE_KEY");

        when(permissions.snapshot(any(AnalyticsScreen.class), eq(owner), any(PlatformContext.class)))
            .thenReturn(new ScreenPermissionService.PermissionSnapshot(false, false, false, false));
        assertThat(body(resource.importSources("gpmc-eqp-tracking", request))).isEmpty();
        assertThat(resource.latestImport(3L, request).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    /* ---------- helpers ---------- */

    private ResponseEntity<?> createFromFile(String fileName, String packageText) {
        ObjectNode body = mapper.createObjectNode().put("name", "设备跟踪").put("classification", "INTERNAL");
        body.putArray("components");
        body.putObject("importSource").put("fileName", fileName).put("packageText", packageText);
        derivedLevel.set("INTERNAL");
        return resource.create(body, request);
    }

    private ObjectNode draft(String name, String components) {
        ObjectNode body = mapper.createObjectNode().put("name", name).put("width", 1920).put("height", 1080);
        body.set("components", json(components));
        body.set("globalVariables", json("[]"));
        return body;
    }

    private ObjectNode mergeBody(String fileName, String packageText, String baseSource, Long baseImportId, ObjectNode merged) {
        ObjectNode body = mapper.createObjectNode()
            .put("fileName", fileName)
            .put("packageText", packageText)
            .put("baseSource", baseSource)
            .put("expectedUpdatedAt", stored.get().getUpdatedAt().toString());
        if (baseImportId != null) {
            body.put("baseImportId", baseImportId);
        }
        body.set("mergedConfig", merged);
        body.set("summary", json("{\"takeIncoming\":1,\"conflicts\":0,\"choices\":[{\"key\":\"canvas::name\",\"choice\":\"incoming\"}]}"));
        return body;
    }

    private ResponseEntity<?> merge(String fileName, String packageText, String baseSource, Long baseImportId, ObjectNode merged) {
        return resource.mergeImport(3L, mergeBody(fileName, packageText, baseSource, baseImportId, merged), request);
    }

    /** The `_conflict` an editor sends when it loaded the screen at this point. */
    private ObjectNode baseOf() {
        AnalyticsScreen screen = stored.get();
        ObjectNode base = mapper.createObjectNode();
        base.put("baseUpdatedAt", screen.getUpdatedAt().toString());
        base.put("mode", "component");
        com.fasterxml.jackson.databind.node.ArrayNode components = base.putArray("baseComponents");
        for (JsonNode component : json(screen.getComponentsJson())) {
            components.addObject().put("id", component.path("id").asText()).set("component", component);
        }
        base.set("baseVariables", json(screen.getVariablesJson() == null ? "[]" : screen.getVariablesJson()));
        base.set("baseScreen", mapper.createObjectNode().put("name", screen.getName()).put("width", 1920).put("height", 1080));
        base.set("basePages", json(screen.getPagesJson() == null ? "[]" : screen.getPagesJson()));
        base.putNull("baseCarouselConfig");
        base.putNull("baseV2Spec");
        return base;
    }

    private ObjectNode conflictBase(ObjectNode base) {
        return base.deepCopy();
    }

    private String contentOf() {
        return new ScreenImportService(imports, mapper).contentSnapshot(stored.get());
    }

    private static String sha(String text) {
        try {
            return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private JsonNode summary(long importId) {
        return json(rows.get(importId).getSummaryJson());
    }

    private JsonNode auditAfter(String action) {
        ArgumentCaptor<Object> after = ArgumentCaptor.forClass(Object.class);
        verify(audit, org.mockito.Mockito.atLeastOnce()).log(eq(3L), eq(7L), eq(action), any(), after.capture(), any());
        return mapper.valueToTree(after.getValue());
    }

    private JsonNode body(ResponseEntity<?> response) {
        return mapper.valueToTree(response.getBody());
    }

    private String code(ResponseEntity<?> response) {
        return body(response).path("code").asText();
    }

    private JsonNode json(String text) {
        try {
            return mapper.readTree(text);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** The import table as the queries see it, kept in memory. */
    private void inMemoryImports() {
        when(imports.save(any(AnalyticsScreenImport.class))).thenAnswer(invocation -> {
            AnalyticsScreenImport row = invocation.getArgument(0);
            if (row.getId() == null) {
                row.setId(nextImportId.getAndIncrement());
            }
            rows.put(row.getId(), row);
            return row;
        });
        when(imports.findFirstByScreenIdAndRevertedAtIsNullOrderByIdDesc(anyLong())).thenAnswer(invocation ->
            rows.values().stream()
                .filter(row -> row.getScreenId().equals(invocation.getArgument(0)) && row.getRevertedAt() == null)
                .max(Comparator.comparing(AnalyticsScreenImport::getId)));
        when(imports.findByIdAndScreenId(anyLong(), anyLong())).thenAnswer(invocation ->
            Optional.ofNullable(rows.get((Long) invocation.getArgument(0)))
                .filter(row -> row.getScreenId().equals(invocation.getArgument(1))));
        when(imports.countByScreenId(anyLong())).thenAnswer(invocation ->
            rows.values().stream().filter(row -> row.getScreenId().equals(invocation.getArgument(0))).count());
        when(imports.findSummaries(anyLong(), any(Pageable.class))).thenAnswer(invocation -> {
            Pageable pageable = invocation.getArgument(1);
            List<AnalyticsScreenImportRepository.Summary> all = rows.values().stream()
                .filter(row -> row.getScreenId().equals(invocation.getArgument(0)))
                .sorted(Comparator.comparing(AnalyticsScreenImport::getId).reversed())
                .map(ScreenResourceImportTest::summary)
                .toList();
            if (pageable.isUnpaged()) {
                return all;
            }
            int from = (int) Math.min(all.size(), pageable.getOffset());
            return all.subList(from, Math.min(all.size(), from + pageable.getPageSize()));
        });
        when(imports.findCurrentBasesBySourceKey(anyString(), any(Pageable.class))).thenAnswer(invocation -> {
            List<AnalyticsScreenImport> current = new ArrayList<>();
            rows.values().stream().map(AnalyticsScreenImport::getScreenId).distinct().forEach(screenId ->
                rows.values().stream()
                    .filter(row -> row.getScreenId().equals(screenId) && row.getRevertedAt() == null)
                    .max(Comparator.comparing(AnalyticsScreenImport::getId))
                    .filter(row -> invocation.getArgument(0).equals(row.getSourceKey()))
                    .ifPresent(current::add));
            return current.stream().map(ScreenResourceImportTest::summary).toList();
        });
        when(imports.clearTexts(anyCollection())).thenAnswer(invocation -> {
            Collection<Long> ids = invocation.getArgument(0);
            ids.forEach(id -> {
                rows.get(id).setPackageText(null);
                rows.get(id).setBeforeConfigJson(null);
            });
            return ids.size();
        });
        when(imports.clearBeforeConfig(anyCollection())).thenAnswer(invocation -> {
            Collection<Long> ids = invocation.getArgument(0);
            ids.forEach(id -> rows.get(id).setBeforeConfigJson(null));
            return ids.size();
        });
    }

    private static AnalyticsScreenImportRepository.Summary summary(AnalyticsScreenImport row) {
        return new AnalyticsScreenImportRepository.Summary(
            row.getId(), row.getScreenId(), row.getSourceKey(), row.getRevision(), row.getFileName(),
            row.getPackageSha256(), row.getBaseImportId(), row.getBaseSource(), row.getSummaryJson(),
            row.getAfterConfigSha256(), row.getImportedBy(), row.getImportedAt(), row.getRevertedBy(),
            row.getRevertedAt(), row.getPackageText() != null, row.getBeforeConfigJson() != null);
    }
}
