package com.yuzhi.dts.platform.web.rest.internal;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.domain.catalog.CatalogLineageJob;
import com.yuzhi.dts.platform.repository.catalog.*;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.catalog.*;
import com.yuzhi.dts.platform.service.etl.IngestionLineageDeliveryService;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class OpenLineageIngestionAuthorizationTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class Fixture {
        @Bean OpenLineageReceiverResource resource() {
            var jobs = mock(CatalogLineageJobRepository.class);
            when(jobs.save(any(CatalogLineageJob.class))).thenAnswer(call -> {
                var job = call.<CatalogLineageJob>getArgument(0);
                job.setId(UUID.randomUUID());
                return job;
            });
            var delivery = mock(IngestionLineageDeliveryService.class);
            when(delivery.beginOpenLineage(any())).thenReturn(new IngestionLineageDeliveryService.NativeDelivery(
                10L, 100L, "orders-api", "API_TASK", Map.of("runId", "api-100", "jobId", "existing-job")));
            return new OpenLineageReceiverResource(mock(CatalogDatasetRepository.class),
                mock(CatalogDatasetLineageRepository.class), jobs,
                mock(CatalogClassificationService.class), mock(CatalogClassificationPropagationJobService.class), delivery);
        }
    }

    @AfterEach void clearAuthentication() { SecurityContextHolder.clearContext(); }

    void authenticate(String name, String authority) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            name, "n/a", List.of(new SimpleGrantedAuthority(authority))));
    }

    Map<String, Object> ingestionEvent() {
        return Map.of("eventType", "COMPLETE", "eventTime", "2026-11-16T00:00:00Z",
            "job", Map.of("namespace", "dts-ingestion", "name", "ingestion-task-10"),
            "run", Map.of("runId", "api-100"),
            "facets", Map.of("dtsIngestion", Map.of("taskId", "10", "executionId", "100",
                "taskName", "orders-api", "sourceType", "httpreader", "jobType", "API_TASK",
                "createdAt", "2026-11-16T00:00:00Z")));
    }

    @Test void trustedIngestionServiceCanSubmitItsOwnNamespace() {
        try (var context = new AnnotationConfigApplicationContext(Fixture.class)) {
            authenticate("service:dts-ingestion", AuthoritiesConstants.SERVICE_INTERNAL);
            assertThat(context.getBean(OpenLineageReceiverResource.class).receive(ingestionEvent()).getStatusCode().value())
                .isEqualTo(200);
        }
    }

    @Test void unrelatedServiceCannotCallTheReceiver() {
        try (var context = new AnnotationConfigApplicationContext(Fixture.class)) {
            authenticate("service:dts-analytics", AuthoritiesConstants.SERVICE_INTERNAL);
            assertThatThrownBy(() -> context.getBean(OpenLineageReceiverResource.class).receive(ingestionEvent()))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }
    }

    @Test void catalogMaintainerCannotForgeTheIngestionNamespace() {
        try (var context = new AnnotationConfigApplicationContext(Fixture.class)) {
            authenticate("catalog-admin", AuthoritiesConstants.ADMIN);
            assertThatThrownBy(() -> context.getBean(OpenLineageReceiverResource.class).receive(ingestionEvent()))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                    failure -> assertThat(failure.getStatusCode().value()).isEqualTo(403));
        }
    }

    @Test void existingMaintainerCanStillSubmitOtherProducerNamespaces() {
        try (var context = new AnnotationConfigApplicationContext(Fixture.class)) {
            authenticate("catalog-admin", AuthoritiesConstants.ADMIN);
            var event = new LinkedHashMap<String, Object>(ingestionEvent());
            event.put("job", Map.of("namespace", "airflow", "name", "existing-dag"));
            assertThat(context.getBean(OpenLineageReceiverResource.class).receive(event).getStatusCode().value()).isEqualTo(200);
        }
    }
}
