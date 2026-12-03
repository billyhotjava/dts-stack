package com.yuzhi.dts.admin.service.openmdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.service.OrganizationService;
import com.yuzhi.dts.admin.service.OrganizationService.MdmOrgRecord;
import com.yuzhi.dts.admin.service.dto.personnel.PersonnelImportResult;
import com.yuzhi.dts.admin.service.dto.personnel.PersonnelPayload;
import com.yuzhi.dts.admin.service.personnel.PersonnelImportService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestTemplate;

class MdmChangePullSyncServiceTest {

    private static final String BASE_URL = "http://dts-mdm:8089";
    private final OrganizationService organizations = mock(OrganizationService.class);
    private final PersonnelImportService personnel = mock(PersonnelImportService.class);
    private final RestTemplate http = mock(RestTemplate.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final AtomicLong persisted = new AtomicLong();

    @BeforeEach
    void setUp() {
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(jdbc.queryForObject(any(String.class), eq(Long.class))).thenAnswer(invocation -> persisted.get());
        when(jdbc.update(eq("update admin_mdm_change_cursor set last_seq = ? where id = 1"), any(Long.class)))
            .thenAnswer(invocation -> {
                persisted.set(invocation.<Long>getArgument(1));
                return 1;
            });
    }

    @Test
    void disabledScheduleDoesNotReadTheDatabaseOrFeed() {
        service("", false).scheduledPull();
        assertThat(service("", false).pullOnce().enabled()).isFalse();
        verifyNoInteractions(jdbc, http);
    }

    @Test
    void projectsHierarchyAndPersonnelAndReadsCheckpointAfterRestart() throws Exception {
        OrganizationNode root = new OrganizationNode();
        root.setName("院");
        OrganizationNode dept = new OrganizationNode();
        dept.setName("研发部");
        when(organizations.findByDeptCodeIgnoreCase("ROOT")).thenReturn(Optional.of(root));
        when(organizations.findByDeptCodeIgnoreCase("DTS-LAB02")).thenReturn(Optional.of(dept));
        when(organizations.projectMdmAuthorityOrganization(any())).thenReturn(1);
        PersonnelPayload person = new PersonnelPayload(
            "P001", null, "alice", "张三", null, "DTS-LAB02", "研发部", null, null, null, null, null,
            "ACTIVE", null, null, Map.of("mdmEnabled", 1, "status", 1)
        );
        when(personnel.projectMdmAuthorityPerson(12L, person))
            .thenReturn(new PersonnelImportResult(1L, "SUCCESS", 1, 1, 0, 0, false));
        feed(0L, """
            {"items":[
              {"changeSeq":11,"entityType":"DEPT","changeType":"UPSERT",
               "payload":{"deptCode":"DTS-LAB02","deptName":"研发部","parentDeptCode":"ROOT","enabled":true}},
              {"changeSeq":12,"entityType":"PERSON","changeType":"UPSERT",
               "payload":{"personCode":"P001","account":"alice","fullName":"张三","deptCode":"DTS-LAB02","mdmEnabled":1,"status":1}}
            ]}
            """);
        MdmChangePullSyncService first = service(BASE_URL, true);
        assertThat(first.pullOnce().updated()).isEqualTo(2);
        verify(organizations).projectMdmAuthorityOrganization(new MdmOrgRecord("DTS-LAB02", null, "ROOT", "研发部", null, "1", null, null));
        verify(personnel).projectMdmAuthorityPerson(12L, person);
        feed(12L, "{\"items\":[]}");
        assertThat(service(BASE_URL, true).pullOnce().lastSeq()).isEqualTo(12L);
    }

    @Test
    void doesNotAdvanceWhenTheDirectoryOrKeycloakProjectionFails() throws Exception {
        persisted.set(20L);
        feed(20L, """
            {"items":[{"changeSeq":21,"entityType":"PERSON","changeType":"UPSERT",
              "payload":{"personCode":"P002","account":"bob","fullName":"李四","mdmEnabled":1,"status":1}}]}
            """);
        when(personnel.projectMdmAuthorityPerson(eq(21L), any()))
            .thenReturn(new PersonnelImportResult(1L, "FAILED", 1, 0, 1, 0, false));

        assertThatThrownBy(() -> service(BASE_URL, true).pullOnce()).hasMessageContaining("人员及 Keycloak 同步未成功");
        assertThat(persisted.get()).isEqualTo(20L);
    }

    private MdmChangePullSyncService service(String url, boolean enabled) {
        return new MdmChangePullSyncService(organizations, personnel, jdbc, new TransactionTemplate(manager), http, url, "token", enabled);
    }

    private void feed(long checkpoint, String payload) throws Exception {
        when(http.exchange(
            eq(BASE_URL + "/api/internal/open-mdm/v1/changes?afterSeq=" + checkpoint + "&limit=200"),
            eq(HttpMethod.GET), any(HttpEntity.class), eq(JsonNode.class)
        )).thenReturn(ResponseEntity.ok(new ObjectMapper().readTree(payload)));
    }
}
