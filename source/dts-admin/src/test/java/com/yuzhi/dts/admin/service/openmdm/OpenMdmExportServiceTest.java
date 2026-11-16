package com.yuzhi.dts.admin.service.openmdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.domain.PersonProfile;
import com.yuzhi.dts.admin.domain.enumeration.PersonLifecycleStatus;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.repository.PersonProfileRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;

/**
 * Provider side of the open-MDM F1 contract. dts-dataservice parses the same fixture files
 * (OpenMdmConsumerContractTest), so the two services cannot drift apart silently.
 */
class OpenMdmExportServiceTest {

    private static final Path FIXTURES = Path.of("../dts-common/src/test/resources/contracts/open-mdm/v1");
    private static final Instant NOW = Instant.parse("2026-11-16T02:00:00Z");
    private static final Instant CREATED = Instant.parse("2025-11-17T02:00:00Z");
    private static final Instant CHANGED = Instant.parse("2026-11-01T01:30:00Z");
    private static final Instant LOCAL = Instant.parse("2026-11-10T06:20:00Z");
    private static final String NATIONAL_ID = "110101199001011234";

    private final ObjectMapper mapper = new ObjectMapper();
    private OrganizationRepository organizations;
    private PersonProfileRepository persons;
    private AdminKeycloakUserRepository accounts;
    private OpenMdmExportService service;
    private List<OrganizationNode> depts;

    @BeforeEach
    void setUp() {
        organizations = mock(OrganizationRepository.class);
        persons = mock(PersonProfileRepository.class);
        accounts = mock(AdminKeycloakUserRepository.class);
        service = new OpenMdmExportService(organizations, persons, accounts, Clock.fixed(NOW, ZoneOffset.UTC));
        depts = sampleDepts();
        when(organizations.findAll(any(Sort.class))).thenReturn(depts);
    }

    @Test
    void deptExportEqualsTheSharedFixture() throws Exception {
        assertThat((JsonNode) mapper.valueToTree(service.exportDepts())).isEqualTo(fixture("depts.json"));
    }

    @Test
    void userExportEqualsTheSharedFixtureAndNeverCarriesIdentityNumbers() throws Exception {
        when(persons.findAll(any(Sort.class))).thenReturn(samplePersons());
        when(accounts.findAll()).thenReturn(sampleAccounts());
        JsonNode exported = mapper.valueToTree(service.exportUsers());
        assertThat(exported).isEqualTo(fixture("users.json"));
        String text = mapper.writeValueAsString(exported);
        assertThat(text).doesNotContain("identityCard").doesNotContain(NATIONAL_ID).doesNotContain("attributes");
    }

    @Test
    void deptRowsThatCannotBeConvertedAreSkippedNotFatal() {
        List<OrganizationNode> nodes = new ArrayList<>(depts);
        nodes.add(dept(9L, "未知状态", null, "BAD01", "9012", null, "PAUSED", null, null, LOCAL, LOCAL));
        nodes.add(dept(10L, "无编码", null, " ", "9012", null, "1", null, null, LOCAL, LOCAL));
        nodes.add(dept(11L, "重复", null, "901201", "9012", null, "1", null, null, LOCAL, LOCAL));
        List<OpenMdmDeptItem> items = OpenMdmExportService.toDeptItems(nodes);
        assertThat(items).extracting(OpenMdmDeptItem::deptCode).containsExactly("9012", "901201", "901299", "LOCAL01");
        assertThat(items).extracting(OpenMdmDeptItem::type).containsOnly("部门");
    }

    @Test
    void deptStatusDefaultsToEnabled() {
        assertThat(OpenMdmExportService.deptStatus(null)).isEqualTo("1");
        assertThat(OpenMdmExportService.deptStatus(" ")).isEqualTo("1");
        assertThat(OpenMdmExportService.deptStatus("0")).isEqualTo("0");
        assertThat(OpenMdmExportService.deptStatus("inactive")).isEqualTo("0");
        assertThat(OpenMdmExportService.deptStatus("9")).isNull();
    }

    @Test
    void userStatusFollowsMdmStateNotTheKeycloakAccount() {
        AdminKeycloakUser disabledAccount = account("a", 1, "GENERAL");
        disabledAccount.setEnabled(false);
        assertThat(OpenMdmExportService.userStatus(disabledAccount, PersonLifecycleStatus.ACTIVE)).isEqualTo(1);
        AdminKeycloakUser enabledAccount = account("b", 0, "GENERAL");
        enabledAccount.setEnabled(true);
        assertThat(OpenMdmExportService.userStatus(enabledAccount, PersonLifecycleStatus.ACTIVE)).isZero();
        assertThat(OpenMdmExportService.userStatus(null, PersonLifecycleStatus.LEFT)).isZero();
        assertThat(OpenMdmExportService.userStatus(null, null)).isEqualTo(1);
    }

    @Test
    void partnerCodesAcceptArraysStringsAndNothing() {
        assertThat(OpenMdmExportService.partnerCodes(List.of("a", " b ", ""))).isEqualTo("a,b");
        assertThat(OpenMdmExportService.partnerCodes("x,y")).isEqualTo("x,y");
        assertThat(OpenMdmExportService.partnerCodes(null)).isEmpty();
        assertThat(OpenMdmExportService.partnerCodes(List.of())).isEmpty();
    }

