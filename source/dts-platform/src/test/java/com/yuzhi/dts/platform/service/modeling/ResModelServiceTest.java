package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.repository.modeling.WarehouseLayerRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.ArchitectureDictionaryWriteGuard;
import com.yuzhi.dts.platform.service.catalog.ResModelDomainService;
import com.yuzhi.dts.platform.service.ingestion.ResModelBindingService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.CreateResult;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ResModelService.Request;
import com.yuzhi.dts.platform.service.modeling.warehouse.CatalogDomainResolutionPort;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehouseLayerApplicationService;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanApplicationService;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.WarehousePlanHeader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class ResModelServiceTest {

    private final UUID plan = UUID.randomUUID();
    private final UUID domain = UUID.randomUUID();
    private final UUID source = UUID.randomUUID();
    private final UUID modelId = UUID.randomUUID();
    private final String table = "public.ods_wind_res_series";
    private final Request request = new Request(null, "wind", null, "风电仿真", source, table, true);
    private final ModelSpecSnapshotCodec codec = new ModelSpecSnapshotCodec(new ObjectMapper().findAndRegisterModules());
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final ResModelBindingService bindings = mock(ResModelBindingService.class);

    @Test
    void canonicalSourceMatchesTheLandingDdlAndSurvivesSnapshotRoundTrip() throws IOException {
        var command = ResModelService.command(request, plan, domain);
        assertThat(ModelSpecContract.validateInteractiveCreate(command)).isEmpty();
        var ddl = Files.readAllLines(Path.of("../dts-ingestion/src/main/resources/wind/ddl/ods_wind_res_series.RES-01.sql"));
        List<String> columns = ddl.stream().map(String::strip).filter(line -> line.matches("[a-z_].*"))
            .map(line -> line.replace(" DEFAULT now()", "").replace(",", "")).toList();
        assertThat(command.fields()).hasSize(197).allMatch(field -> SecurityLevelCatalog.DEFAULT_DATA_SECURITY_LEVEL.code().equals(field.securityLevel()));
        assertThat(command.fields().stream().map(f -> f.name() + " " + f.dataType() + (f.nullable() ? "" : " NOT NULL")))
            .containsExactlyElementsOf(columns);
        var model = codec.readView(codec.write(snapshot(request)));
        assertThat(ResModelService.matches(model, source, table)).isTrue();
        assertThat(ResModelService.matches(model, UUID.randomUUID(), table)).isFalse();
        assertThat(ResModelService.matches(model, source, "other.ods_wind_res_series")).isFalse();
    }

    @Test
    void realModelApplicationAcceptsTheTemplateAndReplaysThePersistedOdsRevision() {
        var repository = mock(ModelSpecRepository.class);
        var access = mock(ModelSpecPlanWriteAccessPort.class);
        var domainRead = mock(ModelSpecDomainReadAccessPort.class);
        when(domainRead.canRead(domain)).thenReturn(true);
        var audit = mock(AuditService.class);
        var layers = new WarehouseLayerApplicationService(mock(WarehouseLayerRepository.class), audit, mock(ArchitectureDictionaryWriteGuard.class));
        var service = new ModelSpecApplicationService(
            repository, codec, id -> new CatalogDomainResolutionPort.DomainResolution(
                id, CatalogDomainResolutionPort.ResolutionStatus.AVAILABLE, "海上风电", "OFFSHORE_WIND", null, null, true, null
            ),
            domain::equals, domainRead, access, mock(ModelSpecSourceValidationPort.class), new ModelSpecReader(repository, codec),
            ModelSpecFeatureFlags.enabled(), audit, layers
        );
        when(repository.lockPlan("default", plan)).thenReturn(Optional.of(new ModelSpecRepository.PlanState(plan, "DRAFT")));
        when(access.canReadPlan("default", plan)).thenReturn(true);
        when(access.canReadPlan(plan)).thenReturn(true);
        when(access.canMaintain("default", plan, "user")).thenReturn(true);
        var command = ResModelService.command(request, plan, domain);
        var resolved = command.withLayerSelection(Layer.ODS, "ODS_RAW");
        String hash = codec.requestHash(resolved);
        when(repository.insertV2(eq("default"), eq("user"), eq(resolved), any(), eq(hash), any())).thenReturn(1);
        var model = service.create("default", "user", command).modelSpec();
        assertThat(ModelSpecContract.validateView(model)).isEmpty();
        assertThat(model.modelType()).isEqualTo(ModelSpecContract.ModelType.SOURCE);
        assertThat(model.warehouseLayerCode()).isEqualTo("ODS_RAW");
        assertThat(model.fields()).allMatch(field -> field.name().matches("[a-z_][a-z0-9_]{0,62}"));
        String snapshot = codec.write(model);
        verify(repository).insertV2Revision("default", "user", model, snapshot);
        var stored = new ModelSpecRepository.StoredModelSpec(
            true, model.contractVersion(), "default", model.id(), plan, domain, model.status(), 1, model.checksum(), model.checksum(),
            snapshot, command.idempotencyKey(), hash, snapshot, model.createdAt(), model.updatedAt()
        );
        when(repository.findCurrent("default", model.id())).thenReturn(Optional.of(stored));
        when(repository.findByIdempotencyKey("default", command.idempotencyKey())).thenReturn(Optional.of(stored));
        assertThat(ResModelService.matches(service.get("default", model.id()), source, table)).isTrue();
        assertThat(service.create("default", "user", command)).isEqualTo(new CreateResult(model, true));
    }

    @Test
    void bindingFailureCanReplayTheSameModelWithNoPlanOrDomainSupplied() {
        var service = service();
        var model = codec.readView(codec.write(snapshot(request)));
        when(models.create("default", "user", ResModelService.command(request, plan, domain)))
            .thenReturn(new CreateResult(model, false), new CreateResult(model, true));
        when(models.get("default", modelId)).thenReturn(model);
        doThrow(new IllegalStateException("接入服务不可用")).doNothing().when(bindings)
            .bind(source, table, plan, "部门公共层", modelId, request.name());
        assertThatThrownBy(() -> service.create(request)).hasMessage("接入服务不可用");
        assertThat(service.create(request)).isEqualTo(new CreateResult(model, true));
        verify(bindings, times(2)).prepare(source, table, true);
        verify(bindings, times(2)).bind(source, table, plan, "部门公共层", modelId, request.name());
    }

    @Test
    void aChangedLiveModelRejectsReplayBeforeAnyPhysicalAction() {
        var service = service();
        when(models.create("default", "user", ResModelService.command(request, plan, domain))).thenReturn(new CreateResult(snapshot(request), true));
        when(models.get("default", modelId)).thenReturn(snapshot(new Request(plan, null, domain, "风电仿真", source, "public.other", false)));
        assertThatThrownBy(() -> service.create(request)).isInstanceOf(ModelSpecException.class).hasMessageContaining("已变更");
        verifyNoInteractions(bindings);
    }

    private ModelSpecView snapshot(Request req) {
        var command = ResModelService.command(req, plan, domain).withLayerSelection(Layer.ODS, "ODS_RAW");
        return codec.toCreatedView(modelId, command, Instant.now());
    }

    private ResModelService service() {
        var actors = mock(WarehousePlanActorProvider.class);
        var actor = new WarehousePlanActor("user", "wind");
        when(actors.currentActor()).thenReturn(actor);
        var contexts = mock(ModelingContextInitializationService.class);
        when(contexts.withContext(eq("default"), eq(actor), anyList(), any())).thenAnswer(call -> {
            Function<List<JsonNode>, CreateResult> save = call.getArgument(3);
            return save.apply(List.of(JsonNodeFactory.instance.objectNode().put("planId", plan.toString())));
        });
        var domains = mock(ResModelDomainService.class);
        when(domains.resolveDefault()).thenReturn(domain);
        var plans = mock(WarehousePlanApplicationService.class);
        var header = mock(WarehousePlanHeader.class);
        when(header.name()).thenReturn("部门公共层");
        when(plans.get("default", plan)).thenReturn(header);
        return new ResModelService("default", actors, contexts, plans, domains, models, bindings);
    }
}
