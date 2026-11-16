package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationService;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class FileExecutionSourceProxyResourceTest {
    @Configuration(proxyBeanMethods = false) @EnableMethodSecurity
    static class Config {
        @Bean FileExecutionSourceProxyResource resource(IngestionServiceClient ingestion, IngestionAccessDecisionService access,
            CatalogClassificationService classifications, ClassificationUtils clearance) {
            return new FileExecutionSourceProxyResource(ingestion, access, classifications, clearance);
        }
    }
    private AnnotationConfigApplicationContext context;
    private FileExecutionSourceProxyResource resource;
    private final IngestionServiceClient ingestion = mock(IngestionServiceClient.class);
    private final IngestionAccessDecisionService access = mock(IngestionAccessDecisionService.class);
    private final CatalogClassificationService classifications = mock(CatalogClassificationService.class);
    private final ClassificationUtils clearance = mock(ClassificationUtils.class);
    private CatalogClassificationSnapshot seal;

    @BeforeEach void setup() {
        context = new AnnotationConfigApplicationContext();
        context.getBeanFactory().registerSingleton("ingestion", ingestion);
        context.getBeanFactory().registerSingleton("access", access);
        context.getBeanFactory().registerSingleton("classifications", classifications);
        context.getBeanFactory().registerSingleton("clearance", clearance);
        context.register(Config.class); context.refresh();
        resource = context.getBean(FileExecutionSourceProxyResource.class);
        authenticate("ROLE_OP_ADMIN");
        when(access.sanitizeResponse(any())).thenAnswer(call -> call.getArgument(0));
        when(ingestion.getExecutionFileSource(10L, 20L)).thenReturn(new ApiResponse<>(200, "ok",
            Map.of("fileId", "historical-file", "fileHash", "a".repeat(64), "sheet", "预算")));
        seal = new CatalogClassificationSnapshot();
        seal.setEffectiveLevel("INTERNAL"); seal.setEvidenceChecksum("a".repeat(64));
        seal.setPropagationStatus(CatalogClassificationService.STATUS_PROPAGATED);
        when(classifications.resolve("FILE", "ingestion-upload:historical-file")).thenReturn(Optional.of(seal));
        when(clearance.getCurrentUserExplicitMaxLevel()).thenReturn(Optional.of("INTERNAL"));
    }
    @AfterEach void close() { SecurityContextHolder.clearContext(); context.close(); }

    @Test void checksTheHistoricalFileSealAndDisablesCaching() {
        var response = resource.get(10, 20);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        verify(access).requireTaskAccess(10L, true);
        verify(classifications).resolve("FILE", "ingestion-upload:historical-file");
    }
    @Test void lowCurrentTaskAccessCannotExposeAHigherClassifiedHistoricalFile() {
        seal.setEffectiveLevel("SECRET");
        assertThatThrownBy(() -> resource.get(10, 20)).isInstanceOf(ResponseStatusException.class)
            .satisfies(failure -> assertThat(((ResponseStatusException) failure).getStatusCode().value()).isEqualTo(403));
    }
    @Test void changedHistoricalChecksumRequiresReconfirmation() {
        seal.setEvidenceChecksum("b".repeat(64));
        assertThatThrownBy(() -> resource.get(10, 20)).isInstanceOf(ResponseStatusException.class)
            .satisfies(failure -> assertThat(((ResponseStatusException) failure).getStatusCode().value()).isEqualTo(409));
    }
    @Test void missingSealCannotBeReplacedByCurrentTaskClassification() {
        when(classifications.resolve("FILE", "ingestion-upload:historical-file")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> resource.get(10, 20)).isInstanceOf(ResponseStatusException.class)
            .satisfies(failure -> assertThat(((ResponseStatusException) failure).getStatusCode().value()).isEqualTo(404));
    }
    @Test void taskScopeIsCheckedBeforeFetchingSourceMetadata() {
        doThrow(new AccessDeniedException("different department")).when(access).requireTaskAccess(10L, true);
        assertThatThrownBy(() -> resource.get(10, 20)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(ingestion, classifications, clearance);
    }
    @Test void aViewerCannotInvokeTheMaintainerEndpoint() {
        authenticate("ROLE_DATA_ANALYST");
        assertThatThrownBy(() -> resource.get(10, 20)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(access, ingestion, classifications, clearance);
    }
    private void authenticate(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "operator", null, List.of(new SimpleGrantedAuthority(role))));
    }
}