    @Test
    void unknownDeptFallsBackToAttributeOrgCodeAndBadLevelsToGeneral() {
        PersonProfile person = person(20L, "remote", null, "外部借调", "X99", null, PersonLifecycleStatus.ACTIVE, LOCAL, LOCAL);
        person.setAttributes(new LinkedHashMap<>(Map.of("orgCode", "8800", "securityLevel", "7x")));
        List<OpenMdmUserItem> items = OpenMdmExportService.toUserItems(List.of(person), List.of(), depts);
        assertThat(items).singleElement().satisfies(item -> {
            assertThat(item.orgCode()).isEqualTo("8800");
            assertThat(item.securityLevel()).isEqualTo("0");
            assertThat(item.diepId()).isEmpty();
        });
    }

    @Test
    void timesAreFormattedInBeijingTime() {
        assertThat(OpenMdmExportService.time(Instant.parse("2026-11-16T16:30:05Z"))).isEqualTo("2026-11-17 00:30:05");
        assertThat(OpenMdmExportService.time(null)).isEmpty();
    }

    // ---------------------------------------------------------------- sample data mirroring the fixtures

    private static List<OrganizationNode> sampleDepts() {
        OrganizationNode root = dept(1L, "示例研究所", "示例所", "9012", null, null, "1", "1", "9012", CREATED, CHANGED);
        root.setRoot(true);
        OrganizationNode one = dept(2L, "示例一部", "一部", "901201", "9012", root, null, "10", "9012", CREATED, CHANGED);
        // parent_code cleared by the tree rebuild: the tree parent is used instead.
        OrganizationNode closed = dept(
            3L,
            "已撤销部门",
            null,
            "901299",
            null,
            root,
            "0",
            "99",
            null,
            CREATED,
            Instant.parse("2026-11-02T00:00:00Z")
        );
        // locally added department without its own org_code inherits the root's.
        OrganizationNode local = dept(4L, "本地补充部门", " ", "LOCAL01", "9012", root, "ACTIVE", null, null, LOCAL, LOCAL);
        return List.of(root, one, closed, local);
    }

    private static List<PersonProfile> samplePersons() {
        PersonProfile zhangsan = person(1L, "zhangsan", "9a3E1001", "张三", "901201", "1", PersonLifecycleStatus.ACTIVE, CREATED, CHANGED);
        zhangsan.setAttributes(new LinkedHashMap<>(Map.of("partnerCodes", List.of("zhangsan_jz1", "zhangsan_jz2"))));
        zhangsan.setNationalId(NATIONAL_ID);
        PersonProfile lisi = person(
            2L,
            "lisi",
            "9a3E1002",
            "李四",
            "901201",
            "2",
            PersonLifecycleStatus.ACTIVE,
            CREATED,
            Instant.parse("2026-11-03T03:00:00Z")
        );
        lisi.setAttributes(new LinkedHashMap<>(Map.of("identityCard", NATIONAL_ID)));
        PersonProfile wangwu = person(3L, "wangwu", "9a3E1003", "王五", "901201", "3", PersonLifecycleStatus.ACTIVE, CREATED, CHANGED);
        wangwu.setAttributes(new LinkedHashMap<>(Map.of("partnerCodes", "wangwu_jz", "securityLevel", "2")));
        PersonProfile local = person(4L, "local_user", null, "本地人员", "LOCAL01", null, PersonLifecycleStatus.ACTIVE, LOCAL, LOCAL);
        return List.of(zhangsan, lisi, wangwu, local);
    }

    private static List<AdminKeycloakUser> sampleAccounts() {
        AdminKeycloakUser zhangsan = account("zhangsan", 1, "GENERAL");
        zhangsan.setEnabled(false); // Keycloak disabled, MDM still enabled → status 1
        AdminKeycloakUser lisi = account("LISI", 0, "IMPORTANT");
        lisi.setEnabled(true); // MDM disabled, Keycloak enabled → status 0
        return List.of(zhangsan, lisi);
    }

    private static OrganizationNode dept(
        Long id,
        String name,
        String shortName,
        String deptCode,
        String parentCode,
        OrganizationNode parent,
        String status,
        String sort,
        String orgCode,
        Instant created,
        Instant changed
    ) {
        OrganizationNode node = new OrganizationNode();
        node.setId(id);
        node.setName(name);
        node.setShortName(shortName);
        node.setDeptCode(deptCode);
        node.setParentCode(parentCode);
        node.setParent(parent);
        node.setStatus(status);
        node.setSortOrder(sort);
        node.setOrgCode(orgCode);
        node.setCreatedDate(created);
        node.setLastModifiedDate(changed);
        return node;
    }

    private static PersonProfile person(
        Long id,
        String code,
        String externalId,
        String name,
        String deptCode,
        String grade,
        PersonLifecycleStatus lifecycle,
        Instant created,
        Instant changed
    ) {
        PersonProfile person = new PersonProfile();
        person.setId(id);
        person.setPersonCode(code);
        person.setExternalId(externalId);
        person.setFullName(name);
        person.setDeptCode(deptCode);
        person.setGrade(grade);
        person.setLifecycleStatus(lifecycle);
        person.setCreatedDate(created);
        person.setLastModifiedDate(changed);
        return person;
    }

    private static AdminKeycloakUser account(String personCode, int mdmEnabled, String level) {
        AdminKeycloakUser user = new AdminKeycloakUser();
        user.setUsername(personCode.toLowerCase());
        user.setPersonCode(personCode);
        user.setMdmEnabled(mdmEnabled);
        user.setPersonSecurityLevel(level);
        return user;
    }

    private JsonNode fixture(String name) throws Exception {
        return mapper.readTree(Files.readString(FIXTURES.resolve(name)));
    }
}
