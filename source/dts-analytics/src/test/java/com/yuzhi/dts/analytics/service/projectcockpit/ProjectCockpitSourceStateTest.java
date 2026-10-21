package com.yuzhi.dts.analytics.service.projectcockpit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

class ProjectCockpitSourceStateTest {
    @ParameterizedTest
    @ValueSource(strings = {"READY", "DISABLED", "MODEL_NOT_INSTALLED", "SOURCE_BINDING_REQUIRED", "QUERY_FAILED", "UNKNOWN"})
    void onlyReadySourcesArePresentedAsBound(String status) {
        var warehouse = mock(ProjectCockpitWarehouseGateway.class);
        when(warehouse.currentSourceState()).thenReturn(
            new ProjectCockpitWarehouseGateway.SourceModelState(status, "来源状态说明"));
        var state = new ProjectCockpitTopicBindingGateway(warehouse).currentProjectManagementState();
        assertThat(state.bound()).isEqualTo("READY".equals(status));
        assertThat(state.status()).containsPattern("[\\u3400-\\u9fff]");
        assertThat(state.tableName()).isEqualTo("biz_dwd_project_node_v2");
        assertThat(state.message()).isEqualTo("来源状态说明");
    }

    @Test
    void metadataConnectionFailuresAreExplicitAndNeverReachBusinessReads() {
        var properties = new ProjectCockpitWarehouseProperties();
        properties.setEnabled(true);
        properties.setPlatformSourceId(UUID.randomUUID());
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class)))
            .thenThrow(new DataAccessResourceFailureException("fixture connection unavailable"));
        var beans = new StaticListableBeanFactory();
        beans.addBean("projectCockpitWarehouseJdbcTemplate", jdbc);
        var access = mock(ProjectCockpitSourceAccess.class);
        var warehouse = new ProjectCockpitWarehouseGateway(properties, beans.getBeanProvider(JdbcTemplate.class), access);
        assertThat(warehouse.loadSnapshot().status()).isEqualTo("QUERY_FAILED");
        verifyNoInteractions(access);
    }
}
