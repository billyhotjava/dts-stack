package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelImportDepartmentNamesTest {

    private static OrgNode node(String code, String name, OrgNode... children) {
        OrgNode node = new OrgNode();
        node.setDeptCode(code);
        node.setName(name);
        node.setChildren(List.of(children));
        return node;
    }

    @Test
    void namesNestedDepartmentsAndFallsBackToTheCode() {
        AdminDirectoryGateway directory = mock(AdminDirectoryGateway.class);
        when(directory.fetchOrgTreeReadOnly()).thenReturn(List.of(node("S10", "S10", node("1203", "信息部"), node("1204", "规划部"))));
        ModelImportDepartmentNames names = new ModelImportDepartmentNames(directory);

        assertThat(names.label("1203")).isEqualTo("信息部");
        assertThat(names.label(" 1204 ")).isEqualTo("规划部");
        assertThat(names.label("9999")).isEqualTo("部门 9999");
        assertThat(names.label(null)).isEqualTo("其他部门");
        verify(directory, times(1)).fetchOrgTreeReadOnly();
    }

    @Test
    void anUnavailableDirectoryNeverFailsAndIsRetriedAfterTheCacheWindow() {
        AdminDirectoryGateway directory = mock(AdminDirectoryGateway.class);
        when(directory.fetchOrgTreeReadOnly()).thenThrow(new IllegalStateException("Directory is disabled"))
            .thenReturn(List.of(node("1203", "信息部")));
        Instant start = Instant.parse("2026-11-05T00:00:00Z");
        Clock[] clock = { Clock.fixed(start, ZoneOffset.UTC) };
        ModelImportDepartmentNames names = new ModelImportDepartmentNames(directory, new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return clock[0].instant(); }
        });

        assertThat(names.label("1203")).isEqualTo("部门 1203");
        clock[0] = Clock.fixed(start.plus(Duration.ofMinutes(6)), ZoneOffset.UTC);
        assertThat(names.label("1203")).isEqualTo("信息部");
    }
}
