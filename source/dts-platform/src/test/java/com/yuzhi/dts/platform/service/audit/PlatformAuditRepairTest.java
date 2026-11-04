package com.yuzhi.dts.platform.service.audit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditActionCatalog;
import com.yuzhi.dts.platform.config.AuditProperties;
import com.yuzhi.dts.platform.repository.audit.PlatformAuditOutboxRepository;
import com.yuzhi.dts.platform.web.filter.AuditLoggingFilter;
import com.yuzhi.dts.platform.security.session.PortalSessionRegistry;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

class PlatformAuditRepairTest {
    private final ObjectMapper mapper = new ObjectMapper();
    @BeforeEach void identity() {
        AuditRequestContext.clear();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("sysadmin", "unused",
            AuthorityUtils.createAuthorityList("ROLE_SYS_ADMIN", "ROLE_EMPLOYEE")));
    }
    @AfterEach void clean() { AuditRequestContext.clear(); SecurityContextHolder.clearContext(); }
    private AuditForwarderService forwarder(PlatformAuditOutboxRepository outbox) {
        var config = new AuditProperties();config.setEnabled(true);config.setTenancyMode(AuditProperties.TenancyMode.SINGLE_TENANT);config.setTenantId("repair-test");
        return new AuditForwarderService(config,outbox,mapper,new AuditTenantResolver(config));
    }
    private AuditLoggingFilter filter(AuditForwarderService forwarder) {
        return new AuditLoggingFilter(new StaticListableBeanFactory(Map.of("audit",forwarder)).getBeanProvider(AuditForwarderService.class),mock(AuditFlowManager.class),false);
    }
    private AuditForwarderService.PendingAuditEvent event(String result,String query) {
        var e=new AuditForwarderService.PendingAuditEvent();e.actor="sysadmin";e.action="查看数据";e.module="sql";e.resourceId="list";e.httpMethod="GET";e.result=result;e.metadata=Map.of("query",query);return e;
    }
    private PlatformAuditOutboxRepository storage() {
        var r=mock(PlatformAuditOutboxRepository.class);when(r.enqueue(any())).thenAnswer(c->UUID.randomUUID());return r;
    }
    @Test void differentQueriesAndFailuresArePreservedButIdenticalSuccessfulReadsAreCoalesced() {
        var r=storage();var f=forwarder(r);
        f.record(event("SUCCESS","page0"));f.record(event("SUCCESS","page1"));f.record(event("SUCCESS","page1"));
        f.record(event("FAILED","page1"));f.record(event("FAILED","page1"));
        verify(r,times(4)).enqueue(any());
    }
    @Test void failedEnqueueDoesNotPoisonTheNextAttempt() {
        var r=storage();when(r.enqueue(any())).thenThrow(new IllegalStateException("injected")).thenReturn(UUID.randomUUID());var f=forwarder(r);
        assertThatThrownBy(()->f.record(event("SUCCESS","page0"))).isInstanceOf(IllegalStateException.class);
        f.record(event("SUCCESS","page0"));f.record(event("SUCCESS","page0"));verify(r,times(2)).enqueue(any());
    }
    @ParameterizedTest @CsvSource({
        "GET,/api/modeling/model-specs,PLATFORM_MODEL_SPEC_LIST,QUERY",
        "GET,/api/modeling/model-specs/00000001-1111-4111-8111-111111111111,PLATFORM_MODEL_SPEC_VIEW,QUERY",
        "GET,/api/modeling/model-specs/00000001-1111-4111-8111-111111111111/revisions/4,PLATFORM_MODEL_SPEC_REVISION_VIEW,QUERY",
        "POST,/api/modeling/model-specs/workbench-summaries,PLATFORM_MODEL_SUMMARY_QUERY,QUERY",
        "GET,/api/sql/saved-queries,PLATFORM_SQL_SAVED_QUERY_LIST,QUERY",
        "GET,/api/etl/dbt/sync/status,PLATFORM_DBT_SYNC_STATUS,QUERY",
        "GET,/api/modeling/plans/plan-id/release-candidates/build-waits,PLATFORM_BUILD_WAIT_LIST,QUERY",
        "POST,/api/modeling/plans/plan-id/release-candidates/candidate-id/publish,PLATFORM_RELEASE_CANDIDATE_PUBLISH,PUBLISH"
    })
    void reviewedRequestsHaveRegisteredSemanticCodes(String method,String uri,String code,String kind) throws Exception {
        var r=storage();var request=new MockHttpServletRequest(method,uri);request.addParameter("password","do-not-store-this");request.addParameter("page","2");
        filter(forwarder(r)).doFilter(request,new MockHttpServletResponse(),(req,res)->{});
        var capture=ArgumentCaptor.forClass(PlatformAuditOutboxRepository.EnqueueCommand.class);verify(r).enqueue(capture.capture());
        var json=mapper.readTree(capture.getValue().bodyJson());assertThat(json.path("buttonCode").asText()).isEqualTo(code);assertThat(json.path("operationType").asText()).isEqualTo(kind);
        assertThat(json.path("actorRoles").toString()).contains("ROLE_SYS_ADMIN","ROLE_EMPLOYEE");assertThat(capture.getValue().bodyJson()).doesNotContain("do-not-store-this");
    }
    @Test void rejectedStructureBuildHasAStableCodeAndPlanTarget() throws Exception {
        var r=storage();var response=new MockHttpServletResponse();
        filter(forwarder(r)).doFilter(new MockHttpServletRequest("POST","/api/modeling/plans/plan-id/release-candidates/structure-builds"),response,
            (req,res)->((jakarta.servlet.http.HttpServletResponse)res).setStatus(403));
        var c=ArgumentCaptor.forClass(PlatformAuditOutboxRepository.EnqueueCommand.class);verify(r).enqueue(c.capture());
        var json=mapper.readTree(c.getValue().bodyJson());
        assertThat(json.path("buttonCode").asText()).isEqualTo("PLATFORM_STRUCTURE_BUILD_START");
        assertThat(json.path("resourceId").asText()).isEqualTo("plan-id");
        assertThat(json.path("operationType").asText()).isEqualTo("EXECUTE");
        assertThat(json.path("result").asText()).isEqualTo("FAILED");
    }
    @Test void exceptionsAreFailedAndPreserveTheOriginalException() {
        var fwd=mock(AuditForwarderService.class);var failure=new jakarta.servlet.ServletException("private details");
        assertThatThrownBy(()->filter(fwd).doFilter(new MockHttpServletRequest("POST","/api/test"),new MockHttpServletResponse(),(req,res)->{throw failure;})).isSameAs(failure);
        var c=ArgumentCaptor.forClass(AuditForwarderService.PendingAuditEvent.class);verify(fwd).record(c.capture());assertThat(c.getValue().result).isEqualTo("FAILED");assertThat(c.getValue().payload.toString()).doesNotContain("private details");
    }
    @Test void businessFailureIsDetectedBeforeCopyingTheResponseBody() throws Exception {
        var fwd=mock(AuditForwarderService.class);var response=new MockHttpServletResponse();
        filter(fwd).doFilter(new MockHttpServletRequest("POST","/api/test"),response,(req,res)->{res.setContentType("application/json");res.getWriter().write("{\"status\":-1,\"message\":\"rejected\"}");});
        var c=ArgumentCaptor.forClass(AuditForwarderService.PendingAuditEvent.class);verify(fwd).record(c.capture());assertThat(c.getValue().result).isEqualTo("FAILED");assertThat(response.getContentAsString()).contains("rejected");
    }
    @Test void earlierSuccessAcknowledgementCannotHideLaterFailure() throws Exception {
        var fwd=mock(AuditForwarderService.class);
        filter(fwd).doFilter(new MockHttpServletRequest("GET","/api/modeling/model-specs"),new MockHttpServletResponse(),(req,res)->{AuditRequestContext.markDomainAudit("SUCCESS");((jakarta.servlet.http.HttpServletResponse)res).setStatus(403);});
        var c=ArgumentCaptor.forClass(AuditForwarderService.PendingAuditEvent.class);verify(fwd).record(c.capture());assertThat(c.getValue().result).isEqualTo("FAILED");
    }
    @Test void finalEnqueueFailureIsVisibleAndDoesNotChangeBusinessResponse() throws Exception {
        var fwd=mock(AuditForwarderService.class);doThrow(new IllegalStateException("private")).when(fwd).record(any());var response=new MockHttpServletResponse();
        filter(fwd).doFilter(new MockHttpServletRequest("POST","/api/test"),response,(req,res)->res.getWriter().write("ok"));
        assertThat(response.getHeader("X-DTS-Audit-Status")).isEqualTo("unavailable");assertThat(response.getContentAsString()).isEqualTo("ok");
    }
    @Test void domainAcknowledgementFollowsTheActualEnqueue() {
        var fwd=mock(AuditForwarderService.class);var svc=new AuditService(new StaticListableBeanFactory(Map.of("audit",fwd)).getBeanProvider(AuditForwarderService.class),mock(AuditActionCatalog.class),mock(PortalSessionRegistry.class),mapper,new OperationTypeNormalizer(),mock(PkiContextEnricher.class));
        doThrow(new IllegalStateException("injected")).when(fwd).record(any());
        assertThatThrownBy(()->svc.recordAs("sysadmin","查看","sql","saved","id","SUCCESS",Map.of(),Map.of())).isInstanceOf(IllegalStateException.class);
        assertThat(AuditRequestContext.wasDomainAudited()).isFalse();doNothing().when(fwd).record(any());
        svc.recordAs("sysadmin","查看","sql","saved","id","SUCCESS",Map.of(),Map.of());assertThat(AuditRequestContext.wasDomainAudited("SUCCESS")).isTrue();
    }
    @Test void sqlWriteAuditsTargetTheSavedQueryInsteadOfItsOwner() {
        var saved=mock(com.yuzhi.dts.platform.service.sql.SavedQueryService.class);var audit=mock(AuditService.class);
        var resource=mock(com.yuzhi.dts.platform.web.rest.sql.SqlWorkbenchResource.class,CALLS_REAL_METHODS);
        org.springframework.test.util.ReflectionTestUtils.setField(resource,"savedQueryService",saved);
        org.springframework.test.util.ReflectionTestUtils.setField(resource,"auditService",audit);
        UUID id=UUID.randomUUID();java.security.Principal principal=()->"sysadmin";
        var response=new com.yuzhi.dts.platform.service.sql.dto.SavedQueryResponse(id,"name",null,"select 1",null,null,"sysadmin",null,null,null);
        when(saved.save(null,principal)).thenReturn(response);when(saved.update(id,null,principal)).thenReturn(response);
        resource.saveQuery(null,principal);resource.updateQuery(id,null,principal);resource.deleteSavedQuery(id,principal);
        for(String code:List.of("CREATE","UPDATE","DELETE")) verify(audit).auditAction(eq("SQL_WORKBENCH_SAVED_QUERY_"+code),eq(com.yuzhi.dts.common.audit.AuditStage.SUCCESS),eq(id.toString()),isNull());
    }
    @Test void identityDenialKeepsTheDirectoryIdWithoutUsingItAsTheLoginName() {
        var audit=mock(AuditService.class);String directoryId=UUID.randomUUID().toString();
        new com.yuzhi.dts.platform.service.modeling.ModelingPermissionAudit(audit).denied(directoryId,"MODELING_IDENTITY_DENIED",null,"IDENTITY_REJECTED");
        verify(audit).recordAs(eq("sysadmin"),eq("MODELING_IDENTITY_DENIED"),anyString(),anyString(),isNull(),eq("FAILED"),
            eq(Map.of("reason","IDENTITY_REJECTED","directoryUserId",directoryId)),eq(Map.of("audience","platform","actionCode","MODELING_IDENTITY_DENIED")));
    }
    @Test void exportAttemptsAreNeverCoalesced() {
        var r=storage();var f=forwarder(r);var first=event("SUCCESS","same");first.action="导出结果";first.operationType="EXPORT";
        f.record(first);f.record(first);verify(r,times(2)).enqueue(any());
    }

    @Test void acknowledgedPendingWorkIsNotMisreportedAsCompletedByHttpFallback() throws Exception {
        var fwd=mock(AuditForwarderService.class);
        filter(fwd).doFilter(new MockHttpServletRequest("POST","/api/test"),new MockHttpServletResponse(),(req,res)->AuditRequestContext.markDomainAudit("PENDING"));
        verifyNoInteractions(fwd);
    }

}
