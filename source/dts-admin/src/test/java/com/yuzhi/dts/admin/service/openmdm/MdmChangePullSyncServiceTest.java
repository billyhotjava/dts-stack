package com.yuzhi.dts.admin.service.openmdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.service.dept.DepartmentAuthorityResolver;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.client.RestTemplate;

class MdmChangePullSyncServiceTest {

    @Test
    void inactiveByDefaultWhenMdmBaseUrlBlank() {
        AdminKeycloakUserRepository repo = mock(AdminKeycloakUserRepository.class);
        DepartmentAuthorityResolver resolver = mock(DepartmentAuthorityResolver.class);
        RestTemplate rest = mock(RestTemplate.class);
        MdmChangePullSyncService service = new MdmChangePullSyncService(repo, resolver, new ObjectMapper(), rest, "", "");

        assertThat(service.isEnabled()).isFalse();
        MdmChangePullSyncService.PullSummary summary = service.pullOnce(100);
        assertThat(summary.enabled()).isFalse();
        assertThat(summary.processed()).isZero();
        verify(rest, never()).exchange(any(String.class), any(HttpMethod.class), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void pullsMonotonicChangeSeqAndUpdatesLocalUserSnapshot() {
        AdminKeycloakUserRepository repo = mock(AdminKeycloakUserRepository.class);
        DepartmentAuthorityResolver resolver = mock(DepartmentAuthorityResolver.class);
        RestTemplate rest = mock(RestTemplate.class);

        AdminKeycloakUser user = new AdminKeycloakUser();
        user.setUsername("alice");
        user.setDeptCode("D01");
        user.setMdmEnabled(1);
        when(repo.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(user));
        when(resolver.resolve("D02", false))
            .thenReturn(
                new DepartmentAuthorityResolver.ResolutionResult(
                    DepartmentAuthorityResolver.ResolutionStatus.RESOLVED_BY_CODE,
                    null,
                    "D02",
                    null,
                    null
                )
            );

        String body = """
            {
              "data": {
                "items": [
                  {
                    "changeSeq": 12,
                    "entityType": "PERSON",
                    "payloadJson": "{\\"account\\":\\"alice\\",\\"deptCode\\":\\"D02\\",\\"mdmEnabled\\":0}"
                  }
                ]
              }
            }
            """;
        when(rest.exchange(eq("http://dts-mdm:8089/api/internal/open-mdm/v1/changes?afterSeq=0&limit=50"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
            .thenReturn(ResponseEntity.ok(body));

        MdmChangePullSyncService service = new MdmChangePullSyncService(repo, resolver, new ObjectMapper(), rest, "http://dts-mdm:8089", "tok");
        MdmChangePullSyncService.PullSummary summary = service.pullOnce(50);

        assertThat(summary.enabled()).isTrue();
        assertThat(summary.lastSeq()).isEqualTo(12L);
        assertThat(summary.updated()).isEqualTo(1);
        assertThat(user.getDeptCode()).isEqualTo("D02");
        assertThat(user.getMdmEnabled()).isZero();
        verify(repo).save(user);
    }

    @Test
    void springContextInstantiatesServiceInDefaultAndEnabledModes() {
        for (String baseUrl : java.util.List.of("", "http://dts-mdm:8089")) {
            try (
                var ctx = new org.springframework.context.annotation.AnnotationConfigApplicationContext()
            ) {
                ctx.getEnvironment().getPropertySources().addFirst(
                    new org.springframework.core.env.MapPropertySource(
                        "test",
                        java.util.Map.of("dts.mdm.base-url", baseUrl, "dts.mdm.service-token", "tok")
                    )
                );
                ctx.registerBean(AdminKeycloakUserRepository.class, () -> mock(AdminKeycloakUserRepository.class));
                ctx.registerBean(DepartmentAuthorityResolver.class, () -> mock(DepartmentAuthorityResolver.class));
                ctx.registerBean(ObjectMapper.class, () -> new ObjectMapper());
                ctx.register(MdmChangePullSyncService.class);
                ctx.refresh();

                MdmChangePullSyncService bean = ctx.getBean(MdmChangePullSyncService.class);
                assertThat(bean.isEnabled()).isEqualTo(!baseUrl.isEmpty());
                assertThat(bean.isScheduledSyncEnabled()).isFalse();
            }
        }
    }

    @Test
    void parsesRealDtsMdmObjectPayloadForBothDeptAndPersonChanges() {
        AdminKeycloakUserRepository userRepo = mock(AdminKeycloakUserRepository.class);
        OrganizationRepository orgRepo = mock(OrganizationRepository.class);
        DepartmentAuthorityResolver resolver = mock(DepartmentAuthorityResolver.class);
        RestTemplate rest = mock(RestTemplate.class);

        OrganizationNode dept = new OrganizationNode();
        dept.setId(20L);
        dept.setDeptCode("D02");
        dept.setName("旧财务部");
        dept.setStatus("1");
        when(orgRepo.findFirstByDeptCodeIgnoreCase("D02")).thenReturn(Optional.of(dept));

        AdminKeycloakUser user = new AdminKeycloakUser();
        user.setUsername("alice");
        user.setDeptCode("D01");
        user.setMdmEnabled(1);
        when(userRepo.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(user));
        when(resolver.resolve("D02", false))
            .thenReturn(
                new DepartmentAuthorityResolver.ResolutionResult(
                    DepartmentAuthorityResolver.ResolutionStatus.RESOLVED_BY_CODE,
                    dept,
                    "D02",
                    null,
                    null
                )
            );

        // Exact wire shape emitted by dts-mdm OpenMdmChangesResponse (top-level items + JSON object payload)
        String body = """
            {
              "version": "v1",
              "afterSeq": 0,
              "nextSeq": 22,
              "latestSeq": 22,
              "hasMore": false,
              "count": 2,
              "items": [
                {
                  "changeSeq": 21,
                  "entityType": "DEPT",
                  "entityCode": "D02",
                  "changeType": "UPSERT",
                  "payload": {
                    "deptCode": "D02",
                    "deptName": "新财务部",
                    "parentDeptCode": "ROOT",
                    "orgCode": "9012",
                    "enabled": true
                  },
                  "changedAt": "2026-12-02 10:00:00"
                },
                {
                  "changeSeq": 22,
                  "entityType": "PERSON",
                  "entityCode": "P001",
                  "changeType": "UPSERT",
                  "payload": {
                    "personCode": "P001",
                    "account": "alice",
                    "deptCode": "D02",
                    "mdmEnabled": 0
                  },
                  "changedAt": "2026-12-02 10:00:01"
                }
              ]
            }
            """;
        when(rest.exchange(eq("http://dts-mdm:8089/api/internal/open-mdm/v1/changes?afterSeq=0&limit=200"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
            .thenReturn(ResponseEntity.ok(body));

        MdmChangePullSyncService service = new MdmChangePullSyncService(
            userRepo, resolver, new ObjectMapper(), rest, "http://dts-mdm:8089", "tok", true, orgRepo
        );
        MdmChangePullSyncService.PullSummary summary = service.pullOnce();

        assertThat(summary.lastSeq()).isEqualTo(22L);
        assertThat(service.getLastSyncedSeq()).isEqualTo(22L);
        assertThat(summary.processed()).isEqualTo(2);
        assertThat(summary.updated()).isEqualTo(2);
        assertThat(dept.getName()).isEqualTo("新财务部");
        assertThat(dept.getParentCode()).isEqualTo("ROOT");
        assertThat(user.getDeptCode()).isEqualTo("D02");
        assertThat(user.getDeptName()).isEqualTo("新财务部");
        assertThat(user.getMdmEnabled()).isZero();
        verify(orgRepo).save(dept);
        verify(userRepo).save(user);
    }

    @Test
    void doesNotAdvanceCursorWhenEntryPayloadMalformedOrPersistenceFails() {
        AdminKeycloakUserRepository userRepo = mock(AdminKeycloakUserRepository.class);
        DepartmentAuthorityResolver resolver = mock(DepartmentAuthorityResolver.class);
        RestTemplate rest = mock(RestTemplate.class);

        // Case 1: Malformed payload in second item -> cursor MUST stay at 0
        String malformedBody = """
            {
              "items": [
                {
                  "changeSeq": 10,
                  "entityType": "PERSON",
                  "payload": {"account": "ghost", "deptCode": "D01"}
                },
                {
                  "changeSeq": 11,
                  "entityType": "PERSON",
                  "payloadJson": "{not-valid-json"
                }
              ]
            }
            """;
        when(userRepo.findByUsernameIgnoreCase("ghost")).thenReturn(Optional.empty());
        when(rest.exchange(eq("http://dts-mdm:8089/api/internal/open-mdm/v1/changes?afterSeq=0&limit=50"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
            .thenReturn(ResponseEntity.ok(malformedBody));

        MdmChangePullSyncService service = new MdmChangePullSyncService(userRepo, resolver, new ObjectMapper(), rest, "http://dts-mdm:8089", "tok");
        MdmChangePullSyncService.PullSummary badParse = service.pullOnce(50);
        assertThat(badParse.lastSeq()).isZero();
        assertThat(service.getLastSyncedSeq()).isZero();

        // Case 2: Persistence throws on second item -> cursor MUST stay at 0 (never skip failed item!)
        AdminKeycloakUser u1 = new AdminKeycloakUser();
        u1.setUsername("alice");
        u1.setDeptCode("D01");
        u1.setMdmEnabled(1);
        AdminKeycloakUser u2 = new AdminKeycloakUser();
        u2.setUsername("bob");
        u2.setDeptCode("D01");
        u2.setMdmEnabled(1);
        when(userRepo.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(u1));
        when(userRepo.findByUsernameIgnoreCase("bob")).thenReturn(Optional.of(u2));
        when(resolver.resolve("D02", false))
            .thenReturn(new DepartmentAuthorityResolver.ResolutionResult(
                DepartmentAuthorityResolver.ResolutionStatus.RESOLVED_BY_CODE, null, "D02", null, null
            ));
        when(userRepo.save(u1)).thenReturn(u1);
        when(userRepo.save(u2)).thenThrow(new DataAccessResourceFailureException("db_timeout"));

        String failingWriteBody = """
            {
              "items": [
                {"changeSeq": 10, "entityType": "PERSON", "payload": {"account": "alice", "deptCode": "D02"}},
                {"changeSeq": 11, "entityType": "PERSON", "payload": {"account": "bob", "deptCode": "D02"}}
              ]
            }
            """;
        when(rest.exchange(eq("http://dts-mdm:8089/api/internal/open-mdm/v1/changes?afterSeq=0&limit=50"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
            .thenReturn(ResponseEntity.ok(failingWriteBody));

        MdmChangePullSyncService.PullSummary failedPersist = service.pullOnce(50);
        assertThat(failedPersist.lastSeq()).isZero();
        assertThat(service.getLastSyncedSeq()).isZero();
    }

    @Test
    void scheduledPollRequiresBothSyncEnabledAndBaseUrlAndHasScheduledAnnotation() throws Exception {
        Scheduled scheduled = MdmChangePullSyncService.class.getMethod("scheduledPull").getAnnotation(Scheduled.class);
        assertThat(scheduled).isNotNull();
        assertThat(scheduled.fixedDelayString()).isEqualTo("${dts.mdm.sync-interval-ms:30000}");

        AdminKeycloakUserRepository repo = mock(AdminKeycloakUserRepository.class);
        DepartmentAuthorityResolver resolver = mock(DepartmentAuthorityResolver.class);
        RestTemplate rest = mock(RestTemplate.class);

        // sync-enabled=false even with base-url set -> scheduledPull is a no-op
        MdmChangePullSyncService disabledSchedule = new MdmChangePullSyncService(
            repo, resolver, new ObjectMapper(), rest, "http://dts-mdm:8089", "tok", false, null
        );
        disabledSchedule.scheduledPull();
        verify(rest, never()).exchange(any(String.class), any(HttpMethod.class), any(HttpEntity.class), eq(String.class));

        // sync-enabled=true AND base-url set -> scheduledPull invokes pullOnce()
        when(rest.exchange(eq("http://dts-mdm:8089/api/internal/open-mdm/v1/changes?afterSeq=0&limit=200"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
            .thenReturn(ResponseEntity.ok("{\"items\":[]}"));
        MdmChangePullSyncService enabledSchedule = new MdmChangePullSyncService(
            repo, resolver, new ObjectMapper(), rest, "http://dts-mdm:8089", "tok", true, null
        );
        enabledSchedule.scheduledPull();
        verify(rest).exchange(eq("http://dts-mdm:8089/api/internal/open-mdm/v1/changes?afterSeq=0&limit=200"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class));
    }
}
