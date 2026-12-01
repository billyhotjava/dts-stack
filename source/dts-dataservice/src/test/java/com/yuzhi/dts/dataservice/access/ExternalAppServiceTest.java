package com.yuzhi.dts.dataservice.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.dataservice.access.AccessModels.AppToken;
import com.yuzhi.dts.dataservice.access.AccessModels.ExternalApp;
import com.yuzhi.dts.dataservice.access.ManagementDtos.AppCreateRequest;
import com.yuzhi.dts.dataservice.access.ManagementDtos.AppUpdateRequest;
import com.yuzhi.dts.dataservice.access.ManagementDtos.IssuedToken;
import com.yuzhi.dts.dataservice.audit.AuditActions;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.CatalogEntry;
import com.yuzhi.dts.dataservice.audit.AuditEventWriter;
import com.yuzhi.dts.dataservice.audit.AuditEventWriter.AuditEvent;
import com.yuzhi.dts.dataservice.web.ManagementException;
import com.yuzhi.dts.dataservice.web.Operator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class ExternalAppServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-16T02:00:00Z");
    private static final Operator OP = new Operator("opadmin", "运维", List.of("ROLE_OP_ADMIN"), "192.168.0.10", "ua");

    private ExternalAppRepository repository;
    private AccessCache cache;
    private AuditEventWriter audit;
    private ExternalAppService service;
    private PlatformDataApiClient platform;
    private final UUID appId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        repository = mock(ExternalAppRepository.class);
        cache = mock(AccessCache.class);
        audit = mock(AuditEventWriter.class);
        platform = mock(PlatformDataApiClient.class);
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new ExternalAppService(
            repository,
            cache,
            new AppRateLimiter(),
            new CallCounter(repository, clock),
            audit,
            new TransactionTemplate(tm),
            clock,
            platform, new com.yuzhi.dts.common.security.SharingApproval()
        );
        when(repository.findById(appId)).thenReturn(Optional.of(app("ACTIVE")));
    }

    @Test
    void createValidatesCodeNameAndQps() {
        assertCode(() -> service.create(new AppCreateRequest("中文编码", "办公", null, null, null, null, null), OP), "APP_CODE_INVALID");
        assertCode(() -> service.create(new AppCreateRequest("oa", " ", null, null, null, null, null), OP), "APP_NAME_INVALID");
        assertCode(() -> service.create(new AppCreateRequest("oa", "办公", null, null, 0, null, null), OP), "QPS_INVALID");
        when(repository.existsByCode("oa")).thenReturn(true);
        assertThatThrownBy(() -> service.create(new AppCreateRequest("oa", "办公", null, null, null, null, null), OP))
            .isInstanceOf(ManagementException.class)
            .extracting(e -> ((ManagementException) e).httpStatus())
            .isEqualTo(409);
    }

    @Test
    void createIsAudited() {
        when(repository.existsByCode("oa2")).thenReturn(false);
        when(repository.findById(any())).thenReturn(Optional.of(app("ACTIVE")));
        service.create(new AppCreateRequest("oa2", "办公二", "信息中心", "王工", null, null, null), OP);
        verify(repository).insertApp(any());
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).record(event.capture());
        assertThat(event.getValue().action()).isEqualTo(AuditActions.DATASERVICE_APP_CREATE);
        assertThat(event.getValue().actor()).isEqualTo("opadmin");
    }

    @Test
    void issuedTokenIsReturnedOnceAndOnlyItsDigestIsStored() {
        IssuedToken issued = service.issueToken(appId, 30, OP);
        assertThat(issued.token()).startsWith(TokenCodec.PREFIX);
        assertThat(issued.expiresAt()).isEqualTo(NOW.plusSeconds(30L * 86400));
        ArgumentCaptor<String> sha = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> hint = ArgumentCaptor.forClass(String.class);
        verify(repository).insertToken(eq(issued.id()), eq(appId), sha.capture(), hint.capture(), any(), eq("opadmin"), eq(NOW));
        assertThat(sha.getValue()).isEqualTo(TokenCodec.sha256Hex(issued.token())).isNotEqualTo(issued.token());
        assertThat(hint.getValue()).hasSize(4);
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).record(event.capture());
        assertThat(event.getValue().toString()).doesNotContain(issued.token());
        assertCode(() -> service.issueToken(appId, 0, OP), "TTL_INVALID");
    }

    @Test
    void revokeIsIdempotentAndClearsCache() {
        UUID tokenId = UUID.randomUUID();
        when(repository.findToken(appId, tokenId)).thenReturn(
            Optional.of(new AppToken(tokenId, appId, "abcd", NOW.plusSeconds(60), true, NOW, "opadmin", "opadmin", NOW))
        );
        when(repository.revokeToken(eq(tokenId), anyString(), any())).thenReturn(false);
        service.revokeToken(appId, tokenId, OP);
        verify(cache).invalidateAll();
        verify(audit, never()).record(any());
        assertThatThrownBy(() -> service.revokeToken(appId, UUID.randomUUID(), OP))
            .isInstanceOf(ManagementException.class)
            .extracting(e -> ((ManagementException) e).httpStatus())
            .isEqualTo(404);
    }

    @Test
    @SuppressWarnings("unchecked")
    void cidrsAreValidatedAndNormalized() {
        assertCode(() -> service.replaceCidrs(appId, List.of("0.0.0.0/0"), OP), "CIDR_INVALID");
        assertCode(() -> service.replaceCidrs(appId, List.of("10.0.0.1", "bad"), OP), "CIDR_INVALID");
        service.replaceCidrs(appId, List.of("10.0.0.1", " 10.0.0.1/32", "192.168.1.9/24", ""), OP);
        ArgumentCaptor<Collection<String>> saved = ArgumentCaptor.forClass(Collection.class);
        verify(repository).replaceCidrs(eq(appId), saved.capture());
        assertThat(saved.getValue()).containsExactly("10.0.0.1/32", "192.168.1.0/24");
        verify(cache).invalidateAll();
    }

    @Test
    void grantsAcceptOnlyPublishedApis() {
        assertCode(() -> service.replaceGrants(appId, List.of("mdm.secrets"), OP), "API_CODE_INVALID");
        verify(repository, never()).replaceGrants(any(), anyCollection());
        service.replaceGrants(appId, List.of(ApiCodes.MDM_USERS, ApiCodes.MDM_DEPTS, ApiCodes.MDM_USERS), OP);
        verify(repository).replaceGrants(eq(appId), eq(new java.util.LinkedHashSet<>(List.of(ApiCodes.MDM_USERS, ApiCodes.MDM_DEPTS))));
    }

    @Test
    void disablingIsAuditedAsDisable() {
        service.update(appId, new AppUpdateRequest("办公系统", null, null, "DISABLED", null, null, null), OP);
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).record(event.capture());
        assertThat(event.getValue().action()).isEqualTo(AuditActions.DATASERVICE_APP_DISABLE);
        verify(cache).invalidateAll();
        assertCode(() -> service.update(appId, new AppUpdateRequest("办公系统", null, null, "PAUSED", null, null, null), OP), "STATUS_INVALID");
    }

    @Test
    void dataApiGrantsMustBePublishedAndWithinTheAppsHighestLevel() {
        when(repository.findById(appId)).thenReturn(Optional.of(app("ACTIVE", "INTERNAL")));
        when(platform.catalog()).thenReturn(
            List.of(new CatalogEntry("contract_summary", "合同汇总", "INTERNAL", null, null, null), new CatalogEntry("salary", "工资", "SECRET", null, null, null))
        );

        assertCode(() -> service.replaceGrants(appId, List.of("data.salary"), OP), "LEVEL_ABOVE_APP_MAX");
        assertCode(() -> service.replaceGrants(appId, List.of("data.unknown"), OP), "API_CODE_INVALID");
        assertCode(() -> service.replaceGrants(appId, List.of("data.bad code"), OP), "API_CODE_INVALID");
        verify(repository, never()).replaceGrants(any(), anyCollection());

        service.replaceGrants(appId, List.of(ApiCodes.MDM_USERS, "data.contract_summary"), OP);
        verify(repository).replaceGrants(eq(appId), eq(new java.util.LinkedHashSet<>(List.of(ApiCodes.MDM_USERS, "data.contract_summary"))));
    }

    @Test
    void withoutHighestLevelAnyPublishedDataApiCanBeGranted() {
        when(platform.catalog()).thenReturn(List.of(new CatalogEntry("salary", "工资", "SECRET", null, null, null)));

        service.replaceGrants(appId, List.of("data.salary"), OP);

        verify(repository).replaceGrants(eq(appId), eq(new java.util.LinkedHashSet<>(List.of("data.salary"))));
    }

    @Test
    void platformDownBlocksOnlyNewDataGrants() {
        when(platform.catalog()).thenThrow(new PlatformDataApiClient.PlatformUnavailable("TRANSPORT_ConnectException"));
        when(repository.findGrants(appId)).thenReturn(List.of("data.contract_summary", ApiCodes.MDM_USERS));

        assertThatThrownBy(() -> service.replaceGrants(appId, List.of("data.salary"), OP))
            .isInstanceOf(ManagementException.class)
            .extracting(e -> ((ManagementException) e).httpStatus())
            .isEqualTo(503);

        // Removing or keeping existing grants does not need the catalog.
        var detail = service.replaceGrants(appId, List.of("data.contract_summary"), OP);
        verify(repository).replaceGrants(eq(appId), eq(new java.util.LinkedHashSet<>(List.of("data.contract_summary"))));
        assertThat(detail.dataCatalogAvailable()).isFalse();
    }

    @Test
    void highestLevelIsOptionalAndNormalized() {
        when(repository.existsByCode("oa3")).thenReturn(false);
        when(repository.findById(any())).thenReturn(Optional.of(app("ACTIVE")));
        assertCode(() -> service.create(new AppCreateRequest("oa3", "办公三", null, null, null, "TOP", null), OP), "LEVEL_INVALID");

        service.create(new AppCreateRequest("oa3", "办公三", null, null, null, "data_secret", null), OP);

        ArgumentCaptor<ExternalApp> saved = ArgumentCaptor.forClass(ExternalApp.class);
        verify(repository).insertApp(saved.capture());
        assertThat(saved.getValue().maxLevel()).isEqualTo("SECRET");
    }

    @Test
    void detailListsMasterDataAndPublishedDataApis() {
        when(platform.catalog()).thenReturn(List.of(new CatalogEntry("contract_summary", "合同汇总", "INTERNAL", null, null, null)));
        when(repository.findGrants(appId)).thenReturn(List.of("data.retired"));

        var detail = service.detail(appId);

        assertThat(detail.dataCatalogAvailable()).isTrue();
        assertThat(detail.apiOptions())
            .extracting(o -> o.code() + "|" + o.group() + "|" + o.available())
            .containsExactly(
                "mdm.depts|MDM|true",
                "mdm.users|MDM|true",
                "metadata.assets|METADATA|true",
                "metadata.columns|METADATA|true",
                "dict.codes|DICT|true",
                "dict.items|DICT|true",
                "data.contract_summary|DATA|true",
                "data.retired|DATA|false"
            );
        assertThat(detail.apiCatalog()).containsEntry("data.contract_summary", "合同汇总");
    }

    @Test
    void builtinMetadataDictAndWriteGrantsAreValidated() {
        when(platform.catalog()).thenReturn(
            List.of(new CatalogEntry("contract_summary", "合同汇总", "INTERNAL", null, null, null, true))
        );

        service.replaceGrants(
            appId,
            List.of(ApiCodes.METADATA_ASSETS, ApiCodes.DICT_CODES, "data.contract_summary"),
            List.of("data.contract_summary"),
            OP
        );
        verify(repository).replaceGrants(
            eq(appId),
            eq(new java.util.LinkedHashSet<>(List.of(ApiCodes.METADATA_ASSETS, ApiCodes.DICT_CODES, "data.contract_summary"))),
            eq(new java.util.LinkedHashSet<>(List.of("data.contract_summary")))
        );

        assertCode(
            () -> service.replaceGrants(appId, List.of(ApiCodes.METADATA_ASSETS), List.of(ApiCodes.METADATA_ASSETS), OP),
            "WRITE_GRANT_INVALID"
        );
        assertCode(
            () -> service.replaceGrants(appId, List.of(ApiCodes.MDM_USERS), List.of("data.contract_summary"), OP),
            "WRITE_GRANT_INVALID"
        );
    }

    private ExternalApp app(String status) {
        return app(status, null);
    }

    private ExternalApp app(String status, String maxLevel) {
        return new ExternalApp(appId, "oa", "办公系统", null, null, status, null, maxLevel, null, "opadmin", NOW, "opadmin", NOW);
    }

    private static void assertCode(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOf(ManagementException.class).extracting(e -> ((ManagementException) e).code()).isEqualTo(code);
    }
}
