package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsCard;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsBookmarkRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import com.yuzhi.dts.analytics.service.ActivityService;
import com.yuzhi.dts.analytics.service.AnalyticsAssetAccessRegistrar;
import com.yuzhi.dts.analytics.service.AnalyticsClassificationClient;
import com.yuzhi.dts.analytics.service.AnalyticsConsumerClassificationService;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.AssetListFilterService;
import com.yuzhi.dts.analytics.service.EntityIdGenerator;
import com.yuzhi.dts.analytics.service.PublicLinkService;
import com.yuzhi.dts.analytics.service.QueryExecutionFacade;
import com.yuzhi.dts.analytics.service.QueryExportService;
import com.yuzhi.dts.analytics.service.QueryMetricsService;
import com.yuzhi.dts.analytics.service.QueryTraceService;
import com.yuzhi.dts.analytics.service.RevisionService;
import com.yuzhi.dts.analytics.service.ScreenCardAccessService;
import com.yuzhi.dts.analytics.service.analysis.AnalysisQueryGateway;
import com.yuzhi.dts.analytics.service.analysis.AnalysisQuerySpec;
import com.yuzhi.dts.analytics.service.semantic.SemanticQueryService;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class CardResourceExportTest {

    @Test
    void exportCard_handlesGovernedAnalysisCardAndFormatsRfc5987ContentDisposition() throws Exception {
        AnalyticsSessionService sessionService = mock(AnalyticsSessionService.class);
        AnalyticsCardRepository cardRepository = mock(AnalyticsCardRepository.class);
        QueryExecutionFacade queryExecutionFacade = mock(QueryExecutionFacade.class);
        AnalyticsConsumerClassificationService classificationService = mock(AnalyticsConsumerClassificationService.class);
        AnalysisQueryGateway analysisQueryGateway = mock(AnalysisQueryGateway.class);
        ObjectMapper objectMapper = new ObjectMapper();
        QueryExportService exportService = new QueryExportService(objectMapper);

        CardResource resource = new CardResource(
                sessionService,
                cardRepository,
                mock(AnalyticsBookmarkRepository.class),
                mock(AnalyticsUserRepository.class),
                mock(ActivityService.class),
                queryExecutionFacade,
                mock(EntityIdGenerator.class),
                mock(PublicLinkService.class),
                mock(RevisionService.class),
                exportService,
                mock(QueryMetricsService.class),
                mock(QueryTraceService.class),
                mock(AssetListFilterService.class),
                mock(SemanticQueryService.class),
                classificationService,
                objectMapper,
                mock(AnalyticsAssetAccessRegistrar.class),
                analysisQueryGateway,
                mock(ScreenCardAccessService.class));

        UUID datasetId = UUID.randomUUID();
        AnalyticsCard card = new AnalyticsCard();
        card.setId(42L);
        card.setName("经营周报 分析");
        card.setCardType("analysis");
        card.setQueryDatasetId(datasetId);
        card.setDatasetQueryJson("""
                {
                  "apiVersion": "dts.analysis/v1",
                  "dataset": {"id": "%s", "version": 1, "contractVersion": "r1", "checksum": "chk"},
                  "dimensions": [{"field": "dept_code"}],
                  "metrics": [],
                  "derivedMetrics": [],
                  "filters": [],
                  "orderBy": [],
                  "limit": 100,
                  "visualization": {"type": "table", "settings": {}}
                }
                """.formatted(datasetId));

        AnalyticsUser actor = new AnalyticsUser();
        actor.setId(7L);
        actor.setPlatformUsername("alice");
        actor.setActive(true);

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/card/42/query/csv");
        request.addHeader("X-DTS-User", "alice");
        request.addHeader("X-DTS-Personnel-Level", "INTERNAL");
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(sessionService.resolveUser(request)).thenReturn(Optional.of(actor));
        when(cardRepository.findById(42L)).thenReturn(Optional.of(card));
        when(classificationService.sealCardExport(eq(42L), any(), any()))
                .thenReturn(new AnalyticsClassificationClient.ExportSeal(
                        "snap-42", "file-key", "INTERNAL", 1L));
        when(analysisQueryGateway.preview(eq(actor), any(AnalysisQuerySpec.class), any()))
                .thenReturn(new AnalysisQueryGateway.AnalysisQueryResult(
                        "q-42",
                        List.of(Map.of("name", "dept_code", "display_name", "dept_code")),
                        List.of(List.of("D01")),
                        1,
                        false,
                        false,
                        8L,
                        "chk"));

        resource.exportCsv(42L, null, request, response);

        assertThat(response.getStatus()).isEqualTo(200);
        String expectedEncoded = URLEncoder.encode("经营周报 分析.csv", StandardCharsets.UTF_8).replace("+", "%20");
        assertThat(response.getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"card-42.csv\"; filename*=UTF-8''" + expectedEncoded);
        assertThat(response.getHeader("X-DTS-Classification")).isEqualTo("INTERNAL");
        assertThat(response.getHeader("X-DTS-Classification-Snapshot")).isEqualTo("snap-42");
        assertThat(response.getContentAsString()).contains("dept_code").contains("D01");

        verify(analysisQueryGateway).preview(eq(actor), any(AnalysisQuerySpec.class), any());
        verifyNoInteractions(queryExecutionFacade);
    }
}
