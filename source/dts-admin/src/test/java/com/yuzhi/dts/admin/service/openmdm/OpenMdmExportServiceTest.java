package com.yuzhi.dts.admin.service.openmdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.domain.PersonImportRecord;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.repository.PersonImportRecordRepository;
import com.yuzhi.dts.admin.security.TriadAccountRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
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
    private AdminKeycloakUserRepository accounts;
    private PersonImportRecordRepository records;
    private OpenMdmExportService service;
    private List<OrganizationNode> depts;

    @BeforeEach
    void setUp() {
        organizations = mock(OrganizationRepository.class);
        accounts = mock(AdminKeycloakUserRepository.class);
        records = mock(PersonImportRecordRepository.class);
        TriadAccountRegistry triad = new TriadAccountRegistry("sysadmin", "authadmin", "auditadmin", "opadmin");
        service = new OpenMdmExportService(organizations, accounts, records, triad, Clock.fixed(NOW, ZoneOffset.UTC));
        depts = sampleDepts();
        when(organizations.findAll(any(Sort.class))).thenReturn(depts);
    }

    @Test
    void deptExportEqualsTheSharedFixture() throws Exception {
        assertThat((JsonNode) mapper.valueToTree(service.exportDepts())).isEqualTo(fixture("depts.json"));
    }

    @Test
    void userExportEqualsTheSharedFixtureAndNeverCarriesIdentityNumbers() throws Exception {
        when(accounts.findAllExcludingUsernames(eq(Set.of("sysadmin", "authadmin", "auditadmin", "opadmin")), any(Pageable.class)))
            .thenReturn(new PageImpl<>(sampleAccounts()));
        when(records.findLatestAppliedMdmRecords()).thenReturn(sampleMdmRecords());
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
        AdminKeycloakUser keycloakDisabled = account("kc-a", "a", "甲", "901201", 1, "GENERAL", CREATED, CHANGED);
        keycloakDisabled.setEnabled(false);
        AdminKeycloakUser mdmDisabled = account("kc-b", "b", "乙", "901201", 0, "GENERAL", CREATED, CHANGED);
        mdmDisabled.setEnabled(true);
        List<OpenMdmUserItem> items = OpenMdmExportService.toUserItems(List.of(keycloakDisabled, mdmDisabled), List.of(), depts);
        assertThat(items).extracting(OpenMdmUserItem::status).containsExactly(1, 0);
    }

    @Test
    void mdmSecurityLevelIsPassedThroughAndOtherValuesBecomeGeneral() {
        AdminKeycloakUser account = account("kc-x", "x", "某人", "901201", 1, "CORE", CREATED, CHANGED);
        assertThat(OpenMdmExportService.mdmLevel("2", account)).isEqualTo("2");
        assertThat(OpenMdmExportService.mdmLevel(" 1 ", account)).isEqualTo("1");
        assertThat(OpenMdmExportService.mdmLevel(0, account)).isEqualTo("0");
        // "3" is not an MDM level: before T02 it became CORE through the snapshot.
        assertThat(OpenMdmExportService.mdmLevel("3", account)).isNull();
        assertThat(OpenMdmExportService.mdmLevel("核心", account)).isNull();
        assertThat(OpenMdmExportService.mdmLevel(null, account)).isEqualTo("2");
        List<OpenMdmUserItem> items = OpenMdmExportService.toUserItems(
            List.of(account),
            List.of(mdmRecord("kc-x", "E9", "5", Map.of("securityLevel", "3"))),
            depts
        );
        assertThat(items).singleElement().extracting(OpenMdmUserItem::securityLevel).isEqualTo("0");
    }

    @Test
    void localPersonsUseTheirAccountAndSkipMdmOnlyFields() {
        AdminKeycloakUser local = account("kc-l", null, "本地", "LOCAL01", 1, "IMPORTANT", LOCAL, LOCAL);
        local.setUsername("xiezm");
        AdminKeycloakUser noCode = account(null, null, "无账号", null, 1, "GENERAL", LOCAL, LOCAL);
        noCode.setUsername(" ");
        List<OpenMdmUserItem> items = OpenMdmExportService.toUserItems(List.of(local, noCode), List.of(), depts);
        assertThat(items).singleElement().satisfies(item -> {
            assertThat(item.userCode()).isEqualTo("xiezm");
            assertThat(item.diepId()).isEmpty();
            assertThat(item.sort()).isEmpty();
            assertThat(item.securityLevel()).isEqualTo("1");
            assertThat(item.orgCode()).isEqualTo("9012");
        });
    }

    @Test
    void unknownDeptFallsBackToAttributeOrgCode() {
        AdminKeycloakUser remote = account("kc-r", "remote", "外部借调", "X99", 1, "GENERAL", LOCAL, LOCAL);
        List<OpenMdmUserItem> items = OpenMdmExportService.toUserItems(
            List.of(remote),
            List.of(mdmRecord("kc-r", null, null, Map.of("orgCode", "8800"))),
            depts
        );
        assertThat(items).singleElement().satisfies(item -> {
            assertThat(item.orgCode()).isEqualTo("8800");
            assertThat(item.diepId()).isEmpty();
        });
    }

    @Test
    void parentCodeKeepsWhatMdmSentEvenWhenTheParentIsMissing() {
        OrganizationNode root = depts.get(0);
        OrganizationNode orphan = dept(20L, "孤立部门", null, "901288", null, null, "1", null, null, LOCAL, LOCAL);
        orphan.setMdmParentCode("9013");
        OrganizationNode top = dept(21L, "顶级", null, "9099", null, root, "1", null, null, LOCAL, LOCAL);
        top.setMdmParentCode("");
        OrganizationNode notYetPushed = dept(22L, "旧部门", null, "901277", null, root, "1", null, null, LOCAL, LOCAL);
        assertThat(OpenMdmExportService.parentCode(orphan)).isEqualTo("9013");
        assertThat(OpenMdmExportService.parentCode(top)).isEmpty();
        assertThat(OpenMdmExportService.parentCode(notYetPushed)).isEqualTo("9012");
    }

    @Test
    void partnerCodesAcceptArraysStringsAndNothing() {
        assertThat(OpenMdmExportService.partnerCodes(List.of("a", " b ", ""))).isEqualTo("a,b");
        assertThat(OpenMdmExportService.partnerCodes("x,y")).isEqualTo("x,y");
        assertThat(OpenMdmExportService.partnerCodes(null)).isEmpty();
        assertThat(OpenMdmExportService.partnerCodes(List.of())).isEmpty();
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

    private static List<AdminKeycloakUser> sampleAccounts() {
        AdminKeycloakUser zhangsan = account("kc-1", "zhangsan", "张三", "901201", 1, "GENERAL", CREATED, CHANGED);
        zhangsan.setEnabled(false); // Keycloak disabled, MDM still enabled → status 1
        AdminKeycloakUser lisi = account("kc-2", "lisi", "李四", "901201", 0, "IMPORTANT", CREATED, Instant.parse("2026-11-03T03:00:00Z"));
        lisi.setEnabled(true); // MDM disabled, Keycloak enabled → status 0
        AdminKeycloakUser wangwu = account("kc-3", "wangwu", "王五", "901201", 1, "GENERAL", CREATED, CHANGED);
        AdminKeycloakUser local = account("kc-4", null, "本地人员", "LOCAL01", 1, "GENERAL", LOCAL, LOCAL);
        local.setUsername("local_user");
        return List.of(zhangsan, lisi, wangwu, local);
    }

    private static List<PersonImportRecord> sampleMdmRecords() {
        PersonImportRecord zhangsan = mdmRecord("kc-1", "9a3E1001", "1", Map.of("partnerCodes", List.of("zhangsan_jz1", "zhangsan_jz2"), "securityLevel", "0"));
        zhangsan.setNationalId(NATIONAL_ID);
        PersonImportRecord lisi = mdmRecord("kc-2", "9a3E1002", "2", Map.of("identityCard", NATIONAL_ID));
        // the snapshot says GENERAL; MDM's own "2" wins.
        PersonImportRecord wangwu = mdmRecord("kc-3", "9a3E1003", "3", Map.of("partnerCodes", "wangwu_jz", "securityLevel", "2"));
        return List.of(zhangsan, lisi, wangwu);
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

    private static AdminKeycloakUser account(
        String keycloakId,
        String personCode,
        String fullName,
        String deptCode,
        int mdmEnabled,
        String level,
        Instant created,
        Instant changed
    ) {
        AdminKeycloakUser user = new AdminKeycloakUser();
        user.setKeycloakId(keycloakId);
        user.setUsername(personCode == null ? null : personCode.toLowerCase());
        user.setPersonCode(personCode);
        user.setFullName(fullName);
        user.setDeptCode(deptCode);
        user.setMdmEnabled(mdmEnabled);
        user.setPersonSecurityLevel(level);
        user.setCreatedDate(created);
        user.setLastModifiedDate(changed);
        return user;
    }

    private static PersonImportRecord mdmRecord(String keycloakId, String externalId, String sort, Map<String, Object> attributes) {
        PersonImportRecord record = new PersonImportRecord();
        record.setKeycloakUserId(keycloakId);
        record.setExternalId(externalId);
        record.setGrade(sort);
        record.setAttributes(new LinkedHashMap<>(attributes));
        return record;
    }

    private JsonNode fixture(String name) throws Exception {
        return mapper.readTree(Files.readString(FIXTURES.resolve(name)));
    }
}
