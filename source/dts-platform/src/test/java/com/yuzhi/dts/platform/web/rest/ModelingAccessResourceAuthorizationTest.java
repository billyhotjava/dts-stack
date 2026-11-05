package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.modeling.ModelSpecAccessService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelingDepartmentScope;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ModelingAccessResourceAuthorizationTest {

    @ParameterizedTest
    @MethodSource("releaseRoles")
    void exposesReleaseCapabilityWithoutGrantingPureAdministratorsReleaseDuties(List<String> roles, boolean canRelease) {
        ModelingDepartmentScope departments = mock(ModelingDepartmentScope.class);
        when(departments.departments()).thenReturn(List.of());
        ModelingAccessResource resource = new ModelingAccessResource(
            mock(ModelSpecAccessService.class), departments, mock(ModelSpecApplicationService.class), "default"
        );
        ModelingIdentityService identities = new ModelingIdentityService(mock(AdminDirectoryGateway.class));
        ModelingUser user = new ModelingUser("actor", "actor", "建模用户", "1203", "信息部", roles, true, "GENERAL");

        Map<String, Object> authorization = identities.withIdentity(user, () -> resource.authorization().getData());

        assertThat(authorization).containsEntry("canModel", true).containsEntry("canReleaseModels", canRelease);
    }

    static Stream<Arguments> releaseRoles() {
        return Stream.of(
            Arguments.of(List.of(AuthoritiesConstants.ADMIN), false),
            Arguments.of(List.of(AuthoritiesConstants.OP_ADMIN), true),
            Arguments.of(List.of(AuthoritiesConstants.DEPT_DATA_OWNER), true),
            Arguments.of(List.of(AuthoritiesConstants.DEPT_LEADER), true),
            Arguments.of(List.of(AuthoritiesConstants.INST_DATA_OWNER), true),
            Arguments.of(List.of(AuthoritiesConstants.INST_LEADER), true),
            Arguments.of(List.of(AuthoritiesConstants.ADMIN, AuthoritiesConstants.DEPT_DATA_OWNER), true)
        );
    }
}
