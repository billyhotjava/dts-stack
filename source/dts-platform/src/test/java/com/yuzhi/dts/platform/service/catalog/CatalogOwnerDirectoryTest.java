package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.UserSummary;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class CatalogOwnerDirectoryTest {
    private final AdminDirectoryGateway gateway = mock(AdminDirectoryGateway.class);
    private final CatalogOwnerDirectory directory = new CatalogOwnerDirectory(gateway);

    @BeforeEach void setup() {
        when(gateway.fetchOrgTree()).thenReturn(List.of(department(1152L, null, "信息化"), department(1153L, null, "财务部")));
        when(gateway.resolveUserByPrincipalKey("gaoxin")).thenReturn(Optional.of(new UserSummary("gaoxin-id", "gaoxin", "高馨", "1152", "信息化")));
    }
    @Test void namesAndIdsResolveToTheSameRealOrganization() {
        assertThat(directory.assignment("gaoxin", "信息化")).isEqualTo(new CatalogOwnerDirectory.Assignment("gaoxin", "1152"));
        assertThat(directory.assignment("gaoxin", "1152")).isEqualTo(new CatalogOwnerDirectory.Assignment("gaoxin", "1152"));
    }
    @Test void aUuidCreatorResolvesToUsernameAndItsOwnDepartment() {
        when(gateway.resolveUserByPrincipalKey("gaoxin-id")).thenReturn(Optional.of(new UserSummary("gaoxin-id", "gaoxin", "高馨", "1152", "信息化")));
        assertThat(directory.creator("gaoxin-id")).contains(new CatalogOwnerDirectory.Assignment("gaoxin", "1152"));
    }
    @Test void existingAsciiBusinessCodesArePreserved() {
        when(gateway.fetchOrgTree()).thenReturn(List.of(department(1152L, "IT", "信息化")));
        assertThat(directory.assignment("gaoxin", "1152")).isEqualTo(new CatalogOwnerDirectory.Assignment("gaoxin", "IT"));
    }
    @Test void mismatchedPersonAndDepartmentCannotBeSaved() {
        assertThatThrownBy(() -> directory.assignment("gaoxin", "1153")).isInstanceOf(ResponseStatusException.class).hasMessageContaining("不属于");
    }
    @Test void serviceActorsCannotBeAssignedAsBusinessOwners() {
        assertThatThrownBy(() -> directory.assignment("service:dts-platform-quality", "1152")).isInstanceOf(ResponseStatusException.class);
        assertThat(directory.creator("service:dts-platform-quality")).isEmpty();
        verify(gateway, never()).resolveUserByPrincipalKey("service:dts-platform-quality");
    }
    @Test void duplicateNamesAreAmbiguousEvenWhenCodesDiffer() {
        when(gateway.fetchOrgTree()).thenReturn(List.of(department(1152L,"IT","信息化"),department(1153L,"OPS","信息化")));
        assertThatThrownBy(() -> directory.department("信息化")).isInstanceOf(ResponseStatusException.class).hasMessageContaining("唯一确认");
        assertThat(directory.department("1152")).isEqualTo("IT");
    }
    @Test void unavailableDirectoryDoesNotClearResponsibility() {
        when(gateway.fetchOrgTree()).thenReturn(List.of());
        assertThatThrownBy(() -> directory.assignment("gaoxin", "1152"))
            .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(503));
    }
    @Test void onlyTheActualOwnersDepartmentIsUsedWhenItWasMissing() {
        assertThat(directory.assignment("gaoxin", null)).isEqualTo(new CatalogOwnerDirectory.Assignment("gaoxin", "1152"));
    }
    @Test void unknownCreatorStaysUnassigned() {
        when(gateway.resolveUserByPrincipalKey("unknown")).thenReturn(Optional.empty());
        assertThat(directory.creator("unknown")).isEmpty();
        assertThatThrownBy(() -> directory.assignment("unknown", "1152")).isInstanceOf(ResponseStatusException.class);
    }
    @Test void anExplicitlyClearedOwnerCanRetainAValidDepartment() {
        assertThat(directory.assignment("", "信息化")).isEqualTo(new CatalogOwnerDirectory.Assignment(null, "1152"));
        assertThat(directory.assignment("", "")).isEqualTo(new CatalogOwnerDirectory.Assignment(null, null));
    }
    private static OrgNode department(Long id, String code, String name) {
        OrgNode node = new OrgNode(); node.setId(id); node.setDeptCode(code); node.setName(name); return node;
    }
}
