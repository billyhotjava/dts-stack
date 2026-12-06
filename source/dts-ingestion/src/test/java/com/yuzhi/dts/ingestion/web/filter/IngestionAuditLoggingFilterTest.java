package com.yuzhi.dts.ingestion.web.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.ingestion.service.audit.IngestionHttpAuditForwarderService;
import com.yuzhi.dts.ingestion.service.audit.IngestionHttpAuditForwarderService.IngestionHttpAuditEvent;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class IngestionAuditLoggingFilterTest {

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void authenticatedRequestEmitsSixElementAuditAndDeduplicatesFastRepeatedReads() throws Exception {
        IngestionHttpAuditForwarderService forwarder = mock(IngestionHttpAuditForwarderService.class);
        when(forwarder.isEnabled()).thenReturn(true);
        IngestionAuditLoggingFilter filter = new IngestionAuditLoggingFilter(providerOf(forwarder));

        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("opadmin", "n/a", List.of(new SimpleGrantedAuthority("ROLE_OP_ADMIN")))
        );

        MockHttpServletRequest req1 = new MockHttpServletRequest("GET", "/api/ingestion/tasks/12");
        req1.addHeader("X-Forwarded-For", "223.86.189.10");
        req1.setLocalAddr("10.88.4.10");
        req1.addHeader("User-Agent", "JUnit");
        filter.doFilter(req1, new MockHttpServletResponse(), (r, s) -> {});

        // Second identical read within 2s is deduplicated
        MockHttpServletRequest req2 = new MockHttpServletRequest("GET", "/api/ingestion/tasks/12");
        filter.doFilter(req2, new MockHttpServletResponse(), (r, s) -> {});

        ArgumentCaptor<IngestionHttpAuditEvent> captor = ArgumentCaptor.forClass(IngestionHttpAuditEvent.class);
        verify(forwarder, times(1)).record(captor.capture());
        IngestionHttpAuditEvent event = captor.getValue();
        assertThat(event.actor()).isEqualTo("opadmin");
        assertThat(event.clientIp()).isEqualTo("223.86.189.10");
        assertThat(event.targetIp()).isEqualTo("10.88.4.10");
        assertThat(event.affectedFeature()).isEqualTo("数据接入 / 查看接入任务");
        assertThat(event.httpStatus()).isEqualTo(200);
        assertThat(event.result()).isEqualTo("SUCCESS");
        assertThat(event.resourceId()).isEqualTo("12");
    }

    @Test
    void unauthenticatedFailuresEmitSixElementsOnceAcrossStatusCodesAndExceptions() throws Exception {
        IngestionHttpAuditForwarderService forwarder = mock(IngestionHttpAuditForwarderService.class);
        when(forwarder.isEnabled()).thenReturn(true);
        IngestionAuditLoggingFilter filter = new IngestionAuditLoggingFilter(providerOf(forwarder));

        for (int status : List.of(401, 403, 404, 405)) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/ingestion/tasks");
            req.setRemoteAddr("10.10.4.1");
            req.setLocalAddr("10.88.4.1");
            filter.doFilter(req, new MockHttpServletResponse(), (r, s) -> ((HttpServletResponse) s).setStatus(status));

            // Error dispatch on same request is not double-logged
            req.setDispatcherType(DispatcherType.ERROR);
            filter.doFilter(req, new MockHttpServletResponse(), (r, s) -> {});
        }

        MockHttpServletRequest req500 = new MockHttpServletRequest("POST", "/api/ingestion/rollback/execute");
        req500.setRemoteAddr("10.10.4.2");
        req500.setLocalAddr("10.88.4.2");
        RuntimeException boom = new IllegalStateException("secret-db-err");
        assertThatThrownBy(() ->
            filter.doFilter(req500, new MockHttpServletResponse(), (r, s) -> {
                throw boom;
            })
        ).isSameAs(boom);

        ArgumentCaptor<IngestionHttpAuditEvent> captor = ArgumentCaptor.forClass(IngestionHttpAuditEvent.class);
        verify(forwarder, times(5)).record(captor.capture());
        List<IngestionHttpAuditEvent> events = captor.getAllValues();
        assertThat(events).extracting(IngestionHttpAuditEvent::httpStatus).containsExactly(401, 403, 404, 405, 500);
        assertThat(events).allSatisfy(ev -> {
            assertThat(ev.actor()).isEqualTo("unauthenticated");
            assertThat(ev.result()).isEqualTo("FAILED");
            assertThat(ev.targetIp()).startsWith("10.88.4.");
            assertThat(ev.affectedFeature()).startsWith("数据接入 / ");
            assertThat(ev.errorReason()).isNotBlank().doesNotContain("secret-db-err");
        });
    }

    @Test
    void noOpsCleanlyWhenForwarderUnavailableOrUnconfigured() throws Exception {
        IngestionHttpAuditForwarderService forwarder = mock(IngestionHttpAuditForwarderService.class);
        when(forwarder.isEnabled()).thenReturn(false);
        IngestionAuditLoggingFilter disabledFilter = new IngestionAuditLoggingFilter(providerOf(forwarder));
        disabledFilter.doFilter(new MockHttpServletRequest("POST", "/api/ingestion/tasks"), new MockHttpServletResponse(), (r, s) -> {});
        verify(forwarder, never()).record(any());

        IngestionAuditLoggingFilter missingFilter = new IngestionAuditLoggingFilter(providerOf(null));
        missingFilter.doFilter(new MockHttpServletRequest("POST", "/api/ingestion/tasks"), new MockHttpServletResponse(), (r, s) -> {});
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<IngestionHttpAuditForwarderService> providerOf(IngestionHttpAuditForwarderService service) {
        ObjectProvider<IngestionHttpAuditForwarderService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(service);
        return provider;
    }
}
