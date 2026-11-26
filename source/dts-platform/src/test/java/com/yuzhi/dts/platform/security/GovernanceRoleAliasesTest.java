package com.yuzhi.dts.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.web.rest.KeycloakAuthResource;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

class GovernanceRoleAliasesTest {

    @Test
    void everyAliasMatchesTheRoleMappedAtLogin() {
        // 登录映射在 KeycloakAuthResource 中；两处不一致会让别名账号被误判降权。
        KeycloakAuthResource login = new ObjenesisStd().newInstance(KeycloakAuthResource.class);
        for (String alias : GovernanceRoleAliases.knownAliases()) {
            List<String> mapped = ReflectionTestUtils.invokeMethod(login, "mapRoles", List.of(alias.toLowerCase()));
            assertThat(mapped).as(alias).contains(GovernanceRoleAliases.canonical(alias), "ROLE_" + alias);
        }
    }

    @Test
    void addsCanonicalRoleAndKeepsOriginal() {
        assertThat(GovernanceRoleAliases.withCanonicalRoles(List.of("ROLE_DEPARTMENT_LEADER", "ROLE_PLANNING_READER")))
            .containsExactly("ROLE_DEPARTMENT_LEADER", "ROLE_PLANNING_READER", "ROLE_DEPT_LEADER");
        assertThat(GovernanceRoleAliases.canonical("ROLE_PLANNING_READER")).isNull();
    }
}
