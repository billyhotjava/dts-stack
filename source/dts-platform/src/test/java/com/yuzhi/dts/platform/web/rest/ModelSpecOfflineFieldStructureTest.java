package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class ModelSpecOfflineFieldStructureTest {
    private final UUID id = UUID.randomUUID();
    private final String checksum = "a".repeat(64);
    private final String etag = "\"model-spec:" + id + ":1:" + checksum + "\"";
    private final ModelSpecApplicationService service = mock(ModelSpecApplicationService.class);
    private final ModelSpecUpdateRequestDecoder decoder = mock(ModelSpecUpdateRequestDecoder.class);
    private final ModelImplementationMaintenanceService maintenance = mock(ModelImplementationMaintenanceService.class);
    private final WarehousePlanActorProvider actors = mock(WarehousePlanActorProvider.class);
    private final ModelSpecView view = mock(ModelSpecView.class);
    private final ModelSpecResource resource = new ModelSpecResource(service, mock(ModelSpecCreateRequestDecoder.class),
        decoder, mock(ModelSpecStageGateService.class), actors, mock(ModelingContextInitializationService.class), "tenant");

    @BeforeEach void setUp() {
        ReflectionTestUtils.setField(resource, "maintenance", maintenance);
        when(maintenance.maintainedBy("tenant", id)).thenReturn("OFFLINE_DBT");
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("user", "dept"));
        when(service.get("tenant", id)).thenReturn(view);
        when(view.id()).thenReturn(id);
        when(view.revision()).thenReturn(1);
        when(view.checksum()).thenReturn(checksum);
        when(view.fields()).thenReturn(List.of(field("varchar", false)));
        when(service.update(eq("tenant"), any(), eq(id), any(), any())).thenReturn(view);
        when(service.updateDefinition(eq("tenant"), any(), eq(id), any(), any())).thenReturn(view);
    }

    private ModelField field(String type, Boolean nullable) {
        return new ModelField("id", "业务编号", type, nullable, null, FieldRole.KEY, "INTERNAL", null, null, null);
    }

    private void command(List<ModelField> fields) {
        var command = mock(UpdateModelSpecCommand.class);
        when(command.fields()).thenReturn(fields);
        var decoded = new ModelSpecUpdateRequestDecoder.DecodeResult(command, List.of());
        when(decoder.decode(any())).thenReturn(decoded);
        when(decoder.decodeDefinition(any())).thenReturn(decoded);
    }

    @Test void rejectsTypePrecisionAndNullabilityChangesAtBothPutEntriesBeforeWriting() {
        for (ModelField next : List.of(field("bigint", false), field("varchar", true))) {
            command(List.of(next));
            assertThatThrownBy(() -> resource.update(id, etag, new ObjectMapper().createObjectNode()))
                .isInstanceOfSatisfying(ModelSpecException.class, failure -> {
                    assertThat(failure.code()).isEqualTo("MODEL_OFFLINE_FIELDS_MAINTAINED");
                    assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.CONFLICT);
                });
            assertThatThrownBy(() -> resource.updateDefinition(id, etag, new ObjectMapper().createObjectNode()))
                .isInstanceOfSatisfying(ModelSpecException.class, failure ->
                    assertThat(failure.code()).isEqualTo("MODEL_OFFLINE_FIELDS_MAINTAINED"));
        }
        when(view.fields()).thenReturn(List.of(field("decimal(18,2)", false)));
        command(List.of(field("decimal(19,2)", false)));
        assertThatThrownBy(() -> resource.update(id, etag, new ObjectMapper().createObjectNode())).isInstanceOf(ModelSpecException.class);
        verify(service, never()).update(any(), any(), any(), any(), any());
        verify(service, never()).updateDefinition(any(), any(), any(), any(), any());
    }

    @Test void permitsEquivalentPhysicalTypeNamesAndGovernanceValues() {
        var amount = new ModelField("amount", "bigint", true, null, FieldRole.ATTRIBUTE, null);
        when(view.fields()).thenReturn(List.of(field("varchar", false), amount));
        var renamed = new ModelField("id", "新业务编号", "TEXT", false, null, FieldRole.KEY, "SECRET", null, null, null);
        command(List.of(amount, renamed));
        assertThat(resource.update(id, etag, new ObjectMapper().createObjectNode()).getStatusCode().value()).isEqualTo(200);
        assertThat(resource.updateDefinition(id, etag, new ObjectMapper().createObjectNode()).getStatusCode().value()).isEqualTo(200);
    }

    @Test void preservesUnrecognizedCustomSqlTypesWhenOnlyCaseAndWhitespaceChange() {
        when(view.fields()).thenReturn(List.of(field("interval", true)));
        command(List.of(field(" INTERVAL ", true)));
        assertThat(resource.update(id, etag, new ObjectMapper().createObjectNode()).getStatusCode().value()).isEqualTo(200);
    }

    @Test void doesNotRestrictPhysicalChangesAfterTransferToPlatformMaintenance() {
        when(maintenance.maintainedBy("tenant", id)).thenReturn("PLATFORM");
        command(List.of(field("bigint", true)));
        assertThat(resource.update(id, etag, new ObjectMapper().createObjectNode()).getStatusCode().value()).isEqualTo(200);
    }

    @Test void importedOdsStructureKeepsPackageColumnsAfterTransferButAllowsGovernanceEdits() {
        when(maintenance.maintainedBy("tenant", id)).thenReturn("PLATFORM");
        when(maintenance.importedOdsStructure("tenant", id)).thenReturn(true);
        for (List<ModelField> next : List.of(List.of(field("varchar", true)), List.of(field("bigint", false)),
            List.of(field("varchar", false), new ModelField("extra", "varchar", true, null, FieldRole.ATTRIBUTE, null)))) {
            command(next);
            assertThatThrownBy(() -> resource.update(id, etag, new ObjectMapper().createObjectNode()))
                .isInstanceOfSatisfying(ModelSpecException.class, failure -> {
                    assertThat(failure.code()).isEqualTo("MODEL_ODS_STRUCTURE_FROM_PACKAGE");
                    assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.CONFLICT);
                })
                .hasMessageContaining("不会改变实际表");
        }
        verify(service, never()).update(any(), any(), any(), any(), any());
        command(List.of(new ModelField("id", "新业务编号", "TEXT", false, null, FieldRole.KEY, "SECRET", null, null, null)));
        assertThat(resource.update(id, etag, new ObjectMapper().createObjectNode()).getStatusCode().value()).isEqualTo(200);
    }
}
