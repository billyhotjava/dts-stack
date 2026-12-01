package com.yuzhi.dts.mdm.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.domain.MdmOrganization;
import com.yuzhi.dts.mdm.domain.MdmPerson;
import com.yuzhi.dts.mdm.domain.MdmPersonImportDetail;
import com.yuzhi.dts.mdm.web.OpenMdmDeptItem;
import com.yuzhi.dts.mdm.web.OpenMdmExportResponse;
import com.yuzhi.dts.mdm.web.OpenMdmUserItem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Verifies exact byte-for-byte JSON wire parity with the shared Open-MDM v1 fixtures
 * consumed by dts-dataservice and produced by dts-admin.
 */
class OpenMdmExportContractTest {

    private static final Path FIXTURES = Path.of("../dts-common/src/test/resources/contracts/open-mdm/v1");
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter WIRE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void deptAndUserExportsMatchSharedFixturesByteForByte() throws Exception {
        List<MdmOrganization> orgs = List.of(
            new MdmOrganization(
                1L, "9012", null, "", "示例研究所", "示例所", "9012", "", "部门", "MDM", "MDM", true, "1",
                null, null, null, null, bj("2025-11-17 10:00:00"), bj("2026-11-01 09:30:00")
            ),
            new MdmOrganization(
                2L, "901201", "9012", "9012", "示例一部", "一部", null, "", "部门", "MDM", "MDM", true, "10",
                null, null, null, null, bj("2025-11-17 10:00:00"), bj("2026-11-01 09:30:00")
            ),
            new MdmOrganization(
                3L, "901299", "9012", "9012", "已撤销部门", "", null, "", "部门", "MDM", "LOCAL", false, "99",
                null, null, null, null, bj("2025-11-17 10:00:00"), bj("2026-11-02 08:00:00")
            ),
            new MdmOrganization(
                4L, "LOCAL01", "9012", null, "本地补充部门", "", null, "", "部门", "LOCAL", "LOCAL", true, "",
                null, null, null, null, bj("2026-11-10 14:20:00"), bj("2026-11-10 14:20:00")
            )
        );

        List<MdmPerson> persons = List.of(
            new MdmPerson(
                1L, "zhangsan", "zhangsan", "张三", "901201", null, "9a3E1001", null, "1", null, null,
                "GENERAL", "0", null, "MDM", "MDM", 1, 1, bj("2025-11-17 10:00:00"), bj("2026-11-01 09:30:00")
            ),
            new MdmPerson(
                2L, "lisi", "lisi", "李四", "901201", null, "9a3E1002", null, "2", null, null,
                "IMPORTANT", "1", "", "MDM", "LOCAL", 0, 0, bj("2025-11-17 10:00:00"), bj("2026-11-03 11:00:00")
            ),
            new MdmPerson(
                3L, "wangwu", "wangwu", "王五", "901201", null, "9a3E1003", null, "3", null, null,
                "CORE", "2", "wangwu_jz", "MDM", "MDM", 1, 1, bj("2025-11-17 10:00:00"), bj("2026-11-01 09:30:00")
            ),
            new MdmPerson(
                4L, "local_user", "local_user", "本地人员", "LOCAL01", null, "", null, "", null, null,
                "GENERAL", null, "", "LOCAL", "LOCAL", 1, 1, bj("2026-11-10 14:20:00"), bj("2026-11-10 14:20:00")
            )
        );

        // Even if raw MDM import detail carries identityCard, it must never appear on the Open-MDM wire!
        List<MdmPersonImportDetail> details = List.of(
            new MdmPersonImportDetail(
                1L,
                "b1",
                "zhangsan",
                "9a3E1001",
                "901201",
                "1",
                "0",
                null,
                "MDM",
                Map.of("identityCard", "110101199001011234"),
                Map.of("partnerCodes", List.of("zhangsan_jz1", "zhangsan_jz2"), "identityCard", "110101199001011234"),
                bj("2026-11-01 09:30:00")
            )
        );

        List<OpenMdmDeptItem> deptItems = OpenMdmExportService.toDeptItems(orgs);
        List<OpenMdmUserItem> userItems = OpenMdmExportService.toUserItems(persons, details, orgs);

        OpenMdmExportResponse<OpenMdmDeptItem> deptEnvelope = new OpenMdmExportResponse<>(
            "v1",
            "2026-11-16 10:00:00",
            deptItems.size(),
            deptItems
        );
        OpenMdmExportResponse<OpenMdmUserItem> userEnvelope = new OpenMdmExportResponse<>(
            "v1",
            "2026-11-16 10:00:00",
            userItems.size(),
            userItems
        );

        JsonNode expectedDepts = mapper.readTree(Files.readAllBytes(FIXTURES.resolve("depts.json")));
        JsonNode actualDepts = mapper.readTree(mapper.writeValueAsBytes(deptEnvelope));
        assertThat(actualDepts).isEqualTo(expectedDepts);
        assertThat(fieldNames(actualDepts)).containsExactlyElementsOf(fieldNames(expectedDepts));
        assertThat(fieldNames(actualDepts.get("items").get(0))).containsExactlyElementsOf(fieldNames(expectedDepts.get("items").get(0)));

        JsonNode expectedUsers = mapper.readTree(Files.readAllBytes(FIXTURES.resolve("users.json")));
        String actualUsersJson = mapper.writeValueAsString(userEnvelope);
        JsonNode actualUsers = mapper.readTree(actualUsersJson);
        assertThat(actualUsers).isEqualTo(expectedUsers);
        assertThat(fieldNames(actualUsers)).containsExactlyElementsOf(fieldNames(expectedUsers));
        assertThat(fieldNames(actualUsers.get("items").get(0))).containsExactlyElementsOf(fieldNames(expectedUsers.get("items").get(0)));
        assertThat(actualUsersJson).doesNotContain("identityCard").doesNotContain("110101199001011234");
    }

    private static Instant bj(String text) {
        return LocalDateTime.parse(text, WIRE_TIME).atZone(BEIJING).toInstant();
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        Iterator<String> it = node.fieldNames();
        it.forEachRemaining(names::add);
        return names;
    }
}
