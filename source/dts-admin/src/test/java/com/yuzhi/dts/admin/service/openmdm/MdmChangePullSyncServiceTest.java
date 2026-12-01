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
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.service.dept.DepartmentAuthorityResolver;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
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
}
