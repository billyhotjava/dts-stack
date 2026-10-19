package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.*;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportStagedPackageRepository.StagedPackage;
import com.yuzhi.dts.platform.service.modeling.imports.support.ImportDbFixture;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelImportConfigurationStagingDbTest {
    private ImportDbFixture database;
    private ModelSpecImportStagedPackageRepository repository;
    private ModelImportConfigurationStaging staging;
    private ModelSpecPlanWriteAccessPort plans;
    private WarehousePlanActorProvider actors;
    private final UUID stage = UUID.randomUUID(), plan = UUID.randomUUID();

    @BeforeEach void setUp() throws Exception {
        database = new ImportDbFixture();
        database.migrate("20261018_01_model_import_staged_package.xml");
        database.migrate("20261019_02_model_import_configuration.xml");
        repository = new ModelSpecImportStagedPackageRepository(database.jdbc);
        actors = mock(WarehousePlanActorProvider.class);
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        plans = mock(ModelSpecPlanWriteAccessPort.class);
        when(plans.canMaintain("t", plan, "alice")).thenReturn(true);
        staging = service("t");
        Instant now = Instant.now();
        repository.save(new StagedPackage(stage, "t", "alice", "a".repeat(64), "{}", 2, now, now.plus(Duration.ofDays(7))));
    }
    @AfterEach void tearDown() { if (database != null) database.close(); }
    private ModelImportConfigurationStaging service(String tenant) {
        return database.transactional(new ModelImportConfigurationStaging(repository, plans, actors, new ObjectMapper().findAndRegisterModules(), tenant));
    }
    private PreviewRequest request(List<String> models) {
        Map<String, String> mappings = new LinkedHashMap<>();
        mappings.put("long_domain_key", UUID.randomUUID().toString());
        mappings.put("a", UUID.randomUUID().toString());
        return new PreviewRequest(null, "proof", new PreviewContext(plan, mappings, Map.of("ods", "source")),
            models, List.of(), List.of(), stage);
    }
    @Test void roundTripsTheSameHashAfterPostgresReordersJsonObjectKeys() {
        var input = request(List.of("model.demo.a", "model.demo.b"));
        var reference = staging.freeze(input);
        var json = new ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode actual = json.valueToTree(staging.load(reference));
        assertThat(actual).isEqualTo(json.valueToTree(input));
        assertThat(reference.hash()).matches("[0-9a-f]{64}");
    }
    @Test void changingAConfigurationInvalidatesThePreviousReference() {
        var before = staging.freeze(request(List.of("model.demo.a")));
        var after = staging.freeze(request(List.of("model.demo.b")));
        assertThatThrownBy(() -> staging.load(before)).hasMessageContaining("已变化");
        assertThat(staging.load(after).selectedUniqueIds()).containsExactly("model.demo.b");
    }
    @Test void referencesAreBoundToTheInspectingActorAndTenant() {
        var reference = staging.freeze(request(List.of("model.demo.a")));
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("bob", "dept"));
        assertThatThrownBy(() -> staging.load(reference)).hasMessageContaining("不可访问");
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        assertThatThrownBy(() -> service("foreign").load(reference)).hasMessageContaining("不可访问");
    }
    @Test void rejectsRevokedPermissionTamperedPayloadAndExpiredStage() {
        var reference = staging.freeze(request(List.of("model.demo.a")));
        when(plans.canMaintain("t", plan, "alice")).thenReturn(false);
        assertThatThrownBy(() -> staging.load(reference)).hasMessageContaining("不可访问");
        when(plans.canMaintain("t", plan, "alice")).thenReturn(true);
        database.jdbc.update("update modeling_model_spec_import_staged_package set configuration_json = jsonb_set(configuration_json, '{selectedUniqueIds}', '[\"model.demo.changed\"]') where id = ?", stage);
        assertThatThrownBy(() -> staging.load(reference)).hasMessageContaining("已变化");
        var renewed = staging.freeze(request(List.of("model.demo.a")));
        database.jdbc.update("update modeling_model_spec_import_staged_package set created_at = current_timestamp - interval '2 hours', expires_at = current_timestamp - interval '1 hour' where id = ?", stage);
        assertThatThrownBy(() -> staging.load(renewed)).hasMessageContaining("过期");
        assertThatThrownBy(() -> staging.freeze(request(List.of("model.demo.b")))).hasMessageContaining("过期");
    }
    @Test void rollbackRemovesOnlyConfigurationColumnsAndKeepsTheInspectedPackage() throws Exception {
        staging.freeze(request(List.of("model.demo.a")));
        database.rollback("20261019_02_model_import_configuration.xml", 1);
        assertThat(repository.findActive(stage, "t", "alice", Instant.now())).isPresent();
        assertThat(database.jdbc.queryForObject("select count(*) from information_schema.columns where table_schema = ? and table_name = 'modeling_model_spec_import_staged_package' and column_name = 'configuration_json'",
            Integer.class, database.schema)).isZero();
    }
}
