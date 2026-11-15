package com.yuzhi.dts.ingestion.web.rest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.yuzhi.dts.ingestion.service.etl.IngestionHistorySyncService;
import com.yuzhi.dts.ingestion.service.dto.IngestionHistorySyncDTO;
import com.yuzhi.dts.ingestion.security.AuthoritiesConstants;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.*;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class IngestionHistorySyncResourceTest {
    AnnotationConfigApplicationContext context;
    IngestionHistorySyncResource resource;
    IngestionHistorySyncService history;
    @Configuration(proxyBeanMethods=false)
    @EnableMethodSecurity
    static class SecurityFixture {
        @Bean IngestionHistorySyncService history() { return mock(IngestionHistorySyncService.class); }
        @Bean IngestionHistorySyncResource resource(IngestionHistorySyncService history) { return new IngestionHistorySyncResource(history); }
    }
    @BeforeEach void open() {
        context=new AnnotationConfigApplicationContext(SecurityFixture.class);
        resource=context.getBean(IngestionHistorySyncResource.class);
        history=context.getBean(IngestionHistorySyncService.class);
    }
    @AfterEach void close() { SecurityContextHolder.clearContext();context.close(); }

    void maintainer() {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
            "fixture-maintainer","",List.of(new SimpleGrantedAuthority(AuthoritiesConstants.INFRA_MAINTAINERS[0]))));
    }

    @Test void unauthenticatedHistoryReadCannotReachTheObservationService() {
        assertThatThrownBy(() -> resource.getStatus(1L)).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        verifyNoInteractions(history);
    }

    @Test void nonMaintainerHistoryReadCannotReachTheObservationService() {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
            "fixture-viewer","",List.of(new SimpleGrantedAuthority("ROLE_FIXTURE_VIEWER"))));
        assertThatThrownBy(() -> resource.getStatus(1L)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(history);
    }

    @Test void authorizedReadReturnsThePersistedDiagnosticWithoutStartingSynchronization() throws Exception {
        maintainer();
        when(history.getStatus(1L)).thenReturn(Optional.of(new IngestionHistorySyncDTO(
            "FAILED",java.time.Instant.parse("2026-11-16T00:00:00Z"),"历史补齐暂不可用，当前显示已保存的运行记录。")));
        MockMvcBuilders.standaloneSetup(resource).build().perform(get("/api/ingestion/tasks/1/history-sync"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
            .andExpect(jsonPath("$.message").value("历史补齐暂不可用，当前显示已保存的运行记录。"))
            .andExpect(jsonPath("$.dagId").doesNotExist());
        verify(history).getStatus(1L);
        verifyNoMoreInteractions(history);
    }

    @Test void missingTaskReturns404() throws Exception {
        maintainer();
        when(history.getStatus(99L)).thenReturn(Optional.empty());
        MockMvcBuilders.standaloneSetup(resource).build().perform(get("/api/ingestion/tasks/99/history-sync"))
            .andExpect(status().isNotFound());
    }
}
