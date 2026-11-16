package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class FileSourceRowProxyResourceTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class Config {
        @Bean FileSourceRowProxyResource resource(IngestionServiceClient client, CatalogClassificationService classifications,
                                                 ClassificationUtils clearance) {
            return new FileSourceRowProxyResource(client, classifications, clearance);
        }
    }

    private AnnotationConfigApplicationContext context;
    private FileSourceRowProxyResource resource;
    private IngestionServiceClient ingestion;
    private CatalogClassificationService classifications;
    private ClassificationUtils clearance;
    private CatalogClassificationSnapshot seal;
    private final FileSourceRowProxyResource.Request request =
        new FileSourceRowProxyResource.Request("file-id", "a".repeat(64), 7, "预算", 1);

    @BeforeEach
    void setup() {
        context = new AnnotationConfigApplicationContext();
        ingestion = mock(IngestionServiceClient.class);
        classifications = mock(CatalogClassificationService.class);
        clearance = mock(ClassificationUtils.class);
        context.getBeanFactory().registerSingleton("ingestion", ingestion);
        context.getBeanFactory().registerSingleton("classifications", classifications);
        context.getBeanFactory().registerSingleton("clearance", clearance);
        context.register(Config.class);
        context.refresh();
        resource = context.getBean(FileSourceRowProxyResource.class);
        authenticate("ROLE_OP_ADMIN");
        when(clearance.getCurrentUserExplicitMaxLevel()).thenReturn(Optional.of("INTERNAL"));
        seal = new CatalogClassificationSnapshot();
        seal.setEvidenceChecksum("a".repeat(64));
        seal.setEffectiveLevel("INTERNAL");
        seal.setPropagationStatus(CatalogClassificationService.STATUS_PROPAGATED);
        when(classifications.resolve("FILE", "ingestion-upload:file-id")).thenReturn(Optional.of(seal));
    }

    @AfterEach
    void close() { SecurityContextHolder.clearContext(); context.close(); }

    @Test
    void returnsOriginalBusinessValuesOnlyAfterCheckingTheSealedFile() {
        Map<String, Object> row = row("file-id");
        when(ingestion.lookupFileSourceRow(any())).thenReturn(new ApiResponse<>(200, "ok", row));
        var response = resource.lookup(request);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody().getData()).isSameAs(row);
    }

    @Test
    void nonMaintainerCannotReadFilesEvenWithAnAssignedClearance() {
        authenticate("ROLE_USER");
        assertThatThrownBy(() -> resource.lookup(request)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(ingestion, classifications, clearance);
    }

    @Test
    void missingExplicitClearanceDoesNotFallBackToThePlatformDefault() {
        when(clearance.getCurrentUserExplicitMaxLevel()).thenReturn(Optional.empty());
        assertThat(resource.lookup(request).getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(ingestion, classifications);
    }

    @Test
    void lowerClearanceCannotReadOrProbeASealedHigherLevelFile() {
        seal.setEffectiveLevel("SECRET");
        assertThat(resource.lookup(request).getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(ingestion);
    }

    @Test
    void missingSealDoesNotForwardToTheInternalReader() {
        when(classifications.resolve("FILE", "ingestion-upload:file-id")).thenReturn(Optional.empty());
        assertThat(resource.lookup(request).getStatusCode().value()).isEqualTo(404);
        verifyNoInteractions(ingestion);
    }

    @Test
    void staleChecksumDoesNotForwardToTheInternalReader() {
        seal.setEvidenceChecksum("b".repeat(64));
        assertThat(resource.lookup(request).getStatusCode().value()).isEqualTo(409);
        verifyNoInteractions(ingestion);
    }

    @Test
    void pendingClassificationPropagationDoesNotForwardToTheInternalReader() {
        seal.setPropagationStatus(CatalogClassificationService.STATUS_PROPAGATION_PENDING);
        assertThat(resource.lookup(request).getStatusCode().value()).isEqualTo(409);
        verifyNoInteractions(ingestion);
    }

    @Test
    void unexpectedFileIdentityInTheUpstreamResponseDoesNotExposeItsData() {
        when(ingestion.lookupFileSourceRow(any())).thenReturn(new ApiResponse<>(200, "ok", row("wrong-file")));
        var response = resource.lookup(request);
        assertThat(response.getStatusCode().value()).isEqualTo(502);
        assertThat(response.getBody().getData()).isNull();
    }

    @Test
    void upstreamFailurePreservesFailureStatusWithoutReturningItsMessageOrPayload() {
        when(ingestion.lookupFileSourceRow(any())).thenReturn(new ApiResponse<>(404, "private storage details", Map.of("password", "secret")));
        var response = resource.lookup(request);
        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody().getData()).isNull();
        assertThat(response.getBody().getMessage()).doesNotContain("private");
    }

    @Test
    void theActualPlatformRouteValidatesInputBeforeAccessingAnyFile() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(resource).build();
        mvc.perform(post("/api/ingestion/files/source-rows/lookup").contentType(MediaType.APPLICATION_JSON)
                .content("{\"fileId\":\"file-id\",\"fileChecksum\":\"" + "a".repeat(64) + "\",\"rowNumber\":0}"))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(ingestion, classifications, clearance);
    }

    private Map<String, Object> row(String id) {
        return Map.of("fileId", id, "fileChecksum", "a".repeat(64), "rowNumber", 7,
            "headerCells", List.of(), "cells", List.of(Map.of("value", "password=original business text")));
    }

    private void authenticate(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "operator", null, List.of(new SimpleGrantedAuthority(role))));
    }
}
