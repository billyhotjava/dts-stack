package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsExploreSession;
import com.yuzhi.dts.analytics.domain.AnalyticsReportRun;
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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

class ReportFactoryPdfTest {

    private AnalyticsReportRunRepository reportRunRepository;
    private AnalyticsExploreSessionRepository exploreSessionRepository;
    private AnalyticsSessionService sessionService;
    private ReportFactoryService reportFactoryService;
    private ReportFactoryResource reportFactoryResource;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        reportRunRepository = mock(AnalyticsReportRunRepository.class);
        exploreSessionRepository = mock(AnalyticsExploreSessionRepository.class);
        sessionService = mock(AnalyticsSessionService.class);
        reportFactoryService = new ReportFactoryService(
                mock(AnalyticsReportTemplateRepository.class),
                reportRunRepository,
                exploreSessionRepository,
                mock(AnalyticsScreenRepository.class),
                mock(AnalyticsScreenVersionRepository.class),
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
}
