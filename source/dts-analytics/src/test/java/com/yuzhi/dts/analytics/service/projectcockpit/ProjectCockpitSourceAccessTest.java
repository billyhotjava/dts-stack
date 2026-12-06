package com.yuzhi.dts.analytics.service.projectcockpit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.service.AnalyticsClassificationClient;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.JdbcDetailsResolver;
import com.yuzhi.dts.analytics.service.PlatformPermissionClient;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class ProjectCockpitSourceAccessTest {
    private final UUID sourceId = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private ProjectCockpitWarehouseProperties properties;
    private JdbcDetailsResolver jdbc;
    private AnalyticsClassificationClient classifications;
    private PlatformPermissionClient permissions;
    private AnalyticsSessionService sessions;
    private MockHttpServletRequest request;
    private AnalyticsUser actor;
    private ProjectCockpitSourceAccess access;
    private List<AnalyticsClassificationClient.SubjectRef> subjects;

    @BeforeEach
    void setUp() {
        properties = new ProjectCockpitWarehouseProperties();
        properties.setPlatformSourceId(sourceId);
        properties.setUrl("jdbc:postgresql://warehouse/biadmin");
        properties.setUsername("warehouse_reader");
        jdbc = mock(JdbcDetailsResolver.class);
        classifications = mock(AnalyticsClassificationClient.class);
        permissions = mock(PlatformPermissionClient.class);
        sessions = mock(AnalyticsSessionService.class);
        request = new MockHttpServletRequest();
        request.addHeader("X-DTS-Dept-Code", "INFO");
        request.addHeader("X-DTS-Roles", "ROLE_INST_DATA_OWNER");
        request.addHeader("X-DTS-Personnel-Level", "CONFIDENTIAL");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        actor = new AnalyticsUser();
        actor.setId(9L);
        actor.setEmail("xiezm");
        actor.setActive(true);
        when(sessions.resolveUser(request)).thenReturn(Optional.of(actor));
        when(jdbc.resolve(eq("postgres"), any())).thenReturn(
            new JdbcDetailsResolver.JdbcDetails(properties.getUrl(), properties.getUsername(), null));
        subjects = List.of(
            new AnalyticsClassificationClient.SubjectRef("ASSET", "source:" + sourceId + "/schema:public/table:ods_project_subject_domain_v2"),
            new AnalyticsClassificationClient.SubjectRef("ASSET", "source:" + sourceId + "/schema:public/table:biz_dwd_project_node_v2"));
        when(classifications.resolveSqlSources(anyList())).thenReturn(subjects);
        classification("SECRET");
        when(permissions.sourceReadPolicy(anyString(), anyString(), anyString(), any(), anyString(), anyString(), anyBoolean()))
            .thenAnswer(inv -> permissions.sourceReadPolicy(
                inv.getArgument(0),
                inv.getArgument(1),
                inv.getArgument(2),
                inv.getArgument(3),
                inv.getArgument(4),
                inv.getArgument(5)
            ));
        when(permissions.sourceReadPolicy(anyString(), anyString(), anyString(), any(), anyString(), anyString()))
            .thenReturn(new PlatformPermissionClient.SourcePolicy(true, List.of(), List.of(), "READY"));
        access = new ProjectCockpitSourceAccess(properties, jdbc, classifications, permissions, sessions);
    }

    @AfterEach
    void clearRequest() { RequestContextHolder.resetRequestAttributes(); }

    @Test
    void requiresAnExplicitPlatformSourceIdentity() {
        properties.setPlatformSourceId(null);
        assertThat(access.authorize().status()).isEqualTo("SOURCE_BINDING_REQUIRED");
        verifyNoInteractions(jdbc, classifications, permissions);
    }

    @Test
    void requiresAnAuthenticatedWebRequest() {
        RequestContextHolder.resetRequestAttributes();
        assertThat(access.authorize().status()).isEqualTo("AUTH_REQUIRED");
        verifyNoInteractions(jdbc, classifications, permissions);
    }

    @Test
    void rejectsMissingSessionUsers() {
        when(sessions.resolveUser(request)).thenReturn(Optional.empty());
        assertThat(access.authorize().allowed()).isFalse();
        verifyNoInteractions(jdbc, classifications, permissions);
    }

    @Test
    void rejectsDisabledSessionUsers() {
        actor.setActive(false);
        assertThat(access.authorize().allowed()).isFalse();
    }

    @Test
    void allowsAuthorizedSourceWhenCallerClearanceHeaderIsOptional() {
        request.removeHeader("X-DTS-Personnel-Level");
        assertThat(access.authorize().allowed()).isTrue();
    }

    @Test
    void doesNotAuthorizeOneSourceThenReadADifferentJdbcConnection() {
        when(jdbc.resolve(eq("postgres"), any())).thenReturn(
            new JdbcDetailsResolver.JdbcDetails("jdbc:postgresql://other/private", properties.getUsername(), null));
        assertThat(access.authorize().status()).isEqualTo("SOURCE_BINDING_MISMATCH");
        verifyNoInteractions(classifications, permissions);
    }

    @Test
    void alsoRequiresTheRegisteredDatabaseUserToMatch() {
        when(jdbc.resolve(eq("postgres"), any())).thenReturn(
            new JdbcDetailsResolver.JdbcDetails(properties.getUrl(), "different_reader", null));
        assertThat(access.authorize().status()).isEqualTo("SOURCE_BINDING_MISMATCH");
    }

    @Test
    void doesNotTreatAnUnresolvedSqlSourceAsPublic() {
        when(classifications.resolveSqlSources(anyList())).thenReturn(List.of());
        assertThat(access.authorize().status()).isEqualTo("SOURCE_NOT_RESOLVED");
        verifyNoInteractions(permissions);
    }

    @Test
    void optionalClassificationDoesNotBlockAuthorizedDepartmentOrLeaderReads() {
        classification("CONFIDENTIAL");
        request.removeHeader("X-DTS-Personnel-Level");
        request.addHeader("X-DTS-Personnel-Level", "SECRET");
        assertThat(access.authorize().allowed()).isTrue();
    }

    @Test
    void unratedSourceClassificationDoesNotBlockAuthorizedReads() {
        classification(null);
        assertThat(access.authorize().allowed()).isTrue();
    }

    @Test
    void aPlatformOutageDoesNotFallBackToDirectJdbc() {
        when(classifications.resolveSqlSources(anyList())).thenThrow(
            new AnalyticsClassificationClient.ClassificationContractException("not available"));
        assertThat(access.authorize().status()).isEqualTo("AUTHORIZATION_UNAVAILABLE");
    }

    @Test
    void aDepartmentOrExplicitGrantDenialStopsBeforeRead() {
        when(permissions.sourceReadPolicy(anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(new PlatformPermissionClient.SourcePolicy(false, List.of(), List.of(), "DENIED"));
        assertThat(access.authorize().status()).isEqualTo("PERMISSION_DENIED");
    }

    @Test
    void permissionProviderOutagesFailClosed() {
        when(permissions.sourceReadPolicy(anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(new PlatformPermissionClient.SourcePolicy(false, List.of(), List.of(), "UNAVAILABLE"));
        assertThat(access.authorize().status()).isEqualTo("AUTHORIZATION_UNAVAILABLE");
    }

    @Test
    void rowPoliciesCannotBeSilentlyBypassedByTheLegacyCockpit() {
        when(permissions.sourceReadPolicy(anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(new PlatformPermissionClient.SourcePolicy(true, List.of("dept = 'INFO'"), List.of(), "READY"));
        assertThat(access.authorize().status()).isEqualTo("RESTRICTED_SOURCE");
    }

    @Test
    void columnMaskingCannotBeSilentlyBypassedByTheLegacyCockpit() {
        when(permissions.sourceReadPolicy(anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(new PlatformPermissionClient.SourcePolicy(true, List.of(), List.of("owner"), "READY"));
        assertThat(access.authorize().status()).isEqualTo("RESTRICTED_SOURCE");
    }

    @Test
    void registeredClassifiedAndAuthorizedSourcesAreAllowed() {
        assertThat(access.authorize().allowed()).isTrue();
        for (var subject : subjects) {
            verify(permissions).sourceReadPolicy("xiezm", "ROLE_INST_DATA_OWNER", "INFO", "CONFIDENTIAL",
                subject.subjectKey(), "SECRET", true);
        }
    }

    @Test
    void malformedSqlSourceSubjectsAreRejectedBeforePermissions() {
        when(classifications.resolveSqlSources(anyList())).thenReturn(java.util.Arrays.asList(null, subjects.getFirst()));
        assertThat(access.authorize().status()).isEqualTo("SOURCE_NOT_RESOLVED");
        verifyNoInteractions(permissions);
    }

    @Test
    void nonAssetSourceSubjectsCannotBecomeAReadAuthorization() {
        when(classifications.resolveSqlSources(anyList())).thenReturn(List.of(
            new AnalyticsClassificationClient.SubjectRef("COLUMN", "column:key"), subjects.getFirst()));
        assertThat(access.authorize().status()).isEqualTo("SOURCE_NOT_RESOLVED");
    }

    @Test
    void classificationBlockersDoNotBlockAuthorizedSourceReads() {
        when(classifications.derive(eq("DATA_PRODUCT"), anyString(), isNull(), anyList(), anyString()))
            .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                "DATA_PRODUCT", "project-cockpit:" + sourceId, "SECRET", "snapshot", 1L,
                List.of(), null, List.of("SOURCE_PENDING")));
        assertThat(access.authorize().allowed()).isTrue();
    }

    @Test
    void missingStableActorIdCannotReadData() {
        actor.setId(null);
        assertThat(access.authorize().status()).isEqualTo("AUTH_REQUIRED");
        verifyNoInteractions(jdbc, classifications, permissions);
    }

    @Test
    void missingCanonicalAccountCannotBecomeASystemRead() {
        actor.setEmail(null);
        assertThat(access.authorize().status()).isEqualTo("AUTH_REQUIRED");
        verifyNoInteractions(jdbc, classifications, permissions);
    }

    @Test
    void missingClassificationContractExceptionFallsBackToAuthorizedRead() {
        when(classifications.derive(eq("DATA_PRODUCT"), anyString(), isNull(), anyList(), anyString()))
            .thenThrow(contractFailure("CONSUMER_CLASSIFICATION_SOURCE_MISSING"));
        assertThat(access.authorize().allowed()).isTrue();
    }

    @Test
    void actualSqlSourceRejectionsAreNotReportedAsProviderOutages() {
        when(classifications.resolveSqlSources(anyList()))
            .thenThrow(contractFailure("CONSUMER_SQL_SOURCE_INVALID"));
        assertThat(access.authorize().status()).isEqualTo("SOURCE_NOT_RESOLVED");
    }

    @Test
    void runtimeSourceIdentityFailuresStillFailClosed() {
        when(jdbc.resolve(eq("postgres"), any())).thenThrow(new IllegalStateException("fixture source unavailable"));
        assertThat(access.authorize().status()).isEqualTo("AUTHORIZATION_UNAVAILABLE");
        verifyNoInteractions(classifications, permissions);
    }

    private AnalyticsClassificationClient.ClassificationContractException contractFailure(String code) {
        var response = org.springframework.web.client.HttpClientErrorException.create(
            org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "fixture",
            org.springframework.http.HttpHeaders.EMPTY,
            ("{\"code\":\"" + code + "\",\"message\":\"fixture source failure\"}")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.UTF_8);
        return new AnalyticsClassificationClient.ClassificationContractException("fixture", response);
    }

    private void classification(String level) {
        when(classifications.derive(eq("DATA_PRODUCT"), anyString(), isNull(), anyList(), anyString()))
            .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                "DATA_PRODUCT", "project-cockpit:" + sourceId, level, "snapshot", 1L, List.of(), null, List.of()));
    }
}
