package com.yuzhi.dts.analytics.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.analytics.domain.AnalyticsReportRun;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.service.AnalyticsClassificationClient;
import com.yuzhi.dts.analytics.service.AnalyticsConsumerClassificationService;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.ReportExcelRenderer;
import com.yuzhi.dts.analytics.service.ReportFactoryService;
import com.yuzhi.dts.analytics.service.ReportPdfRenderer;
import com.yuzhi.dts.analytics.service.ReportWordRenderer;
import com.yuzhi.dts.analytics.web.support.MetabaseAuth;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/report-factory")
public class ReportFactoryResource {

    private static final MediaType DOCX_MEDIA_TYPE = MediaType.parseMediaType(ReportWordRenderer.DOCX_CONTENT_TYPE);
    private static final MediaType XLSX_MEDIA_TYPE = MediaType.parseMediaType(ReportExcelRenderer.XLSX_CONTENT_TYPE);

    private final AnalyticsSessionService sessionService;
    private final ReportFactoryService reportFactoryService;
    private final AnalyticsConsumerClassificationService classificationService;

    public ReportFactoryResource(
            AnalyticsSessionService sessionService,
            ReportFactoryService reportFactoryService) {
        this(sessionService, reportFactoryService, null);
    }

    @Autowired
    public ReportFactoryResource(
            AnalyticsSessionService sessionService,
            ReportFactoryService reportFactoryService,
            AnalyticsConsumerClassificationService classificationService) {
        this.sessionService = sessionService;
        this.reportFactoryService = reportFactoryService;
        this.classificationService = classificationService;
    }

    @GetMapping(path = "/templates", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> listTemplates(
            @RequestParam(name = "limit", required = false, defaultValue = "100") int limit,
            HttpServletRequest request) {
        Optional<ResponseEntity<String>> auth = MetabaseAuth.requireUser(sessionService, request);
        if (auth.isPresent()) {
            return auth.get();
        }
        return ResponseEntity.ok(reportFactoryService.listTemplates(limit));
    }

    @PostMapping(path = "/templates", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> createTemplate(@RequestBody(required = false) JsonNode body, HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("Unauthenticated");
        }
        return ResponseEntity.ok(reportFactoryService.saveTemplate(null, body, user.get().getId()));
    }

    @PutMapping(path = "/templates/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateTemplate(
            @PathVariable("id") long id,
            @RequestBody(required = false) JsonNode body,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("Unauthenticated");
        }
        return ResponseEntity.ok(reportFactoryService.saveTemplate(id, body, user.get().getId()));
    }

    @DeleteMapping(path = "/templates/{id}")
    public ResponseEntity<?> deleteTemplate(@PathVariable("id") long id, HttpServletRequest request) {
        Optional<ResponseEntity<String>> auth = MetabaseAuth.requireUser(sessionService, request);
        if (auth.isPresent()) {
            return auth.get();
        }
        reportFactoryService.archiveTemplate(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping(path = "/runs", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> listRuns(
            @RequestParam(name = "limit", required = false, defaultValue = "100") int limit,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("Unauthenticated");
        }
        return ResponseEntity.ok(reportFactoryService.listRuns(user.get().getId(), user.get().isSuperuser(), limit));
    }

    @GetMapping(path = "/runs/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> getRun(@PathVariable("id") long id, HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("Unauthenticated");
        }
        return ResponseEntity.ok(reportFactoryService.getRun(id, user.get().getId(), user.get().isSuperuser()));
    }

    @PostMapping(path = "/generate", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> generate(@RequestBody(required = false) JsonNode body, HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("Unauthenticated");
        }
        return ResponseEntity.ok(reportFactoryService.generate(body, user.get().getId(), user.get().isSuperuser()));
    }

    @GetMapping(path = "/runs/{id}/export")
    public ResponseEntity<byte[]> exportRun(
            @PathVariable("id") long id,
            @RequestParam(name = "format", required = false, defaultValue = "html") String format,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return ResponseEntity.status(401)
                    .contentType(MediaType.TEXT_PLAIN)
                    .body("Unauthenticated".getBytes(StandardCharsets.UTF_8));
        }
        AnalyticsUser actor = user.orElseThrow();
        String safeFormat = format == null ? "html" : format.trim().toLowerCase(Locale.ROOT);
        MediaType contentType;
        String extension;
        if ("docx".equals(safeFormat) || "word".equals(safeFormat)) {
            contentType = DOCX_MEDIA_TYPE;
            extension = "docx";
        } else if ("pdf".equals(safeFormat)) {
            contentType = MediaType.APPLICATION_PDF;
            extension = "pdf";
        } else if ("xlsx".equals(safeFormat) || "excel".equals(safeFormat)) {
            contentType = XLSX_MEDIA_TYPE;
            extension = "xlsx";
        } else if ("markdown".equals(safeFormat)) {
            contentType = MediaType.TEXT_PLAIN;
            extension = "md";
        } else {
            contentType = MediaType.TEXT_HTML;
            extension = "html";
        }

        AnalyticsClassificationClient.ExportSeal exportSeal = null;
        ReportPdfRenderer.ExportMetadata exportMetadata = ReportPdfRenderer.ExportMetadata.empty();
        if (classificationService != null) {
            AnalyticsReportRun run = reportFactoryService.getAuthorizedRun(id, actor.getId(), actor.isSuperuser());
            String fileSubjectKey = "report-run-export:" + UUID.randomUUID() + ":report-run-" + id + "." + extension;
            String callerClassification = PlatformContext.from(request).classification();
            try {
                exportSeal = classificationService.sealReportRunExport(run, fileSubjectKey, callerClassification);
            } catch (AnalyticsConsumerClassificationService.PersonnelClassificationDeniedException ex) {
                return ResponseEntity.status(403)
                        .contentType(MediaType.TEXT_PLAIN)
                        .body(ex.getMessage().getBytes(StandardCharsets.UTF_8));
            } catch (RuntimeException ex) {
                return ResponseEntity.status(409)
                        .contentType(MediaType.TEXT_PLAIN)
                        .body("Report classification is missing or awaiting recomputation".getBytes(StandardCharsets.UTF_8));
            }
            String exportedBy = actor.getPlatformUsername() != null && !actor.getPlatformUsername().isBlank()
                    ? actor.getPlatformUsername()
                    : actor.getEmail();
            exportMetadata = new ReportPdfRenderer.ExportMetadata(
                    exportSeal.effectiveLevel(),
                    exportSeal.snapshotId(),
                    exportedBy,
                    Instant.now());
        }

        byte[] bytes = reportFactoryService.exportRun(id, format, actor.getId(), actor.isSuperuser(), exportMetadata);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(contentType);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("report-run-" + id + "." + extension)
                .build());
        if (exportSeal != null) {
            headers.set("X-DTS-Classification", exportSeal.effectiveLevel());
            headers.set("X-DTS-Classification-Snapshot", exportSeal.snapshotId());
        }
        return ResponseEntity.ok().headers(headers).body(bytes);
    }
}
