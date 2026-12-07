package com.yuzhi.dts.admin.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.admin.config.AdminInboundServiceAuthProperties;
import com.yuzhi.dts.admin.domain.AbstractAuditingEntity;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.security.TriadAccountRegistry;
import com.yuzhi.dts.admin.service.openmdm.MasterDataDirectoryService;
import com.yuzhi.dts.admin.service.openmdm.MasterDataDirectoryService.Person;
import com.yuzhi.dts.admin.web.rest.platform.MasterDataDirectoryResource;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.liquibase.change-log=classpath:config/liquibase/master.xml"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({MasterDataDirectoryService.class, TriadAccountRegistry.class})
@Testcontainers
class MasterDataDirectoryPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
    }

    @Autowired private OrganizationRepository organizations;
    @Autowired private AdminKeycloakUserRepository accounts;
    @Autowired private EntityManager entityManager;
    @Autowired private MasterDataDirectoryService directory;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void resolvesLegacyAndCanonicalDepartmentsAndPaginatesTheFilteredDirectory() {
        var legacy = org("历史组织", null, null);
        var department = org("生产部门", "T06-PEOPLE", legacy);
        person("legacy-user", "旧数据", null, legacy.getId().toString(), 1);
        person("person-a", "测试甲", "M%_1", "t06-people", 1);
        person("person-b", "测试乙", "M02", "00" + department.getId(), 0);
        person("sysadmin", "内置账号", "M03", department.getDeptCode(), 1);
        entityManager.clear();

        assertThat(directory.organizations()).anySatisfy(row -> {
            assertThat(row.id()).isEqualTo(department.getId().toString());
            assertThat(row.parentId()).isEqualTo(legacy.getId().toString());
        });
        var firstPage = directory.people("测试", department.getId(), 0, 1);
        assertThat(firstPage.total()).isEqualTo(2);
        assertThat(firstPage.items()).singleElement().satisfies(person -> {
            assertThat(person.personCode()).isEqualTo("M%_1");
            assertThat(person.organizationName()).isEqualTo("生产部门");
        });
        var secondPage = directory.people("测试", department.getId(), 1, 1);
        assertThat(secondPage.total()).isEqualTo(2);
        assertThat(secondPage.items()).singleElement().satisfies(person -> {
            assertThat(person.personCode()).isEqualTo("M02");
            assertThat(person.enabled()).isFalse();
        });
        assertThat(directory.people("%_", null, 0, 10).items()).extracting(Person::personCode).containsExactly("M%_1");
        assertThat(directory.people("", legacy.getId(), 0, 10).items()).singleElement().satisfies(person -> {
            assertThat(person.personCode()).isEqualTo("legacy-user");
            assertThat(person.deptCode()).isNull();
            assertThat(person.organizationName()).isEqualTo("历史组织");
        });
        assertThat(directory.people("M03", null, 0, 10).items()).isEmpty();

        org("编码与旧组织冲突", legacy.getId().toString(), null);
        assertThat(directory.people("", legacy.getId(), 0, 10).total()).isZero();
        assertThat(directory.people("legacy-user", null, 0, 10).items()).singleElement()
            .satisfies(person -> assertThat(person.organizationName()).isNull());
    }

    @Test
    void adminDirectoryRequiresThePlatformCredentialAndOmitsPrivateFields() throws Exception {
        person("directory-user", "人员姓名", "DIRECTORY-01", null, 1);
        var credentials = new AdminInboundServiceAuthProperties();
        String platformToken = "test-platform-secret-" + "x".repeat(32);
        String otherToken = "test-other-secret-" + "x".repeat(32);
        credentials.setTrustedServices(Map.of("dts-platform", platformToken, "dts-dataservice", otherToken));
        var mvc = MockMvcBuilders.standaloneSetup(new MasterDataDirectoryResource(new AdminInboundServiceAuthenticator(credentials), directory)).build();
        String path = "/api/platform/directory/master-data/people";
        mvc.perform(get(path)).andExpect(status().isForbidden());
        mvc.perform(get(path).header("X-DTS-Service", "dts-dataservice").header("X-DTS-Service-Token", otherToken))
            .andExpect(status().isForbidden());
        mvc.perform(get(path).header("X-DTS-Service", "dts-platform").header("X-DTS-Service-Token", platformToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].personCode").value("DIRECTORY-01"))
            .andExpect(jsonPath("$.data.items[0].email").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.data.items[0].identityCard").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.data.items[0].personSecurityLevel").doesNotHaveJsonPath());
    }

    @Test
    void mdmReferenceCheckUsesStableCodesAndRejectsInactiveOrLegacyAliases() throws Exception {
        var department = org("业务部门", "DTS-MDM-REF", null);
        person("active-reference", "在岗人员", "PERSON-REF", department.getDeptCode(), 1);
        person("legacy-reference", "旧标识", null, department.getDeptCode(), 1);
        person("inactive-reference", "已停用人员", "PERSON-INACTIVE", department.getDeptCode(), 0);
        var resolved = directory.resolveReferences(List.of("dts-mdm-ref", department.getId().toString()),
            List.of("person-ref", "legacy-reference", "active-reference", "person-inactive"));
        assertThat(resolved.departmentCodes()).containsExactlyEntriesOf(Map.of("dts-mdm-ref", "DTS-MDM-REF"));
        assertThat(resolved.personCodes()).containsExactlyEntriesOf(Map.of("person-ref", "PERSON-REF"));

        var credentials = new AdminInboundServiceAuthProperties();
        String platformToken = "test-platform-secret-" + "x".repeat(32);
        credentials.setTrustedServices(Map.of("dts-platform", platformToken));
        var mvc = MockMvcBuilders.standaloneSetup(new MasterDataDirectoryResource(new AdminInboundServiceAuthenticator(credentials), directory)).build();
        String path = "/api/platform/directory/master-data/reference-check";
        String body = "{\"departmentCodes\":[\"dts-mdm-ref\"],\"personCodes\":[\"person-ref\",\"legacy-reference\"]}";
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(post(path).header("X-DTS-Service", "dts-platform").header("X-DTS-Service-Token", platformToken)
            .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.departmentCodes['dts-mdm-ref']").value("DTS-MDM-REF"))
            .andExpect(jsonPath("$.data.personCodes['person-ref']").value("PERSON-REF"))
            .andExpect(jsonPath("$.data.personCodes['legacy-reference']").doesNotHaveJsonPath());
    }

    @Test
    void liquibaseRegistersTheTwoMasterDataAuditActions() {
        assertThat(jdbc.queryForList("""
            SELECT action_code FROM audit_action_catalog
            WHERE source_system = 'platform' AND module_key = 'governance.master-data' AND operation_kind = 'QUERY' AND enabled
              AND resource_type in ('directory.organization','directory.user')
            """, String.class)).containsExactlyInAnyOrder("PLATFORM_MASTER_DATA_ORGANIZATIONS", "PLATFORM_MASTER_DATA_PEOPLE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_action_catalog WHERE version = 'platform-mdm-records-20261207'",
            Integer.class)).isEqualTo(22);
    }

    private OrganizationNode org(String name, String code, OrganizationNode parent) {
        var org = new OrganizationNode();
        org.setName(name);
        org.setDeptCode(code);
        org.setParent(parent);
        org.setDataLevel("DATA_INTERNAL");
        return organizations.saveAndFlush(stamp(org));
    }

    private void person(String username, String name, String code, String deptCode, int enabled) {
        var account = new AdminKeycloakUser();
        account.setKeycloakId("kc-" + username);
        account.setUsername(username);
        account.setFullName(name);
        account.setPersonCode(code);
        account.setDeptCode(deptCode);
        account.setMdmEnabled(enabled);
        account.setEmail(username + "@example.invalid");
        account.setPersonSecurityLevel("GENERAL");
        accounts.saveAndFlush(stamp(account));
    }

    private static <T extends AbstractAuditingEntity<?>> T stamp(T entity) {
        entity.setCreatedBy("master-data-test");
        entity.setLastModifiedBy("master-data-test");
        return entity;
    }
}
