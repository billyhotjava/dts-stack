package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenTemplate;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenTemplateVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenTemplateRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenTemplateVersionRepository;
import com.yuzhi.dts.analytics.service.AnalyticsConsumerClassificationService;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.ScreenAssetAuditService;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService;
import com.yuzhi.dts.analytics.service.ScreenPermissionService;
import com.yuzhi.dts.analytics.service.ScreenTemplateVersionService;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class ScreenTemplateMultiPageTest {

    private AnalyticsSessionService sessionService;
    private AnalyticsScreenTemplateRepository templateRepository;
    private AnalyticsScreenTemplateVersionRepository templateVersionRepository;
    private AnalyticsScreenRepository screenRepository;
    private ScreenPermissionService screenPermissionService;
    private ScreenAssetAuditService screenAssetAuditService;
    private ScreenTemplateVersionService templateVersionService;
    private AnalyticsConsumerClassificationService classificationService;
    private ScreenOwnershipService screenOwnershipService;
    private ObjectMapper objectMapper;
    private ScreenTemplateResource resource;
    private AnalyticsUser designer;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        sessionService = mock(AnalyticsSessionService.class);
        templateRepository = mock(AnalyticsScreenTemplateRepository.class);
        templateVersionRepository = mock(AnalyticsScreenTemplateVersionRepository.class);
        screenRepository = mock(AnalyticsScreenRepository.class);
        screenPermissionService = mock(ScreenPermissionService.class);
        screenAssetAuditService = mock(ScreenAssetAuditService.class);
        classificationService = mock(AnalyticsConsumerClassificationService.class);
        screenOwnershipService = mock(ScreenOwnershipService.class);

        templateVersionService = new ScreenTemplateVersionService(templateVersionRepository, objectMapper);
        resource = new ScreenTemplateResource(
                sessionService,
                templateRepository,
                templateVersionRepository,
                screenRepository,
                screenPermissionService,
                screenAssetAuditService,
                templateVersionService,
                classificationService,
                screenOwnershipService,
                objectMapper);

        designer = new AnalyticsUser();
        designer.setId(42L);
        designer.setPlatformUsername("designer01");
        designer.setEmail("designer01@dts.local");
        designer.setActive(true);
        designer.setSuperuser(false);
    }

    @Test
    void createFromScreenAndCreateScreenFromTemplatePreserveMultiPageAndV2SpecAndGrantOwner() throws Exception {
        String pagesJson = "[{\"id\":\"p1\",\"name\":\"总览页\",\"components\":[]},{\"id\":\"p2\",\"name\":\"明细页\",\"components\":[]}]";
        String carouselJson = "{\"enabled\":true,\"intervalSeconds\":15,\"pauseOnHover\":true}";
        String v2SpecJson = "{\"schemaVersion\":2,\"layout\":\"canvas\",\"referenceViewport\":{\"width\":1920,\"height\":1080}}";

        AnalyticsScreen sourceScreen = new AnalyticsScreen();
        sourceScreen.setId(100L);
        sourceScreen.setName("多页指挥中心");
        sourceScreen.setDescription("含双页轮播与 v2Spec");
        sourceScreen.setWidth(1920);
        sourceScreen.setHeight(1080);
        sourceScreen.setBackgroundColor("#0d1b2a");
        sourceScreen.setTheme("legacy-dark");
        sourceScreen.setComponentsJson("[]");
        sourceScreen.setVariablesJson("[]");
        sourceScreen.setPagesJson(pagesJson);
        sourceScreen.setCarouselJson(carouselJson);
        sourceScreen.setV2SpecJson(v2SpecJson);
        sourceScreen.setCreatorId(designer.getId());
        sourceScreen.setArchived(false);

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/screen-templates/from-screen/100");
        request.addHeader("X-DTS-Dept", "DEPT_A");
        when(sessionService.resolveUser(request)).thenReturn(Optional.of(designer));
        when(screenRepository.findById(100L)).thenReturn(Optional.of(sourceScreen));
        when(screenPermissionService.snapshot(eq(sourceScreen), eq(designer), any(com.yuzhi.dts.analytics.web.support.PlatformContext.class)))
                .thenReturn(ScreenPermissionService.PermissionSnapshot.all());

        AtomicReference<AnalyticsScreenTemplate> savedTemplateRef = new AtomicReference<>();
        when(templateRepository.save(any(AnalyticsScreenTemplate.class))).thenAnswer(inv -> {
            AnalyticsScreenTemplate t = inv.getArgument(0);
            if (t.getId() == null) {
                t.setId(501L);
            }
            savedTemplateRef.set(t);
            return t;
        });

        AtomicReference<AnalyticsScreenTemplateVersion> savedVersionRef = new AtomicReference<>();
        when(templateVersionRepository.findFirstByTemplateIdOrderByVersionNoDesc(501L)).thenReturn(Optional.empty());
        when(templateVersionRepository.save(any(AnalyticsScreenTemplateVersion.class))).thenAnswer(inv -> {
            AnalyticsScreenTemplateVersion v = inv.getArgument(0);
            savedVersionRef.set(v);
            return v;
        });

        // Step 1: createFromScreen preserves pagesJson, carouselJson, v2SpecJson
        ResponseEntity<?> createTemplateResp = resource.createFromScreen(100L, null, request);
        assertThat(createTemplateResp.getStatusCode().value()).isEqualTo(200);

        AnalyticsScreenTemplate savedTemplate = savedTemplateRef.get();
        assertThat(savedTemplate).isNotNull();
        assertThat(savedTemplate.getPagesJson()).isEqualTo(pagesJson);
        assertThat(savedTemplate.getCarouselJson()).isEqualTo(carouselJson);
        assertThat(savedTemplate.getV2SpecJson()).isEqualTo(v2SpecJson);

        JsonNode templateDetail = (JsonNode) createTemplateResp.getBody();
        assertThat(templateDetail.path("pages")).hasSize(2);
        assertThat(templateDetail.path("carouselConfig").path("enabled").asBoolean()).isTrue();
        assertThat(templateDetail.path("v2Spec").path("schemaVersion").asInt()).isEqualTo(2);

        // Version snapshot also captured the 3 multi-page/v2Spec fields
        assertThat(savedVersionRef.get()).isNotNull();
        JsonNode snapshot = objectMapper.readTree(savedVersionRef.get().getSnapshotJson());
        assertThat(snapshot.path("pagesJson").asText()).isEqualTo(pagesJson);
        assertThat(snapshot.path("carouselJson").asText()).isEqualTo(carouselJson);
        assertThat(snapshot.path("v2SpecJson").asText()).isEqualTo(v2SpecJson);

        // Step 2: createScreenFromTemplate copies all 3 fields AND grants OWNER to designer
        when(templateRepository.findByIdAndArchivedFalse(501L)).thenReturn(Optional.of(savedTemplate));
        AtomicReference<AnalyticsScreen> copiedScreenRef = new AtomicReference<>();
        when(screenRepository.save(any(AnalyticsScreen.class))).thenAnswer(inv -> {
            AnalyticsScreen s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(202L);
            }
            copiedScreenRef.set(s);
            return s;
        });

        JsonNode createScreenBody = objectMapper.readTree("{\"name\":\"新建多页大屏\",\"classification\":\"INTERNAL\"}");
        ResponseEntity<?> createScreenResp = resource.createScreenFromTemplate(501L, createScreenBody, request);
        assertThat(createScreenResp.getStatusCode().value()).isEqualTo(200);

        AnalyticsScreen copiedScreen = copiedScreenRef.get();
        assertThat(copiedScreen).isNotNull();
        assertThat(copiedScreen.getPagesJson()).isEqualTo(pagesJson);
        assertThat(copiedScreen.getCarouselJson()).isEqualTo(carouselJson);
        assertThat(copiedScreen.getV2SpecJson()).isEqualTo(v2SpecJson);

        JsonNode createdScreenJson = (JsonNode) createScreenResp.getBody();
        assertThat(createdScreenJson.path("pages")).hasSize(2);
        assertThat(createdScreenJson.path("carouselConfig").path("intervalSeconds").asInt()).isEqualTo(15);
        assertThat(createdScreenJson.path("v2Spec").path("layout").asText()).isEqualTo("canvas");

        verify(screenOwnershipService).createGrant(202L, "USER", "designer01", "OWNER", 42L);
    }

    @Test
    void restoreVersionRestoresMultiPageAndV2SpecFields() throws Exception {
        AnalyticsScreenTemplate template = new AnalyticsScreenTemplate();
        template.setId(601L);
        template.setName("模板A");
        template.setCategory("custom");
        template.setCreatorId(designer.getId());
        template.setPagesJson("[]");
        template.setCarouselJson(null);
        template.setV2SpecJson(null);

        AnalyticsScreenTemplateVersion v1 = new AnalyticsScreenTemplateVersion();
        v1.setTemplateId(601L);
        v1.setVersionNo(1);
        v1.setSnapshotJson("""
                {
                  "name": "模板A",
                  "category": "custom",
                  "width": 1920,
                  "height": 1080,
                  "componentsJson": "[]",
                  "variablesJson": "[]",
                  "pagesJson": "[{\\"id\\":\\"p1\\",\\"name\\":\\"首页\\"}]",
                  "carouselJson": "{\\"enabled\\":true}",
                  "v2SpecJson": "{\\"schemaVersion\\":2}"
                }
                """);

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/screen-templates/601/restore/1");
        when(sessionService.resolveUser(request)).thenReturn(Optional.of(designer));
        when(templateRepository.findByIdAndArchivedFalse(601L)).thenReturn(Optional.of(template));
        when(templateVersionRepository.findByTemplateIdAndVersionNo(601L, 1)).thenReturn(Optional.of(v1));
        when(templateVersionRepository.findFirstByTemplateIdOrderByVersionNoDesc(601L)).thenReturn(Optional.of(v1));
        when(templateRepository.save(any(AnalyticsScreenTemplate.class))).thenAnswer(inv -> inv.getArgument(0));
        when(templateVersionRepository.save(any(AnalyticsScreenTemplateVersion.class))).thenAnswer(inv -> inv.getArgument(0));

        ResponseEntity<?> restored = resource.restoreVersion(601L, 1, request);
        assertThat(restored.getStatusCode().value()).isEqualTo(200);
        assertThat(template.getPagesJson()).contains("首页");
        assertThat(template.getCarouselJson()).contains("\"enabled\":true");
        assertThat(template.getV2SpecJson()).contains("\"schemaVersion\":2");
    }

    @Test
    void listPopulatesPageCountCarouselEnabledCanManageAndDeniesUnauthorizedListingOrDelete() {
        AnalyticsScreenTemplate ownedMultiPage = new AnalyticsScreenTemplate();
        ownedMultiPage.setId(701L);
        ownedMultiPage.setName("多页轮播模板");
        ownedMultiPage.setCategory("custom");
        ownedMultiPage.setCreatorId(designer.getId());
        ownedMultiPage.setVisibilityScope("global");
        ownedMultiPage.setListed(true);
        ownedMultiPage.setPagesJson("[{\"id\":\"p1\",\"name\":\"首页\"},{\"id\":\"p2\",\"name\":\"详情\"}]");
        ownedMultiPage.setCarouselJson("{\"enabled\":true,\"intervalSeconds\":20}");

        AnalyticsScreenTemplate otherListed = new AnalyticsScreenTemplate();
        otherListed.setId(702L);
        otherListed.setName("他人模板");
        otherListed.setCategory("custom");
        otherListed.setCreatorId(999L);
        otherListed.setVisibilityScope("global");
        otherListed.setListed(true);
        otherListed.setPagesJson("[]");
        otherListed.setCarouselJson("{\"enabled\":false}");

        AnalyticsScreenTemplate otherUnlisted = new AnalyticsScreenTemplate();
        otherUnlisted.setId(703L);
        otherUnlisted.setName("他人未上架模板");
        otherUnlisted.setCategory("custom");
        otherUnlisted.setCreatorId(999L);
        otherUnlisted.setVisibilityScope("global");
        otherUnlisted.setListed(false);

        when(templateRepository.findAllByArchivedFalseOrderByUpdatedAtDesc())
                .thenReturn(List.of(ownedMultiPage, otherListed, otherUnlisted));

        MockHttpServletRequest listReq = new MockHttpServletRequest("GET", "/api/screen-templates");
        when(sessionService.resolveUser(listReq)).thenReturn(Optional.of(designer));

        ResponseEntity<?> listResp = resource.list(null, null, null, null, null, listReq);
        assertThat(listResp.getStatusCode().value()).isEqualTo(200);
        @SuppressWarnings("unchecked")
        List<JsonNode> items = (List<JsonNode>) listResp.getBody();
        assertThat(items).hasSize(2);

        JsonNode first = items.get(0);
        assertThat(first.path("id").asLong()).isEqualTo(701L);
        assertThat(first.path("pageCount").asInt()).isEqualTo(2);
        assertThat(first.path("carouselEnabled").asBoolean()).isTrue();
        assertThat(first.path("canManage").asBoolean()).isTrue();

        JsonNode second = items.get(1);
        assertThat(second.path("id").asLong()).isEqualTo(702L);
        assertThat(second.path("pageCount").asInt()).isEqualTo(1);
        assertThat(second.path("carouselEnabled").asBoolean()).isFalse();
        assertThat(second.path("canManage").asBoolean()).isFalse();

        // Unauthorized user cannot toggle listing or delete template 702
        when(templateRepository.findByIdAndArchivedFalse(702L)).thenReturn(Optional.of(otherListed));
        MockHttpServletRequest listingReq = new MockHttpServletRequest("PUT", "/api/screen-templates/702/listing");
        when(sessionService.resolveUser(listingReq)).thenReturn(Optional.of(designer));
        ResponseEntity<?> listingResp = resource.updateListing(
                702L, objectMapper.createObjectNode().put("listed", false), listingReq);
        assertThat(listingResp.getStatusCode().value()).isEqualTo(403);

        MockHttpServletRequest deleteReq = new MockHttpServletRequest("DELETE", "/api/screen-templates/702");
        when(sessionService.resolveUser(deleteReq)).thenReturn(Optional.of(designer));
        ResponseEntity<?> deleteResp = resource.delete(702L, deleteReq);
        assertThat(deleteResp.getStatusCode().value()).isEqualTo(403);
    }
}
