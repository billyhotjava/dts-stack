package com.yuzhi.dts.platform.service.ingestion;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationEditService;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationService;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationWriteLock;
import com.yuzhi.dts.platform.service.modeling.ModelingPermissionAudit;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.catalog.CatalogResourceHelper;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class ResTargetAccessServiceTest {
    private final UUID source = UUID.randomUUID();
    private final String table = "public.ods_wind_res_series";
    private final CatalogDataset asset = new CatalogDataset();
    private final IngestionServiceClient client = mock(IngestionServiceClient.class);
    private final CatalogClassificationService seals = mock(CatalogClassificationService.class);
    private ResModelBindingService bindings;
    private final ResModelResolver models = mock(ResModelResolver.class);
    private final AccessChecker checker = new AccessChecker(mock(ClassificationUtils.class), null, null);
    private final CatalogResourceHelper catalog = mock(CatalogResourceHelper.class);
    private ResTargetAccessService service;

    @BeforeEach
    void setup() {
        var jwt = Jwt.withTokenValue("test").header("alg", "none").subject("tester").claim("personnel_level", "GENERAL")
            .claim("realm_access", Map.of("roles", List.of("ROLE_INST_DATA_OWNER"))).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt,
            List.of(new SimpleGrantedAuthority("ROLE_INST_DATA_OWNER"))));
        var assets = mock(CatalogDatasetRepository.class);
        asset.setId(UUID.randomUUID());
        asset.setSourceId(source);
        asset.setName("ods_wind_res_series");
        asset.setHiveTable(asset.getName());
        asset.setHiveDatabase("public");
        asset.setEnabled(true);
        when(assets.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(source, asset.getName())).thenReturn(List.of(asset));
        var policies = mock(DatasetRowColumnPolicyEvaluator.class);
        when(policies.evaluate(asset, null)).thenReturn(DatasetRowColumnPolicyEvaluator.PolicySnapshot.EMPTY);
        when(assets.findUniqueByPhysicalLocator(source, "public", asset.getName())).thenReturn(Optional.of(asset));
        var access = mock(IngestionAccessDecisionService.class);
        var warehouse = new com.yuzhi.dts.platform.domain.service.InfraDataSource();
        warehouse.setType("POSTGRESQL");
        when(access.requireDataSourceAccess(source, true)).thenReturn(warehouse);
        when(client.prepareResModelTarget(eq(source), eq(table), eq(false), anyBoolean()))
            .thenReturn(new ApiResponse<>(200, "ok", Map.of("table", table, "columns", java.util.Collections.nCopies(197, "c"))));
        var edits = new CatalogClassificationEditService(seals, mock(CatalogClassificationWriteLock.class),
            mock(EntityManager.class), mock(ModelingPermissionAudit.class));
        service = new ResTargetAccessService(assets, checker, policies, models);
        bindings = new ResModelBindingService(access, client, assets, catalog, checker, edits, null, service);
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unclassifiedTableBecomesReadableOnlyAfterVerifiedInitialClassification(boolean create) {
        assertThat(checker.canRead(asset)).isFalse();
        assertThat(checker.canPerform(asset, AssetAction.IMPORT)).isTrue();
        when(seals.sealOrRaise(any())).thenAnswer(invocation -> {
            CatalogClassificationService.SealCommand command = invocation.getArgument(0);
            assertThat(command.manualFloor()).isEqualTo("INTERNAL");
            var result = new CatalogClassificationSnapshot();
            result.setEffectiveLevel((String) command.manualFloor());
            return result;
        });
        bindings.prepare(source, table, create);
        assertThat(checker.canRead(asset)).isTrue();
        service.requireImport(source, table, "INTERNAL");
        verify(client).prepareResModelTarget(source, table, false, true);
        verify(models).requireCurrent(source, table);
        verify(catalog, times(2)).ensureDatasetEditPermission(asset);
    }

    @Test
    void neverClassifiesANonEmptyTable() {
        when(client.prepareResModelTarget(source, table, false, true)).thenReturn(new ApiResponse<>(422, "occupied", null));
        assertThatThrownBy(() -> bindings.prepare(source, table, false)).hasMessageContaining("422");
        verify(seals, never()).sealOrRaise(any());
        assertThat(asset.getClassification()).isNull();
    }

    @Test
    void preservesExistingLevelAndBlocksMoreSensitiveFiles() {
        asset.setClassification("INTERNAL");
        bindings.prepare(source, table, false);
        assertThatThrownBy(() -> service.requireImport(source, table, "SECRET")).hasMessageContaining("403");
        verify(client).prepareResModelTarget(source, table, false, false);
        verifyNoInteractions(models);
        verify(seals, never()).sealOrRaise(any());
    }

    @Test
    void unprivilegedUserCannotInitializeClassification() {
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> bindings.prepare(source, table, false)).hasMessageContaining("403");
        verify(seals, never()).sealOrRaise(any());
        verifyNoInteractions(client);
    }
}
