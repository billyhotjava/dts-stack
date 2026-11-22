package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.infra.DefaultDestinationSyncService;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class FileScopePreviewProxyResourceTest {
    private final IngestionServiceClient ingestion = mock(IngestionServiceClient.class);
    private final IngestionAccessDecisionService access = mock(IngestionAccessDecisionService.class);
    private final DefaultDestinationSyncService destinations = mock(DefaultDestinationSyncService.class);
    private final FileScopePreviewProxyResource resource = new FileScopePreviewProxyResource(ingestion, access, destinations);
    private final UUID sourceId = UUID.fromString("240c2161-0d3e-4905-b998-155d2e248941");

    @BeforeEach
    void setup() {
        when(access.sanitizeResponse(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void checksTheTaskAndTargetBeforeRequestingAReadonlyPreview() {
        var request = request(7L);
        when(ingestion.previewFileScope(request)).thenReturn(new ApiResponse<>(200, "ok", Map.of("currentRows", 10)));
        var response = resource.preview(request);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        var order = inOrder(access, ingestion);
        order.verify(access).requireTaskAccess(7L, true);
        order.verify(access).requireDataSourceAccess(sourceId, true);
        order.verify(ingestion).previewFileScope(request);
    }

    @Test
    void deniesAnInaccessibleTargetWithoutQueryingTheIngestionService() {
        when(access.requireDataSourceAccess(sourceId, true))
            .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> resource.preview(request(null))).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(ingestion);
    }

    @Test
    void aMissingTargetPreviewDoesNotReturnHttpSuccess() {
        var request = request(null);
        when(ingestion.previewFileScope(request)).thenReturn(new ApiResponse<>(404, "not found", null));
        assertThat(resource.preview(request).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void resolvesUnqualifiedNamesAgainstTheAuthorizedSelectedWarehouseForAnEdit() {
        var selectedWarehouse = UUID.randomUUID();
        var request = new FileScopePreviewProxyResource.Request(7L, selectedWarehouse, " ods_file ", "department-a", "2026-11");
        var forwarded = new FileScopePreviewProxyResource.Request(7L, selectedWarehouse, "west.ods_file", "department-a", "2026-11");
        when(destinations.previewDestinationSchema(selectedWarehouse)).thenReturn("west");
        when(ingestion.previewFileScope(forwarded)).thenReturn(new ApiResponse<>(200, "ok", Map.of()));

        assertThat(resource.preview(request).getStatusCode().value()).isEqualTo(200);
        var order = inOrder(access, destinations, ingestion);
        order.verify(access).requireTaskAccess(7L, true);
        order.verify(access).requireDataSourceAccess(selectedWarehouse, true);
        order.verify(destinations).previewDestinationSchema(selectedWarehouse);
        order.verify(ingestion).previewFileScope(forwarded);
    }

    @Test
    void keepsTheExplicitSchemaWithoutReadingTheDefault() {
        var request = new FileScopePreviewProxyResource.Request(null, sourceId, "archive.ods_file", "department-a", "2026-11");
        when(ingestion.previewFileScope(request)).thenReturn(new ApiResponse<>(200, "ok", Map.of()));

        assertThat(resource.preview(request).getStatusCode().value()).isEqualTo(200);
        verifyNoInteractions(destinations);
    }

    @Test
    void aMissingSelectedWarehouseCannotFallBackToTheDefaultWarehouse() {
        var request = new FileScopePreviewProxyResource.Request(null, sourceId, "ods_file", "department-a", "2026-11");
        when(destinations.previewDestinationSchema(sourceId)).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> resource.preview(request)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(ingestion);
    }

    private FileScopePreviewProxyResource.Request request(Long taskId) {
        return new FileScopePreviewProxyResource.Request(taskId, sourceId, "public.ods_file", "department-a", "2026-11");
    }
}
