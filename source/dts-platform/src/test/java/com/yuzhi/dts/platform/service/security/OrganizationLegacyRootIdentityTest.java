package com.yuzhi.dts.platform.service.security;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import java.util.List;
import org.junit.jupiter.api.Test;

class OrganizationLegacyRootIdentityTest {
    @Test void uniqueLegacyRootNamesRemainVisibleAfterCodeFallbackChangesToId() {
        var gateway=mock(AdminDirectoryGateway.class);
        var root=node(1151L,"s10",null); when(gateway.fetchOrgTree()).thenReturn(List.of(root));
        var service=new OrganizationVisibilityService(gateway);
        assertThat(service.isRoot("1151")).isTrue(); assertThat(service.isRoot("s10")).isTrue();
    }
    @Test void duplicateNamesCannotGrantRootVisibilityToAnotherDepartment() {
        var gateway=mock(AdminDirectoryGateway.class);
        var root=node(1151L,"s10",null); root.setChildren(List.of(node(1152L,"s10",1151L)));
        when(gateway.fetchOrgTree()).thenReturn(List.of(root));
        var service=new OrganizationVisibilityService(gateway);
        assertThat(service.isRoot("1151")).isTrue(); assertThat(service.isRoot("s10")).isFalse();
        assertThat(service.isRoot("1152")).isFalse();
    }
    private static OrgNode node(Long id,String name,Long parent) {
        var n=new OrgNode();n.setId(id);n.setName(name);n.setDeptCode(id.toString());n.setParentId(parent);return n;
    }
}
