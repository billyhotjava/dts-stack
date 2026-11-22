package com.yuzhi.dts.platform.service.modeling.dbtdraft;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.Resolution;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.DependencyRole;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.ModelInput;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.PhysicalSource;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.PhysicalSourceFact;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.Snapshot;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.modeling.RuntimeProvidedDbtMacros;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.converter.AdvancedDbtDraftStaticValidator;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort.ArtifactEvidence;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort.ImplementationSnapshot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DbtCanonicalProjectReconstructorTest {

    private static final UUID MODEL_ID = UUID.fromString("ec1975b9-41d2-32d3-9bc6-370a7a0679cd");
    private static final UUID PLAN_ID = UUID.fromString("b1d7bcdc-887e-495e-8b93-8ae0d0ad5870");
    private static final UUID IMPLEMENTATION_ID = UUID.fromString("60512858-f7a4-4625-a9ae-003f10a0b559");
    private static final String MODEL_CHECKSUM = "a".repeat(64);
    private static final String IMPLEMENTATION_CHECKSUM = "b".repeat(64);
    private static final String PROJECT_KEY = "pm_analytics_v3";
    private static final String TARGET_PATH = "models/ads/biz_ads_progress_kpi_v2.sql";

    @Test
    void initializesManagedSourcesAndModelProxiesWithoutCountingThemAsOwnedTargets() {
        ObjectMapper objectMapper = new ObjectMapper();
        DbtCanonicalProjectReconstructor reconstructor = new DbtCanonicalProjectReconstructor(objectMapper);
        UUID sourceId = UUID.fromString("50000000-0000-0000-0000-000000000001");
        UUID dimensionId = UUID.fromString("30000000-0000-0000-0000-000000000001");
        String projectKey = "dts_model_ec1975b941d2";
        String sourceUniqueId = "source." + projectKey + ".dts_src_500000000000.src_500000000000";
        Snapshot snapshot = new Snapshot(
            MODEL_ID,
            1,
            MODEL_CHECKSUM,
            1,
            "0".repeat(64),
            List.of(new PhysicalSource(sourceId, "source-v1", sourceUniqueId)),
            List.of(
                new ModelInput(
                    dimensionId,
                    2,
                    "c".repeat(64),
                    3,
                    "d".repeat(64),
                    "model.pjm.dim_project",
                    DependencyRole.DIMENSION
                )
            ),
            "e".repeat(64)
        );
        Resolution dependencies = new Resolution(
            snapshot,
            Map.of(
                sourceId,
                new PhysicalSourceFact(sourceId, "source-v1", true, "CONNECTION_TABLE", "public.ods_project")
            )
        );

        var canonical = reconstructor.initialize(MODEL_ID, "table", "dwd_project_fact", dependencies);
        var validated = new AdvancedDbtDraftStaticValidator().validate(canonical.files());

        assertThat(canonical.files()).containsKeys(
            "models/.dts_dependencies/sources.yml",
            "models/.dts_dependencies/dts_ref_300000000000.sql",
            "models/dwd_project_fact.sql"
        );
        assertThat(canonical.files().get("models/dwd_project_fact.sql"))
            .contains("source('dts_src_500000000000', 'src_500000000000')")
            .contains("ref('dts_ref_300000000000')");
        assertThat(canonical.dependencyAliases())
            .containsEntry("model." + projectKey + ".dts_ref_300000000000", "model.pjm.dim_project");
        assertThat(canonical.dependencySnapshot()).isEqualTo(snapshot);
        assertThat(validated.nodes().stream().filter(node -> "MODEL".equals(node.nodeKind())))
            .extracting(node -> node.resourcePath())
            .containsExactly("models/dwd_project_fact.sql");
        assertThat(validated.nodes().getFirst().dependencies())
            .containsExactlyInAnyOrder(
                sourceUniqueId,
                "model." + projectKey + ".dts_ref_300000000000"
            );
    }

    @Test
    void restoresSameProjectUpstreamRefsAsEphemeralEvidencePlaceholders() {
        ObjectMapper objectMapper = new ObjectMapper();
        DbtCanonicalProjectReconstructor reconstructor = new DbtCanonicalProjectReconstructor(objectMapper);
        String sql =
            "{{ config(materialized='table') }}\n" +
            "select * from {{ ref('biz_dws_progress_monthly_v2') }}\n";
        String config = "{\"enabled\":true,\"materialized\":\"table\"}";
        String schema = "{\"columns\":[{\"name\":\"project_total_cnt\",\"dataType\":\"numeric\",\"role\":\"MEASURE\",\"tests\":[]}],\"tests\":[]}";
        String dependency = "[\"model.pm_analytics_v3.biz_dws_progress_monthly_v2\"]";

        var canonical = reconstructor.reconstruct(
            implementation(objectMapper),
            List.of(
                artifact("SQL", TARGET_PATH, sql),
                artifact("CONFIG", TARGET_PATH + "#config", config),
                artifact("SCHEMA", TARGET_PATH + "#schema", schema),
                artifact("DEPENDENCY", TARGET_PATH + "#dependency", dependency)
            ),
            MODEL_ID,
            1,
            MODEL_CHECKSUM,
            2,
            IMPLEMENTATION_CHECKSUM
        );

        assertThat(canonical.files())
            .containsKey("models/dts_dependencies/biz_dws_progress_monthly_v2.sql");
        assertThat(canonical.files().get("models/dts_dependencies/biz_dws_progress_monthly_v2.sql"))
            .contains("materialized='ephemeral'")
            .contains("Static dependency placeholder");

        var validated = new AdvancedDbtDraftStaticValidator().validate(canonical.files());
        var target = validated
            .nodes()
            .stream()
            .filter(node -> "model.pm_analytics_v3.biz_ads_progress_kpi_v2".equals(node.dbtUniqueId()))
            .findFirst()
            .orElseThrow();
        assertThat(target.dependencies())
            .containsExactly("model.pm_analytics_v3.biz_dws_progress_monthly_v2");
        assertThat(canonical.files().get("models/schema.yml"))
            .contains("enforced: true")
            .contains("data_type: numeric")
            .doesNotContain("\"dataType\"");
        var projected = DbtModelFieldProjector.project(objectMapper, target.schema(), List.of());
        assertThat(projected).singleElement().satisfies(field -> {
            assertThat(field.name()).isEqualTo("project_total_cnt");
            assertThat(field.dataType()).isEqualTo("numeric");
            assertThat(field.role()).isEqualTo(com.yuzhi.dts.platform.service.modeling.ModelSpecContract.FieldRole.MEASURE);
        });
    }

    @Test
    void keepsImportTimeSourcePinsSoPublishedSourceReadersCanBeForked() {
        ObjectMapper objectMapper = new ObjectMapper();
        DbtCanonicalProjectReconstructor reconstructor = new DbtCanonicalProjectReconstructor(objectMapper);
        String stgPath = "models/stg/stg_eqp__project_info.sql";
        String pinPath = "models/_dts_import_sources/pm_ods_eqp__eqp_project_info.yml";
        String pin =
            "version: 2\nsources:\n  - name: pm_ods_eqp\n    tables:\n      - name: eqp_project_info\n" +
            "        meta:\n          dts_source_binding_id: d7ef4713-4743-4614-966d-4f780ab0921d\n";
        String config = "{\"enabled\":true,\"materialized\":\"table\"}";
        String schema = "{\"columns\":[{\"name\":\"task_no\",\"dataType\":\"varchar\",\"role\":\"ATTRIBUTE\",\"tests\":[]}],\"tests\":[]}";

        var canonical = reconstructor.reconstruct(
            implementation(objectMapper),
            List.of(
                artifact("SQL", TARGET_PATH, "select * from {{ ref('stg_eqp__project_info') }}\n"),
                artifact("CONFIG", TARGET_PATH + "#config", config),
                artifact("SCHEMA", TARGET_PATH + "#schema", schema),
                artifact("DEPENDENCY", TARGET_PATH + "#dependency", "[\"model.pm_analytics_v3.stg_eqp__project_info\"]"),
                artifact("SQL", stgPath, "select device_no as task_no from {{ source('pm_ods_eqp', 'eqp_project_info') }}\n"),
                artifact("CONFIG", stgPath + "#config", "{\"enabled\":true,\"materialized\":\"view\"}"),
                artifact("SCHEMA", stgPath + "#schema", schema),
                artifact("DEPENDENCY", stgPath + "#dependency", "[\"source.pm_analytics_v3.pm_ods_eqp.eqp_project_info\"]"),
                artifact("SCHEMA", pinPath, pin)
            ),
            MODEL_ID,
            1,
            MODEL_CHECKSUM,
            2,
            IMPLEMENTATION_CHECKSUM
        );

        assertThat(canonical.files()).containsEntry(pinPath, pin);
        var validated = new AdvancedDbtDraftStaticValidator().validate(canonical.files());
        var stg = validated
            .nodes()
            .stream()
            .filter(node -> "model.pm_analytics_v3.stg_eqp__project_info".equals(node.dbtUniqueId()))
            .findFirst()
            .orElseThrow();
        assertThat(stg.dependencies()).containsExactly("source.pm_analytics_v3.pm_ods_eqp.eqp_project_info");
    }

    @Test
    void restoresPublishedOdsStructureWithIdentityAndRegisteredDefaults() throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        String path = "models/ods/ods_quality_measure_v2.sql";
        String sql = "{{ config(materialized='dts_schema_only', alias='ods_quality_measure_v2', " +
            "dts_ods_landing=True, dts_reuse_existing=True, " +
            "dts_columns=[{'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True}, " +
            "{'name': '_dts_import_time', 'data_type': 'timestamp', 'nullable': True, 'default': 'CURRENT_TIMESTAMP'}], " +
            "dts_primary_keys=['id']) }}\n" +
            "select cast(null as bigint) as id, cast(null as timestamp) as _dts_import_time where false\n";
        String schema = "{\"columns\":[{\"name\":\"id\",\"dataType\":\"bigint\",\"role\":\"KEY\",\"tests\":[\"not_null\"]}," +
            "{\"name\":\"_dts_import_time\",\"dataType\":\"timestamp\",\"role\":\"ATTRIBUTE\",\"tests\":[]}],\"tests\":[]}";
        ImplementationSnapshot implementation = new ImplementationSnapshot(
            IMPLEMENTATION_ID, MODEL_ID, PLAN_ID, 1, MODEL_CHECKSUM, 2, IMPLEMENTATION_CHECKSUM,
            ImplementationMode.DBT_MANAGED, PROJECT_KEY, "model." + PROJECT_KEY + ".ods_quality_measure_v2",
            "GENERATED", mapper.createArrayNode(), mapper.createArrayNode(), mapper.createObjectNode(), "table"
        );
        Path relativeMacroPath = Path.of("services/dts-dbt/macros/dts_platform/dts_schema_only.sql");
        Path repository = Path.of("").toAbsolutePath();
        while (repository != null && !Files.isRegularFile(repository.resolve(relativeMacroPath))) {
            repository = repository.getParent();
        }
        if (repository == null) throw new AssertionError("Reviewed runtime macro fixture unavailable");
        String macroPath = RuntimeProvidedDbtMacros.SCHEMA_PATH;
        String macroSql = Files.readString(repository.resolve(relativeMacroPath));
        ArtifactEvidence macroSource = artifact("SQL", macroPath, macroSql);
        ArtifactEvidence macroConfig = artifact("CONFIG", macroPath + "#config", "{}");
        ArtifactEvidence macroSchema = artifact("SCHEMA", macroPath + "#schema", "{\"columns\":[],\"tests\":[]}");
        var canonical = new DbtCanonicalProjectReconstructor(mapper).reconstruct(
            implementation,
            List.of(
                artifact("SQL", path, sql),
                artifact("CONFIG", path + "#config", "{\"materialized\":\"dts_schema_only\",\"alias\":\"ods_quality_measure_v2\",\"enabled\":true}"),
                artifact("SCHEMA", path + "#schema", schema),
                artifact("DEPENDENCY", path + "#dependency", "[\"macro.pm_analytics_v3.materialization_dts_schema_only_postgres\"]"),
                macroSource,
                macroConfig,
                macroSchema,
                artifact("DEPENDENCY", macroPath + "#dependency", "[\"macro.pm_analytics_v3.dts_schema_physical_type\"]"),
                macroSource,
                macroConfig,
                macroSchema,
                artifact("DEPENDENCY", macroPath + "#dependency", "[]")
            ),
            MODEL_ID, 1, MODEL_CHECKSUM, 2, IMPLEMENTATION_CHECKSUM
        );
        var validated = new AdvancedDbtDraftStaticValidator().validate(canonical.files());
        var target = validated.nodes().stream().filter(node -> path.equals(node.resourcePath())).findFirst().orElseThrow();

        assertThat(canonical.files()).containsOnlyKeys("dbt_project.yml", "models/schema.yml", path).containsEntry(path, sql);
        assertThat(target.dependencies()).containsExactlyElementsOf(canonical.expectedDependencies().get(path));
    }

    private static ImplementationSnapshot implementation(ObjectMapper objectMapper) {
        return new ImplementationSnapshot(
            IMPLEMENTATION_ID,
            MODEL_ID,
            PLAN_ID,
            1,
            MODEL_CHECKSUM,
            2,
            IMPLEMENTATION_CHECKSUM,
            ImplementationMode.DBT_MANAGED,
            PROJECT_KEY,
            "model.pm_analytics_v3.biz_ads_progress_kpi_v2",
            "GENERATED",
            objectMapper.createArrayNode(),
            objectMapper.createArrayNode(),
            objectMapper.createObjectNode(),
            "table"
        );
    }

    private static ArtifactEvidence artifact(String type, String path, String content) {
        return new ArtifactEvidence(
            type,
            path,
            ModelPackageChecksum.sha256Text(content),
            "COMPILED",
            content,
            MODEL_ID,
            1,
            MODEL_CHECKSUM,
            2,
            IMPLEMENTATION_CHECKSUM
        );
    }
}
