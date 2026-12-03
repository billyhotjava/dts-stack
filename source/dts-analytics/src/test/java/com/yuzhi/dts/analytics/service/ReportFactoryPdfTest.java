package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsExploreSession;
import com.yuzhi.dts.analytics.domain.AnalyticsReportRun;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsExploreSessionRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsReportRunRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsReportTemplateRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.web.rest.ReportFactoryResource;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

class ReportFactoryPdfTest {

    private AnalyticsReportRunRepository reportRunRepository;
    private AnalyticsExploreSessionRepository exploreSessionRepository;
    private AnalyticsScreenRepository screenRepository;
    private AnalyticsScreenVersionRepository screenVersionRepository;
    private AnalyticsSessionService sessionService;
    private ReportFactoryService reportFactoryService;
    private ReportFactoryResource reportFactoryResource;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        reportRunRepository = mock(AnalyticsReportRunRepository.class);
        exploreSessionRepository = mock(AnalyticsExploreSessionRepository.class);
        screenRepository = mock(AnalyticsScreenRepository.class);
        screenVersionRepository = mock(AnalyticsScreenVersionRepository.class);
        sessionService = mock(AnalyticsSessionService.class);
        reportFactoryService = new ReportFactoryService(
                mock(AnalyticsReportTemplateRepository.class),
                reportRunRepository,
                exploreSessionRepository,
                screenRepository,
                screenVersionRepository,
                objectMapper,
                new ReportWordRenderer(),
                new ReportPdfRenderer());
        reportFactoryResource = new ReportFactoryResource(sessionService, reportFactoryService);
    }

    @Test
    void generateAndExportRunAsPdfProducesValidPdfAndEnforcesOwnership() throws Exception {
        AnalyticsExploreSession session = new AnalyticsExploreSession();
        ReflectionTestUtils.setField(session, "id", 15L);
        session.setTitle("经营周报分析会话");
        session.setQuestionText("分析本月产线良率波动原因");
        session.setStepsJson("[{\"title\":\"核查设备告警趋势\"},{\"title\":\"定位异常工序\"}]");
        session.setConclusionText("2 号产线温度偏高导致良率下降 1.2%。");
        session.setCreatorId(7L);

        when(exploreSessionRepository.findById(15L)).thenReturn(Optional.of(session));
        when(reportRunRepository.save(any(AnalyticsReportRun.class))).thenAnswer(inv -> {
            AnalyticsReportRun saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 88L);
            return saved;
        });

        var generatePayload = objectMapper.readTree("""
                {
                  "sourceType": "session",
                  "sourceId": 15,
                  "outputFormat": "pdf"
                }
                """);
        Map<String, Object> generated = reportFactoryService.generate(generatePayload, 7L);
        assertThat(generated.get("outputFormat")).isEqualTo("pdf");
        assertThat(generated.get("id")).isEqualTo(88L);

        AnalyticsReportRun persistedRun = new AnalyticsReportRun();
        ReflectionTestUtils.setField(persistedRun, "id", 88L);
        persistedRun.setCreatorId(7L);
        persistedRun.setOutputFormat("pdf");
        persistedRun.setSummaryJson("{\"title\":\"经营周报分析会话\"}");
        persistedRun.setContentMarkdown("# 经营周报分析会话\n\n## 问题背景\n分析本月产线良率波动原因\n");
        when(reportRunRepository.findById(88L)).thenReturn(Optional.of(persistedRun));

        byte[] pdfBytes = reportFactoryService.exportRun(88L, "pdf", 7L, false);
        assertThat(pdfBytes).isNotEmpty();
        assertThat(new String(pdfBytes, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        try (PDDocument doc = PDDocument.load(pdfBytes)) {
            assertThat(doc.getNumberOfPages()).isGreaterThanOrEqualTo(1);
        }

        // Non-owner non-superuser is denied
        assertThatThrownBy(() -> reportFactoryService.exportRun(88L, "pdf", 99L, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("forbidden");

        // REST controller returns application/pdf and attachment filename
        AnalyticsUser actor = new AnalyticsUser();
        actor.setId(7L);
        actor.setActive(true);
        actor.setSuperuser(false);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/report-factory/runs/88/export");
        when(sessionService.resolveUser(request)).thenReturn(Optional.of(actor));

        ResponseEntity<byte[]> response = reportFactoryResource.exportRun(88L, "pdf", request);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(response.getHeaders().getContentDisposition().getFilename()).isEqualTo("report-run-88.pdf");
        assertThat(response.getBody()).isNotNull();
        assertThat(new String(response.getBody(), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");

        // Unauthenticated REST request returns 401
        MockHttpServletRequest anonRequest = new MockHttpServletRequest("GET", "/api/report-factory/runs/88/export");
        when(sessionService.resolveUser(anonRequest)).thenReturn(Optional.empty());
        ResponseEntity<byte[]> unauth = reportFactoryResource.exportRun(88L, "pdf", anonRequest);
        assertThat(unauth.getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void generateEnforcesOwnershipForSessionsAndScreensAndAllowsSuperuser() throws Exception {
        AnalyticsExploreSession session = new AnalyticsExploreSession();
        ReflectionTestUtils.setField(session, "id", 21L);
        session.setTitle("私有会话");
        session.setCreatorId(7L);
        when(exploreSessionRepository.findById(21L)).thenReturn(Optional.of(session));

        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(31L);
        screen.setName("私有大屏");
        screen.setCreatorId(7L);
        AnalyticsScreenVersion screenVersion = new AnalyticsScreenVersion();
        screenVersion.setScreenId(31L);
        screenVersion.setName("私有大屏");
        screenVersion.setVersionNo(1);
        screenVersion.setWidth(1920);
        screenVersion.setHeight(1080);
        screenVersion.setComponentsJson("[]");
        when(screenRepository.findById(31L)).thenReturn(Optional.of(screen));
        when(screenVersionRepository.findFirstByScreenIdAndCurrentPublishedTrue(31L))
                .thenReturn(Optional.of(screenVersion));
        when(reportRunRepository.save(any(AnalyticsReportRun.class))).thenAnswer(inv -> inv.getArgument(0));

        var sessionPayload = objectMapper.readTree("{\"sourceType\":\"session\",\"sourceId\":21,\"outputFormat\":\"html\"}");
        var screenPayload = objectMapper.readTree("{\"sourceType\":\"screen\",\"sourceId\":31,\"outputFormat\":\"html\"}");

        // Cross-user non-superuser denied with 403 FORBIDDEN for both session and screen
        assertThatThrownBy(() -> reportFactoryService.generate(sessionPayload, 99L, false))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> reportFactoryService.generate(screenPayload, 99L, false))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        // Owner allowed
        assertThat(reportFactoryService.generate(sessionPayload, 7L, false).get("status")).isEqualTo("completed");
        assertThat(reportFactoryService.generate(screenPayload, 7L, false).get("status")).isEqualTo("completed");

        // Superuser allowed across users
        assertThat(reportFactoryService.generate(sessionPayload, 99L, true).get("status")).isEqualTo("completed");
        assertThat(reportFactoryService.generate(screenPayload, 99L, true).get("status")).isEqualTo("completed");
    }
}
