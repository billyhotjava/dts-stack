package com.yuzhi.dts.dataservice.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * F4/T03 consumer side. The fixtures are shared with the dts-admin provider test
 * (OpenMdmExportContractTest); neither service references the other's classes.
 *
 * <p>GUIDE_* lists are copied from 《DTS主数据接口接入指南》 §4.2 and §5.2. When the guide changes,
 * change these lists in the same commit.</p>
 */
class OpenMdmConsumerContractTest {

    static final Path FIXTURES = Path.of("../dts-common/src/test/resources/contracts/open-mdm/v1");

    /** Guide §4.2, in order. */
    static final List<String> GUIDE_DEPT_FIELDS = List.of(
        "diepId",
        "type",
        "deptName",
        "shortName",
        "deptCode",
        "parentCode",
        "status",
        "sort",
        "orgCode",
        "createTime",
        "changeTime"
    );

    /** Guide §5.2, in order. */
    static final List<String> GUIDE_USER_FIELDS = List.of(
        "diepId",
        "userCode",
        "userName",
        "status",
        "sort",
        "identityCard",
        "securityLevel",
        "orgCode",
        "deptCode",
        "createTime",
        "updateTime",
        "partnerCodes"
    );

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void providerFixtureShapeMatchesGuideWithoutIdentityCard() throws Exception {
        JsonNode depts = mapper.readTree(Files.readAllBytes(FIXTURES.resolve("depts.json")));
        JsonNode users = mapper.readTree(Files.readAllBytes(FIXTURES.resolve("users.json")));
        assertThat(depts.get("version").asText()).isEqualTo("v1");
        for (JsonNode item : depts.get("items")) {
            assertThat(fieldNames(item)).containsExactlyElementsOf(GUIDE_DEPT_FIELDS);
            assertThat(item.get("status").isTextual()).isTrue();
            assertThat(item.get("type").asText()).isEqualTo("部门");
        }
        List<String> internalUserFields = new ArrayList<>(GUIDE_USER_FIELDS);
        internalUserFields.remove("identityCard");
        for (JsonNode item : users.get("items")) {
            assertThat(fieldNames(item)).containsExactlyElementsOf(internalUserFields);
            assertThat(item.get("status").isInt()).isTrue();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void fixturesSyncAndRenderExactlyAsGuide() throws Exception {
        AdminOpenMdmClient client = mock(AdminOpenMdmClient.class);
        MdmSnapshotRepository repository = mock(MdmSnapshotRepository.class);
        when(repository.findState(any())).thenReturn(Optional.empty());
        when(client.fetchDepts()).thenReturn(
            mapper.readValue(
                Files.readAllBytes(FIXTURES.resolve("depts.json")),
                mapper.getTypeFactory().constructParametricType(MdmExportResponse.class, MdmDept.class)
            )
        );
        when(client.fetchUsers()).thenReturn(
            mapper.readValue(
                Files.readAllBytes(FIXTURES.resolve("users.json")),
                mapper.getTypeFactory().constructParametricType(MdmExportResponse.class, MdmUser.class)
            )
        );
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        MdmSnapshotSyncService sync = new MdmSnapshotSyncService(
            client,
            repository,
            new TransactionTemplate(tm),
            mapper,
            new DataserviceProperties(),
            Clock.fixed(Instant.parse("2026-11-16T02:05:00Z"), ZoneOffset.UTC)
        );
        assertThat(sync.syncDepts()).isEqualTo(MdmSnapshotSyncService.Outcome.REPLACED);
        assertThat(sync.syncUsers()).isEqualTo(MdmSnapshotSyncService.Outcome.REPLACED);

        ArgumentCaptor<List<MdmDept>> deptItems = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<List<MdmUser>> userItems = ArgumentCaptor.forClass(List.class);
        verify(repository).replaceDepts(deptItems.capture(), any(), any(), any());
        verify(repository).replaceUsers(userItems.capture(), any(), any(), any());

        JsonNode renderedDept = mapper.valueToTree(deptItems.getValue().get(0));
        assertThat(fieldNames(renderedDept)).containsExactlyElementsOf(GUIDE_DEPT_FIELDS);
        assertThat(renderedDept.get("status").isTextual()).isTrue();

        for (MdmUser user : userItems.getValue()) {
            JsonNode rendered = mapper.valueToTree(MdmUserView.of(user));
            assertThat(fieldNames(rendered)).containsExactlyElementsOf(GUIDE_USER_FIELDS);
            assertThat(rendered.get("identityCard").asText()).isEmpty();
            assertThat(rendered.get("status").isInt()).isTrue();
        }
        assertThat(userItems.getValue()).extracting(MdmUser::partnerCodes).contains("zhangsan_jz1,zhangsan_jz2", "");
    }

    @Test
    void identityCardFromProviderIsDroppedOnParse() throws Exception {
        String leaked = "{\"userCode\":\"u\",\"identityCard\":\"110101199001011234\",\"status\":1}";
        MdmUser user = mapper.readValue(leaked, MdmUser.class);
        assertThat(mapper.writeValueAsString(MdmUserView.of(user))).doesNotContain("110101199001011234");
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        Iterator<String> it = node.fieldNames();
        it.forEachRemaining(names::add);
        return names;
    }
}
