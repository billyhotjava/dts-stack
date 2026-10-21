package com.yuzhi.dts.analytics.service.projectcockpit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.analytics.service.ProjectCockpitService;
import com.yuzhi.dts.analytics.service.projectcockpit.ProjectCockpitWarehouseGateway.ProjectCockpitBatchSummary;
import com.yuzhi.dts.analytics.service.projectcockpit.ProjectCockpitWarehouseGateway.ProjectCockpitWarehouseSnapshot;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.RequestScope;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Real Spring scopes and deliberately interleaved users must not share readiness or batch metadata. */
class ProjectCockpitRequestIsolationTest {
    @Test
    void concurrentAllowedAndDeniedRequestsKeepTheirOwnSnapshot() throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().registerScope("request", new RequestScope());
            context.register(Fixture.class);
            context.refresh();
            var warehouse = context.getBean(ProjectCockpitWarehouseGateway.class);
            var master = context.getBean(ProjectCockpitMasterDataGateway.class);
            var allowedWritten = new CountDownLatch(1);
            var deniedWritten = new CountDownLatch(1);
            var allowedCompleted = new CountDownLatch(1);
            when(warehouse.loadSnapshot()).thenAnswer(invocation -> {
                var request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
                request.setAttribute("snapshotLoaded", true);
                return Boolean.TRUE.equals(request.getAttribute("allowed"))
                    ? new ProjectCockpitWarehouseSnapshot(true,
                        new ProjectCockpitBatchSummary("", "", null, null, "READY", 3, 0, 3, 3, 0, 0, 0),
                        List.of(), "EMPTY", "来源已授权，当前无有效节点。")
                    : new ProjectCockpitWarehouseSnapshot(true, null, List.of(),
                        "PERMISSION_DENIED", "无来源查看权限。");
            });
            when(master.currentState()).thenAnswer(invocation -> {
                var request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
                if (Boolean.TRUE.equals(request.getAttribute("snapshotLoaded"))) {
                    if (Boolean.TRUE.equals(request.getAttribute("allowed"))) {
                        allowedWritten.countDown();
                        assertThat(deniedWritten.await(5, TimeUnit.SECONDS)).isTrue();
                    } else {
                        assertThat(allowedWritten.await(5, TimeUnit.SECONDS)).isTrue();
                        deniedWritten.countDown();
                        assertThat(allowedCompleted.await(5, TimeUnit.SECONDS)).isTrue();
                    }
                }
                return new ProjectCockpitMasterDataGateway.ProjectCockpitMasterDataState(false, "未接入", "");
            });
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var allowed = executor.submit(() -> {
                    try { return read(context, true); }
                    finally { allowedCompleted.countDown(); }
                });
                var denied = executor.submit(() -> read(context, false));
                ObjectNode allowedResult = allowed.get(10, TimeUnit.SECONDS);
                ObjectNode deniedResult = denied.get(10, TimeUnit.SECONDS);
                assertThat(allowedResult.path("dataState").path("status").asText()).isEqualTo("EMPTY");
                assertThat(allowedResult.path("batch").path("totalRows").asInt()).isEqualTo(3);
                assertThat(deniedResult.path("dataState").path("status").asText()).isEqualTo("PERMISSION_DENIED");
                assertThat(deniedResult.path("batch").path("totalRows").asInt()).isZero();
            }
        }
    }

    private ObjectNode read(AnnotationConfigApplicationContext context, boolean allowed) {
        var request = new MockHttpServletRequest();
        request.setAttribute("allowed", allowed);
        var attributes = new ServletRequestAttributes(request);
        RequestContextHolder.setRequestAttributes(attributes);
        try {
            return context.getBean(ProjectCockpitService.class).dataSupport(
                new ProjectCockpitService.Filters(null, null, null, null, null));
        } finally {
            attributes.requestCompleted();
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(ProjectCockpitService.class)
    static class Fixture {
        @Bean ObjectMapper mapper() { return new ObjectMapper(); }
        @Bean ProjectCockpitWarehouseGateway warehouse() { return mock(ProjectCockpitWarehouseGateway.class); }
        @Bean ProjectCockpitMasterDataGateway master() { return mock(ProjectCockpitMasterDataGateway.class); }
        @Bean ProjectCockpitTopicBindingGateway topics() { return mock(ProjectCockpitTopicBindingGateway.class); }
    }
}
