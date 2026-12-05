package com.yuzhi.dts.platform.web.rest.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

class CatalogSprint72OpAdminAuthorizationTest {

    @Test
    void platformOperatorCanMaintainClassificationLifecycleAndMigration() {
        assertMethodAllowsOpAdmin(CatalogGovernanceWorkbenchResource.class, "lifecycleMetrics");
        assertMethodAllowsOpAdmin(CatalogGovernanceWorkbenchResource.class, "issues");
        assertMethodAllowsOpAdmin(CatalogLifecycleGovernanceResource.class, "submit");
        assertMethodAllowsOpAdmin(CatalogClassificationResource.class, "seal");
        assertMethodAllowsOpAdmin(CatalogConsumerClassificationResource.class, "derive");

        PreAuthorize migrationAuthorization =
            CatalogClassificationMigrationResource.class.getAnnotation(PreAuthorize.class);
        assertThat(migrationAuthorization).isNotNull();
        assertThat(migrationAuthorization.value()).contains("'ROLE_OP_ADMIN'");
    }

    @Test
    void governanceWorkbenchAndLifecycleControllersAllowOrgDataOwnersAndLeaders() {
        String[] orgRoles = {
            "'ROLE_INST_DATA_OWNER'",
            "'ROLE_INST_LEADER'",
            "'ROLE_DEPT_DATA_OWNER'",
            "'ROLE_DEPT_LEADER'",
        };
        for (String method : new String[] { "lifecycleMetrics", "issues", "pendingLifecycleRequests" }) {
            assertMethodAllowsAll(CatalogGovernanceWorkbenchResource.class, method, orgRoles);
        }
        for (String method : new String[] { "submit", "list", "get", "approve", "reject", "retryDestruction", "consume" }) {
            assertMethodAllowsAll(CatalogLifecycleGovernanceResource.class, method, orgRoles);
        }
    }

    private static void assertMethodAllowsAll(Class<?> resourceType, String methodName, String... roles) {
        Method method = java.util.Arrays
            .stream(resourceType.getDeclaredMethods())
            .filter(candidate -> candidate.getName().equals(methodName))
            .findFirst()
            .orElseThrow();
        PreAuthorize authorization = method.getAnnotation(PreAuthorize.class);
        assertThat(authorization).isNotNull();
        for (String role : roles) {
            assertThat(authorization.value()).contains(role);
        }
    }

    private static void assertMethodAllowsOpAdmin(Class<?> resourceType, String methodName) {
        Method method = java.util.Arrays
            .stream(resourceType.getDeclaredMethods())
            .filter(candidate -> candidate.getName().equals(methodName))
            .findFirst()
            .orElseThrow();
        PreAuthorize authorization = method.getAnnotation(PreAuthorize.class);
        assertThat(authorization).isNotNull();
        assertThat(authorization.value()).contains("'ROLE_OP_ADMIN'");
    }
}
