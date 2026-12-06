package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsExploreSession;
import com.yuzhi.dts.analytics.domain.AnalyticsReportRun;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDashboardCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsExploreSessionRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsMetricRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsReportRunRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsReportTemplateRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsSemanticModelRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsTableRepository;
import com.yuzhi.dts.analytics.web.rest.ReportFactoryResource;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
        objectMapper = new ObjectMapper().findAndRegisterModules();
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
                new ReportPdfRenderer(),
                new ReportExcelRenderer());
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
    void generatesAndExportsAllPublishedScreenPages() throws Exception {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(31L);
        screen.setCreatorId(7L);
        AnalyticsScreenVersion published = new AnalyticsScreenVersion();
        published.setName("月度经营大屏");
        published.setVersionNo(2);
        published.setWidth(1920);
        published.setHeight(1080);
        published.setComponentsJson("""
                [{"name":"Overview KPI","type":"number"}]
                """);
        published.setPagesJson("""
                [
                  {"id":"overview","name":"经营总览","components":[{"name":"总览指标 Overview KPI","type":"number"}]},
                  {"id":"details","name":"经营明细","components":[{"name":"采购明细表 Details Table","type":"table"}]},
                  {"id":"notes","name":"Notes","components":[]}
                ]
                """);
        when(screenRepository.findById(31L)).thenReturn(Optional.of(screen));
        when(screenVersionRepository.findFirstByScreenIdAndCurrentPublishedTrue(31L)).thenReturn(Optional.of(published));
        when(reportRunRepository.save(any(AnalyticsReportRun.class))).thenAnswer(inv -> {
            AnalyticsReportRun saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 89L);
            return saved;
        });

        AnalyticsUser actor = new AnalyticsUser();
        actor.setId(7L);
        actor.setActive(true);
        MockHttpServletRequest request = new MockHttpServletRequest();
        when(sessionService.resolveUser(request)).thenReturn(Optional.of(actor));
        ResponseEntity<?> generated = reportFactoryResource.generate(objectMapper.readTree("""
                {"sourceType":"screen","sourceId":31,"outputFormat":"docx"}
                """), request);
        JsonNode summary = objectMapper.valueToTree(generated.getBody()).path("summary");
        assertThat(generated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(summary.path("screenVersion").asInt()).isEqualTo(2);
        assertThat(summary.path("componentCount").asInt()).isEqualTo(2);
        assertThat(summary.path("pageCount").asInt()).isEqualTo(3);
        ArgumentCaptor<AnalyticsReportRun> run = ArgumentCaptor.forClass(AnalyticsReportRun.class);
        verify(reportRunRepository).save(run.capture());
        when(reportRunRepository.findById(89L)).thenReturn(Optional.of(run.getValue()));
        assertThat(run.getValue().getContentHtml())
                .contains("页面数：3", "组件数：2", "Overview KPI", "Details Table", "Notes", "（暂无组件）");

        ResponseEntity<byte[]> docx = reportFactoryResource.exportRun(89L, "docx", request);
        assertThat(docx.getHeaders().getContentDisposition().getFilename()).isEqualTo("report-run-89.docx");
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(docx.getBody()));
                XWPFWordExtractor text = new XWPFWordExtractor(document)) {
            assertThat(text.getText()).contains("Overview KPI", "Details Table", "Notes");
        }

        ResponseEntity<byte[]> pdf = reportFactoryResource.exportRun(89L, "pdf", request);
        assertThat(pdf.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
        try (PDDocument document = PDDocument.load(pdf.getBody())) {
            assertThat(document.getNumberOfPages()).isGreaterThanOrEqualTo(1);
            assertThat(new PDFTextStripper().getText(document)).contains(
                    "月度经营大屏", "经营总览", "总览指标 Overview KPI", "经营明细", "采购明细表 Details Table", "Notes");
        }

        ResponseEntity<byte[]> xlsx = reportFactoryResource.exportRun(89L, "xlsx", request);
        assertThat(xlsx.getHeaders().getContentType())
                .isEqualTo(MediaType.parseMediaType(ReportExcelRenderer.XLSX_CONTENT_TYPE));
        assertThat(xlsx.getHeaders().getContentDisposition().getFilename()).isEqualTo("report-run-89.xlsx");
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx.getBody()))) {
            Sheet report = workbook.getSheet("报告");
            assertThat(report.getRow(0).getCell(0).getStringCellValue()).isEqualTo("月度经营大屏");
            List<String> lines = new ArrayList<>();
            for (int i = 3; i <= report.getLastRowNum(); i++) {
                lines.add(report.getRow(i).getCell(0).getStringCellValue() + "|"
                        + report.getRow(i).getCell(1).getStringCellValue());
            }
            assertThat(lines).contains(
                    "大屏概览|页面数：3",
                    "关键组件|经营总览（1 个组件）",
                    "关键组件|总览指标 Overview KPI (number)",
                    "关键组件|采购明细表 Details Table (table)",
                    "关键组件|（暂无组件）");
            Sheet summarySheet = workbook.getSheet("摘要");
            Map<String, String> summaryValues = new HashMap<>();
            for (int i = 1; i <= summarySheet.getLastRowNum(); i++) {
                summaryValues.put(
                        summarySheet.getRow(i).getCell(0).getStringCellValue(),
                        summarySheet.getRow(i).getCell(1).getStringCellValue());
            }
            assertThat(summaryValues).containsEntry("pageCount", "3").containsEntry("componentCount", "2");
        }
    }

    @Test
    void generateAcceptsExcelOutputAndRejectsUnknownFormats() throws Exception {
        AnalyticsExploreSession session = new AnalyticsExploreSession();
        ReflectionTestUtils.setField(session, "id", 15L);
        session.setCreatorId(7L);
        when(exploreSessionRepository.findById(15L)).thenReturn(Optional.of(session));
        when(reportRunRepository.save(any(AnalyticsReportRun.class))).thenAnswer(inv -> inv.getArgument(0));

        var excel = objectMapper.readTree("{\"sourceType\":\"session\",\"sourceId\":15,\"outputFormat\":\"excel\"}");
        assertThat(reportFactoryService.generate(excel, 7L, false).get("outputFormat")).isEqualTo("xlsx");
        var csv = objectMapper.readTree("{\"sourceType\":\"session\",\"sourceId\":15,\"outputFormat\":\"csv\"}");
        assertThatThrownBy(() -> reportFactoryService.generate(csv, 7L, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("xlsx");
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
        screenVersion.setComponentsJson("""
                [{"name":"单页组件","type":"number"}]
                """);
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
        Map<String, Object> screenRun = reportFactoryService.generate(screenPayload, 7L, false);
        assertThat(screenRun.get("status")).isEqualTo("completed");
        JsonNode screenSummary = (JsonNode) screenRun.get("summary");
        assertThat(screenSummary.path("pageCount").asInt()).isEqualTo(1);
        assertThat(screenSummary.path("componentCount").asInt()).isEqualTo(1);

        // Superuser allowed across users
        assertThat(reportFactoryService.generate(sessionPayload, 99L, true).get("status")).isEqualTo("completed");
        assertThat(reportFactoryService.generate(screenPayload, 99L, true).get("status")).isEqualTo("completed");
    }

    @Test
    void exportRunEnforcesClassificationSealAndDeniesLowClearanceOrMissingSnapshot() throws Exception {
        AnalyticsConsumerClassificationService classificationService = mock(AnalyticsConsumerClassificationService.class);
        ReportFactoryResource securedResource = new ReportFactoryResource(
                sessionService,
                reportFactoryService,
                classificationService);

        AnalyticsReportRun screenRun = new AnalyticsReportRun();
        ReflectionTestUtils.setField(screenRun, "id", 101L);
        screenRun.setCreatorId(7L);
        screenRun.setSourceType("screen");
        screenRun.setSourceId(31L);
        screenRun.setOutputFormat("pdf");
        screenRun.setSummaryJson("{\"title\":\"涉密大屏报告\"}");
        screenRun.setContentMarkdown("# 涉密大屏报告\n\n## 概览\n核心指标汇总\n");
        when(reportRunRepository.findById(101L)).thenReturn(Optional.of(screenRun));

        AnalyticsUser actor = new AnalyticsUser();
        actor.setId(7L);
        actor.setActive(true);
        actor.setPlatformUsername("analyst01");

        // 1. Low personnel clearance -> 403
        MockHttpServletRequest deniedReq = new MockHttpServletRequest("GET", "/api/report-factory/runs/101/export");
        deniedReq.addHeader("X-DTS-Personnel-Level", "PUBLIC");
        when(sessionService.resolveUser(deniedReq)).thenReturn(Optional.of(actor));
        when(classificationService.sealReportRunExport(eq(screenRun), anyString(), eq("PUBLIC")))
                .thenThrow(new AnalyticsConsumerClassificationService.PersonnelClassificationDeniedException(
                        "Personnel classification does not allow access to screen 31"));

        ResponseEntity<byte[]> deniedResp = securedResource.exportRun(101L, "pdf", deniedReq);
        assertThat(deniedResp.getStatusCode().value()).isEqualTo(403);

        // 2. Missing / blocked classification -> 409
        MockHttpServletRequest missingReq = new MockHttpServletRequest("GET", "/api/report-factory/runs/101/export");
        missingReq.addHeader("X-DTS-Personnel-Level", "GENERAL");
        when(sessionService.resolveUser(missingReq)).thenReturn(Optional.of(actor));
        when(classificationService.sealReportRunExport(eq(screenRun), anyString(), eq("SECRET")))
                .thenThrow(new IllegalStateException("Classification missing"));

        ResponseEntity<byte[]> conflictResp = securedResource.exportRun(101L, "pdf", missingReq);
        assertThat(conflictResp.getStatusCode().value()).isEqualTo(409);

        // 3. Authorized clearance -> 200 + classification headers + sealed PDF banner
        MockHttpServletRequest okReq = new MockHttpServletRequest("GET", "/api/report-factory/runs/101/export");
        okReq.addHeader("X-DTS-Personnel-Level", "CONFIDENTIAL");
        when(sessionService.resolveUser(okReq)).thenReturn(Optional.of(actor));
        when(classificationService.sealReportRunExport(eq(screenRun), anyString(), eq("CONFIDENTIAL")))
                .thenReturn(new AnalyticsClassificationClient.ExportSeal(
                        "snap-seal-101", "report-run-101.pdf", "SECRET", 4L));

        ResponseEntity<byte[]> okResp = securedResource.exportRun(101L, "pdf", okReq);
        assertThat(okResp.getStatusCode().value()).isEqualTo(200);
        assertThat(okResp.getHeaders().getFirst("X-DTS-Classification")).isEqualTo("SECRET");
        assertThat(okResp.getHeaders().getFirst("X-DTS-Classification-Snapshot")).isEqualTo("snap-seal-101");
        try (PDDocument doc = PDDocument.load(okResp.getBody())) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("SECRET", "snap-seal-101", "analyst01");
        }
    }

    @Test
    void exportRunRejectsSpoofedClassificationHeaderAndMissingPersonnelLevel() throws Exception {
        AnalyticsClassificationClient classificationClient = mock(AnalyticsClassificationClient.class);
        AnalyticsConsumerClassificationService realClassificationService = new AnalyticsConsumerClassificationService(
                classificationClient,
                mock(AnalyticsCardRepository.class),
                mock(AnalyticsDashboardCardRepository.class),
                mock(AnalyticsMetricRepository.class),
                screenRepository,
                mock(AnalyticsTableRepository.class),
                mock(AnalyticsDatabaseRepository.class),
                mock(AnalyticsSemanticModelRepository.class),
                objectMapper,
                exploreSessionRepository);
        ReportFactoryResource securedResource = new ReportFactoryResource(
                sessionService,
                reportFactoryService,
                realClassificationService);

        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(31L);
        screen.setCreatorId(7L);
        screen.setClassification("CONFIDENTIAL");
        screen.setClassificationSnapshotId("snap-31");
        screen.setClassificationSnapshotVersion(2L);
        screen.setComponentsJson("[]");
        when(screenRepository.findById(31L)).thenReturn(Optional.of(screen));
        when(classificationClient.requireCurrent("SCREEN", "screen:31"))
                .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                        "SCREEN", "screen:31", "CONFIDENTIAL", "snap-31", 2L, List.of(), null, List.of()));

        AnalyticsReportRun screenRun = new AnalyticsReportRun();
        ReflectionTestUtils.setField(screenRun, "id", 102L);
        screenRun.setCreatorId(7L);
        screenRun.setSourceType("screen");
        screenRun.setSourceId(31L);
        screenRun.setOutputFormat("pdf");
        screenRun.setSummaryJson("{\"title\":\"机密大屏报告\"}");
        screenRun.setContentMarkdown("# 机密大屏报告\n\n内容\n");
        when(reportRunRepository.findById(102L)).thenReturn(Optional.of(screenRun));

        AnalyticsUser actor = new AnalyticsUser();
        actor.setId(7L);
        actor.setActive(true);
        actor.setPlatformUsername("analyst01");

        // Spoofed X-DTS-Classification: CONFIDENTIAL with X-DTS-Personnel-Level: GENERAL (max SECRET) -> 403
        MockHttpServletRequest spoofedReq = new MockHttpServletRequest("GET", "/api/report-factory/runs/102/export");
        spoofedReq.addHeader("X-DTS-Personnel-Level", "GENERAL");
        spoofedReq.addHeader("X-DTS-Classification", "CONFIDENTIAL");
        when(sessionService.resolveUser(spoofedReq)).thenReturn(Optional.of(actor));

        ResponseEntity<byte[]> spoofedResp = securedResource.exportRun(102L, "pdf", spoofedReq);
        assertThat(spoofedResp.getStatusCode().value()).isEqualTo(403);

        // X-DTS-Classification: CONFIDENTIAL alone without X-DTS-Personnel-Level -> fail-closed 403
        MockHttpServletRequest classificationOnlyReq = new MockHttpServletRequest("GET", "/api/report-factory/runs/102/export");
        classificationOnlyReq.addHeader("X-DTS-Classification", "CONFIDENTIAL");
        when(sessionService.resolveUser(classificationOnlyReq)).thenReturn(Optional.of(actor));

        ResponseEntity<byte[]> classificationOnlyResp = securedResource.exportRun(102L, "pdf", classificationOnlyReq);
        assertThat(classificationOnlyResp.getStatusCode().value()).isEqualTo(403);
        verify(classificationClient, never()).sealExport(anyString(), anyList(), anyString());

        // Authorized X-DTS-Personnel-Level: IMPORTANT (max CONFIDENTIAL) -> 200
        MockHttpServletRequest authorizedReq = new MockHttpServletRequest("GET", "/api/report-factory/runs/102/export");
        authorizedReq.addHeader("X-DTS-Personnel-Level", "IMPORTANT");
        when(sessionService.resolveUser(authorizedReq)).thenReturn(Optional.of(actor));
        when(classificationClient.sealExport(anyString(), anyList(), eq("dts-analytics:screen-export:31")))
                .thenReturn(new AnalyticsClassificationClient.ExportSeal(
                        "snap-31", "report-run-102.pdf", "CONFIDENTIAL", 2L));

        ResponseEntity<byte[]> authorizedResp = securedResource.exportRun(102L, "pdf", authorizedReq);
        assertThat(authorizedResp.getStatusCode().value()).isEqualTo(200);
        assertThat(authorizedResp.getHeaders().getFirst("X-DTS-Classification")).isEqualTo("CONFIDENTIAL");
    }
}
