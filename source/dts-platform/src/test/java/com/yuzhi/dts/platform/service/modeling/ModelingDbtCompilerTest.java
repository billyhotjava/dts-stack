package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.FieldMapping;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.GeneratedInput;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.InputMode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelingDbtCompilerTest {

    @Test
    void compilesGlobalSumWithoutGroupByOrInventedUniqueTestsAndRejectsKeylessIncremental() {
        ModelingCompilerContract.CompilerModel model = new ModelingCompilerContract.CompilerModel(
            "global-total", ModelingCompilerContract.Layer.DWS, ModelingCompilerContract.ModelType.SUMMARY,
            ModelingCompilerContract.ImplementationMode.DESIGNER_GENERATED, "global_total",
            new ModelingCompilerContract.Grain("one row for all input", List.of()), List.of(),
            List.of(new ModelingCompilerContract.SourceRef("DBT_MODEL", "dwd_orders", ModelingCompilerContract.Layer.DWD)),
            List.of(), List.of("total_amount"), 1);
        for (String strategy : List.of("FULL", "INCREMENTAL")) {
            ModelSpecCompilerProjection.ImplementationProjection projection = new ModelSpecCompilerProjection.ImplementationProjection(
                model, "tenant-a", "a".repeat(64), 1, "b".repeat(64), "model.dts.global_total", InputMode.UPSTREAM_MODEL,
                List.of(), List.of(new FieldMapping("src_0.amount", "total_amount")),
                Map.of("targetPhysicalName", "global_total", "loadStrategy", strategy,
                    "aggregations", List.of(Map.of("targetField", "total_amount", "function", "SUM", "sourceField", "src_0.amount", "distinct", false))),
                "FULL".equals(strategy) ? "table" : "incremental", typedFields(model));
            if ("FULL".equals(strategy)) {
                ModelingDbtCompiler.CompiledArtifacts artifacts = ModelingDbtCompiler.compile(projection);
                assertThat(artifacts.files().get("stg_global_total.sql")).contains("sum(src_0.amount) as total_amount").doesNotContain("group by");
                assertThat(artifacts.files().get("global_total.yml")).doesNotContain("unique", "not_null");
                assertThat(ModelingDbtCompiler.compile(model).files().get("global_total.tests.yml")).doesNotContain("unique");
            } else {
                assertThatThrownBy(() -> ModelingDbtCompiler.compile(projection)).hasMessageContaining("IMPLEMENTATION_INCREMENTAL_KEY_REQUIRED");
            }
        }
    }

    @Test
    void compilesPjmDwdModelIntoTraceableDbtArtifacts() {
        ModelingCompilerContract.CompilerModel model = PjmModelingFixture.projectNode().compilerModel();

        ModelingDbtCompiler.CompiledArtifacts artifacts = ModelingDbtCompiler.compile(model);

        assertThat(artifacts.files()).containsKeys("project_node_detail.sql", "project_node_detail.yml", "project_node_detail.tests.yml", "project_node_detail.md");
        assertThat(artifacts.files().get("project_node_detail.sql")).contains("{{ source('ods', 'ods_project_subject_domain_v2') }}");
        assertThat(artifacts.files().get("project_node_detail.yml"))
            .contains("dts_standard_element_id: \"std.project.code\"")
            .doesNotContain("description: \"数据标准 ")
            .contains("not_null");
        assertThat(artifacts.files().get("project_node_detail.tests.yml")).contains("unique").contains("project_no");
        assertThat(artifacts.files().get("project_node_detail.md")).contains("业务粒度");
    }

    @Test
    void compilesCompositeGrainTestsAcrossBothYamlPathsWithoutStringConcatenation() {
        ModelingCompilerContract.CompilerModel base = PjmModelingFixture.projectNode().compilerModel();
        ModelingCompilerContract.CompilerModel composite = new ModelingCompilerContract.CompilerModel(
            base.id(), base.layer(), base.modelType(), base.implementationMode(), base.name(),
            new ModelingCompilerContract.Grain("one row per project and month", List.of("project_no", "month_id")),
            base.standardBindings(), base.sourceRefs(), List.of("project_no", "month_id"), base.metrics(), base.revision()
        );
        ModelSpecCompilerProjection.ImplementationProjection implementation = new ModelSpecCompilerProjection.ImplementationProjection(
            composite, "tenant-a", "a".repeat(64), 3, "b".repeat(64), "model.pjm.project_node_detail",
            InputMode.PHYSICAL_ASSET, List.of(), List.of(),
            Map.of("targetPhysicalName", "project_node_detail", "loadStrategy", "FULL", "partitionFields", List.of()),
            "table", List.of("project_no", "month_id"), "plan-a", typedFields(composite)
        );

        String standaloneTests = ModelingDbtCompiler.compile(composite).files().get("project_node_detail.tests.yml");
        String runnableSchema = ModelingDbtCompiler.compile(implementation).files().get("project_node_detail.yml");

        for (String yaml : List.of(standaloneTests, runnableSchema)) {
            assertThat(yaml)
                .contains("dts_unique_combination:")
                .contains("combination_of_columns:")
                .contains("- project_no")
                .contains("- month_id")
                .doesNotContain("project_no ||", "concat(");
        }
        assertThat(standaloneTests).contains("name: project_no\n        tests:\n          - not_null")
            .contains("name: month_id\n        tests:\n          - not_null");
        assertThat(runnableSchema)
            .containsPattern("(?s)name: project_no.*?tests:\\n          - not_null")
            .containsPattern("(?s)name: month_id.*?tests:\\n          - not_null");
    }

    @Test
    void rejectsMismatchedDuplicateOrUnknownGrainKeysBeforeRendering() {
        ModelingCompilerContract.CompilerModel base = PjmModelingFixture.projectNode().compilerModel();
        ModelingCompilerContract.CompilerModel composite = new ModelingCompilerContract.CompilerModel(
            base.id(), base.layer(), base.modelType(), base.implementationMode(), base.name(),
            new ModelingCompilerContract.Grain("one row per project and month", List.of("project_no", "month_id")),
            base.standardBindings(), base.sourceRefs(), List.of("project_no", "month_id"), base.metrics(), base.revision()
        );
        ModelSpecCompilerProjection.ImplementationProjection missingKey = new ModelSpecCompilerProjection.ImplementationProjection(
            composite, "tenant-a", "a".repeat(64), 3, "b".repeat(64), "model.pjm.project_node_detail",
            InputMode.PHYSICAL_ASSET, List.of(), List.of(),
            Map.of("targetPhysicalName", "project_node_detail", "loadStrategy", "FULL", "partitionFields", List.of()),
            "table", List.of("project_no"), "plan-a", typedFields(composite)
        );
        assertThatThrownBy(() -> ModelingDbtCompiler.compile(missingKey))
            .hasMessageContaining("MODEL_IMPLEMENTATION_GRAIN_KEY_MISMATCH");
        ModelSpecCompilerProjection.ImplementationProjection duplicateKey = new ModelSpecCompilerProjection.ImplementationProjection(
            composite, "tenant-a", "a".repeat(64), 3, "b".repeat(64), "model.pjm.project_node_detail",
            InputMode.PHYSICAL_ASSET, List.of(), List.of(),
            Map.of("targetPhysicalName", "project_node_detail", "loadStrategy", "FULL", "partitionFields", List.of()),
            "table", List.of("project_no", "month_id", "month_id"), "plan-a", typedFields(composite)
        );
        assertThatThrownBy(() -> ModelingDbtCompiler.compile(duplicateKey))
            .hasMessageContaining("MODEL_IMPLEMENTATION_KEY_FIELD_INVALID");
        ModelingCompilerContract.CompilerModel duplicateGrain = new ModelingCompilerContract.CompilerModel(
            composite.id(), composite.layer(), composite.modelType(), composite.implementationMode(), composite.name(),
            new ModelingCompilerContract.Grain("invalid grain", List.of("project_no", "project_no")),
            composite.standardBindings(), composite.sourceRefs(), composite.dimensions(), composite.metrics(), composite.revision()
        );
        assertThatThrownBy(() -> ModelingDbtCompiler.compile(duplicateGrain))
            .hasMessageContaining("MODEL_IMPLEMENTATION_GRAIN_KEY_INVALID");
        ModelingCompilerContract.CompilerModel unknown = new ModelingCompilerContract.CompilerModel(
            composite.id(), composite.layer(), composite.modelType(), composite.implementationMode(), composite.name(),
            new ModelingCompilerContract.Grain("invalid grain", List.of("project_no", "missing_key")),
            composite.standardBindings(), composite.sourceRefs(), composite.dimensions(), composite.metrics(), composite.revision()
        );
        ModelSpecCompilerProjection.ImplementationProjection implementation = new ModelSpecCompilerProjection.ImplementationProjection(
            unknown, "tenant-a", "a".repeat(64), 3, "b".repeat(64), "model.pjm.project_node_detail",
            InputMode.PHYSICAL_ASSET, List.of(), List.of(),
            Map.of("targetPhysicalName", "project_node_detail", "loadStrategy", "FULL", "partitionFields", List.of()),
            "table", List.of("project_no", "missing_key"), "plan-a", typedFields(composite)
        );
        assertThatThrownBy(() -> ModelingDbtCompiler.compile(implementation))
            .hasMessageContaining("MODEL_IMPLEMENTATION_KEY_FIELD_UNKNOWN");
    }

    @Test
    void usesRefForDbtModelSourcesAndKeepsRevisionInOutputPath() {
        PjmModelingFixture.GoldenPathFixture fixture = PjmModelingFixture.goldenPath();

        ModelingDbtCompiler.CompiledArtifacts artifacts = ModelingDbtCompiler.compile(fixture.compilerModels().get(1));

        assertThat(artifacts.outputDirectory()).isEqualTo("models/dws/project_progress_monthly/v1");
        assertThat(artifacts.files().get("project_progress_monthly.sql")).contains("{{ ref('project_node_detail') }}");
        assertThat(artifacts.files().get("project_progress_monthly.sql")).doesNotContain("from project_node_detail");
    }

    @Test
    void blocksModelsWithoutGrainOrTraceableSource() {
        ModelingCompilerContract.CompilerModel base = PjmModelingFixture.projectNode().compilerModel();
        ModelingCompilerContract.CompilerModel invalid = new ModelingCompilerContract.CompilerModel(
            "invalid",
            ModelingCompilerContract.Layer.DWD,
            base.modelType(),
            base.implementationMode(),
            "invalid_model",
            new ModelingCompilerContract.Grain("", List.of()),
            base.standardBindings(),
            List.of(),
            base.dimensions(),
            base.metrics(),
            base.revision()
        );

        assertThatThrownBy(() -> ModelingDbtCompiler.compile(invalid))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("GRAIN_REQUIRED");
    }

    @Test
    void castsBlankSourceTextToNullBeforeNonTextTypes() {
        ModelingCompilerContract.CompilerModel model = PjmModelingFixture.projectNode().compilerModel();
        for (Map.Entry<String, String> cast : Map.of("date", "date", "decimal", "numeric", "timestamp", "timestamp").entrySet()) {
            ModelingDbtCompiler.CompiledArtifacts compiled = ModelingDbtCompiler.compile(
                new ModelSpecCompilerProjection.ImplementationProjection(
                    model,
                    "tenant-a",
                    "a".repeat(64),
                    3,
                    "b".repeat(64),
                    "model.pjm.project_node_detail",
                    InputMode.PHYSICAL_ASSET,
                    List.of(),
                    List.of(new FieldMapping("raw_project_no", "project_no")),
                    Map.of(
                        "targetPhysicalName", "project_node_detail",
                        "loadStrategy", "FULL",
                        "partitionFields", List.of(),
                        "casts", Map.of("project_no", cast.getKey())
                    ),
                    "table",
                    model.grain().keys(),
                    "plan-a",
                    typedFields(model)
                )
            );

            assertThat(compiled.files().get("stg_project_node_detail.sql"))
                .as("S10DC-117: \"\" in a text source must not fail the %s cast", cast.getKey())
                .contains("cast(nullif(trim(cast(raw_project_no as text)), '') as " + cast.getValue() + ") as project_no");
        }
    }

    @Test
    void normalizesBlankTextInFinalTypedProjectionWithoutAnExplicitSourceCast() {
        ModelingCompilerContract.CompilerModel base = PjmModelingFixture.projectNode().compilerModel();
        ModelingCompilerContract.CompilerModel model = new ModelingCompilerContract.CompilerModel(
            "blank-values", base.layer(), base.modelType(), base.implementationMode(), "blank_values",
            new ModelingCompilerContract.Grain("one row per project", List.of("project_no")),
            List.of(), base.sourceRefs(), List.of("project_no", "optional_value", "description"), List.of(), 1
        );
        Map<String, String> targets = Map.of(
            "date", "date",
            "timestamp", "timestamp without time zone",
            "timestamptz", "timestamp with time zone",
            "decimal(12,2)", "numeric(12,2)",
            "integer", "integer",
            "bigint", "bigint",
            "boolean", "boolean",
            "uuid", "uuid",
            "jsonb", "jsonb"
        );
        for (Map.Entry<String, String> target : targets.entrySet()) {
            ModelSpecCompilerProjection.ImplementationProjection projection = new ModelSpecCompilerProjection.ImplementationProjection(
                model, "tenant-a", "a".repeat(64), 1, "b".repeat(64), "model.dts.blank_values",
                InputMode.PHYSICAL_ASSET, List.of(),
                List.of(new FieldMapping("raw_value", "optional_value")),
                Map.of("targetPhysicalName", "blank_values", "loadStrategy", "FULL"),
                "table", model.grain().keys(), "plan-a",
                List.of(
                    new ModelSpecCompilerProjection.CompilerField("project_no", "string", false),
                    new ModelSpecCompilerProjection.CompilerField("optional_value", target.getKey(), true),
                    new ModelSpecCompilerProjection.CompilerField("description", "varchar(64)", true)
                )
            );

            ModelingDbtCompiler.CompiledArtifacts artifacts = ModelingDbtCompiler.compile(projection);

            assertThat(artifacts.files().get("blank_values.sql"))
                .as("final %s projection must accept blank source text", target.getKey())
                .contains("cast(nullif(trim(cast(optional_value as text)), '') as " + target.getValue() + ") as optional_value")
                .contains("cast(description as text) as description")
                .doesNotContain("nullif(trim(cast(description");
            assertThat(artifacts.files().get("stg_blank_values.sql"))
                .contains("raw_value as optional_value")
                .doesNotContain("nullif");
            assertThat(artifacts.files().get("blank_values.yml"))
                .contains("contract:", "enforced: true", "data_type: " + target.getValue())
                .containsPattern("(?s)name: project_no.*?tests:\\n          - not_null");
            assertThat(ModelingDbtCompiler.compile(projection).files()).isEqualTo(artifacts.files());
        }
    }

    @Test
    void compilesOrdinaryImplementationThroughADeterministicEphemeralStg() {
        ModelingCompilerContract.CompilerModel model = PjmModelingFixture.projectNode().compilerModel();
        ModelSpecCompilerProjection.ImplementationProjection implementation = new ModelSpecCompilerProjection.ImplementationProjection(
            model,
            "tenant-a",
            "a".repeat(64),
            3,
            "b".repeat(64),
            "model.pjm.project_node_detail",
            InputMode.PHYSICAL_ASSET,
            List.of(),
            List.of(new FieldMapping("raw_project_no", "project_no")),
            Map.of(
                "targetPhysicalName", "project_node_detail",
                "loadStrategy", "FULL",
                "partitionFields", List.of(),
                "casts", Map.of("project_no", "string"),
                "deduplicateBy", List.of("project_no")
            ),
            "table",
            model.grain().keys(),
            "plan-a",
            typedFields(model)
        );

        ModelingDbtCompiler.CompiledArtifacts first = ModelingDbtCompiler.compile(implementation);
        ModelingDbtCompiler.CompiledArtifacts replay = ModelingDbtCompiler.compile(implementation);

        assertThat(first.outputDirectory()).isEqualTo("models/dwd/project_node_detail/v1/i3");
        assertThat(first.files()).containsOnlyKeys(
            "stg_project_node_detail.sql",
            "project_node_detail.sql",
            "project_node_detail.yml"
        );
        assertThat(first.files()).isEqualTo(replay.files());
        assertThat(first.files().get("stg_project_node_detail.sql"))
            .startsWith("{{ config(materialized='ephemeral') }}")
            .contains("cast(raw_project_no as text) as project_no")
            .doesNotContain("left join")
            .doesNotContain("where is_deleted")
            .contains("row_number() over (partition by project_no order by project_no)");
        assertThat(first.files().get("project_node_detail.sql"))
            .contains("cast(project_no as text) as project_no")
            .contains("{{ ref('stg_project_node_detail') }}");
        assertThat(first.files().get("project_node_detail.yml"))
            .contains("tests:")
            .contains("dts_unique_combination:")
            .contains("- project_no", "- subsystem", "- node_task", "- plan_date")
            .contains("contract:")
            .contains("enforced: true")
            .contains("data_type: text")
            .contains("dts_logical_data_type: \"string\"")
            .contains("dts_standard_element_id: \"std.project.code\"")
            .doesNotContain("description: \"模型字段\"")
            .doesNotContain("description: \"数据标准 ");
    }

    @Test
    void rejectsUntrustedOrUnsupportedFieldTypeSyntax() {
        ModelingCompilerContract.CompilerModel model =
            PjmModelingFixture.projectNode().compilerModel();
        ModelSpecCompilerProjection.ImplementationProjection implementation =
            new ModelSpecCompilerProjection.ImplementationProjection(
                model,
                "tenant-a",
                "a".repeat(64),
                3,
                "b".repeat(64),
                "model.pjm.project_node_detail",
                InputMode.PHYSICAL_ASSET,
                List.of(),
                List.of(
                    new FieldMapping(
                        "raw_project_no",
                        "project_no"
                    )
                ),
                Map.of(
                    "targetPhysicalName",
                    "project_node_detail",
                    "loadStrategy",
                    "FULL",
                    "partitionFields",
                    List.of()
                ),
                "table",
                model.grain().keys(),
                "plan-a",
                typedFields(model).stream()
                    .map(field -> new ModelSpecCompilerProjection.CompilerField(
                        field.name(),
                        "project_no".equals(field.name()) ? "text); drop table catalog_dataset; --" : field.dataType(),
                        field.nullable()
                    ))
                    .toList()
            );

        assertThatThrownBy(() ->
            ModelingDbtCompiler.compile(implementation)
        )
            .isInstanceOf(
                ModelingDbtCompiler.CompileException.class
            )
            .hasMessageContaining(
                "MODEL_IMPLEMENTATION_FIELD_TYPE_UNSUPPORTED"
            );
    }

    @Test
    void rejectsIncompleteFieldTypeCoverage() {
        ModelingCompilerContract.CompilerModel model =
            PjmModelingFixture.projectNode().compilerModel();
        ModelSpecCompilerProjection.ImplementationProjection implementation =
            new ModelSpecCompilerProjection.ImplementationProjection(
                model,
                "tenant-a",
                "a".repeat(64),
                3,
                "b".repeat(64),
                "model.pjm.project_node_detail",
                InputMode.PHYSICAL_ASSET,
                List.of(),
                List.of(
                    new FieldMapping(
                        "raw_project_no",
                        "project_no"
                    )
                ),
                Map.of(
                    "targetPhysicalName",
                    "project_node_detail",
                    "loadStrategy",
                    "FULL",
                    "partitionFields",
                    List.of()
                ),
                "table",
                model.grain().keys(),
                "plan-a",
                typedFields(model).stream()
                    .filter(field -> !"delay_days".equals(field.name()))
                    .toList()
            );

        assertThatThrownBy(() ->
            ModelingDbtCompiler.compile(implementation)
        )
            .isInstanceOf(
                ModelingDbtCompiler.CompileException.class
            )
            .hasMessageContaining(
                "MODEL_IMPLEMENTATION_FIELD_TYPE_COVERAGE_INVALID"
            );
    }

    @Test
    void compilesTheRealUiSettingsThroughTheCanonicalExecutionPlan() {
        ModelingCompilerContract.CompilerModel model = new ModelingCompilerContract.CompilerModel(
            "finance-detail",
            ModelingCompilerContract.Layer.DWD,
            ModelingCompilerContract.ModelType.FACT,
            ModelingCompilerContract.ImplementationMode.DESIGNER_GENERATED,
            "finance_detail",
            new ModelingCompilerContract.Grain("one row per finance event", List.of("project_no")),
            List.of(),
            List.of(new ModelingCompilerContract.SourceRef("TABLE", "ods.finance_event", ModelingCompilerContract.Layer.ODS)),
            List.of("project_no"),
            List.of(),
            1
        );
        ModelSpecCompilerProjection.ImplementationProjection implementation = new ModelSpecCompilerProjection.ImplementationProjection(
            model,
            "tenant-a",
            "a".repeat(64),
            3,
            "b".repeat(64),
            "model.pjm.project_node_detail",
            InputMode.PHYSICAL_ASSET,
            List.of(),
            List.of(new FieldMapping("raw_project_no", "project_no")),
            Map.of(
                "targetPhysicalName", "dwd_project_node",
                "loadStrategy", "INCREMENTAL",
                "partitionFields", List.of(),
                "retentionDays", 365,
                "casts", Map.of("project_no", "string"),
                "deduplicateBy", List.of("project_no")
            ),
            "incremental",
            typedFields(model)
        );

        String sql = ModelingDbtCompiler.compile(implementation).files().get("project_node_detail.sql");

        assertThat(sql)
            .contains("materialized='incremental'")
            .contains("alias='dwd_project_node'")
            .contains("unique_key=['project_no']");
    }

    @Test
    void compilesFullViewWithoutInventingAnIncrementalKey() {
        ModelingCompilerContract.CompilerModel model = PjmModelingFixture.projectNode().compilerModel();
        ModelSpecCompilerProjection.ImplementationProjection implementation =
            new ModelSpecCompilerProjection.ImplementationProjection(
                model,
                "tenant-a",
                "a".repeat(64),
                3,
                "b".repeat(64),
                "model.pjm.project_node_detail",
                InputMode.PHYSICAL_ASSET,
                List.of(),
                List.of(new FieldMapping("raw_project_no", "project_no")),
                Map.of(
                    "targetPhysicalName", "vw_project_node_detail",
                    "loadStrategy", "FULL",
                    "partitionFields", List.of()
                ),
                "view",
                typedFields(model)
            );

        String sql = ModelingDbtCompiler.compile(implementation).files().get("project_node_detail.sql");

        assertThat(sql)
            .contains("materialized='view'")
            .contains("alias='vw_project_node_detail'")
            .doesNotContain("unique_key=");
    }

    @Test
    void projectsPinnedUpstreamModelsAsDbtRefsInTheOrdinaryStgNode() {
        ModelingCompilerContract.CompilerModel base = PjmModelingFixture.projectNode().compilerModel();
        ModelingCompilerContract.CompilerModel derived = new ModelingCompilerContract.CompilerModel(
            base.id(),
            base.layer(),
            base.modelType(),
            base.implementationMode(),
            base.name(),
            base.grain(),
            base.standardBindings(),
            List.of(new ModelingCompilerContract.SourceRef("DBT_MODEL", "upstream_finance_node", ModelingCompilerContract.Layer.DWD)),
            base.dimensions(),
            base.metrics(),
            base.revision()
        );
        ModelSpecCompilerProjection.ImplementationProjection implementation =
            new ModelSpecCompilerProjection.ImplementationProjection(
                derived,
                "tenant-a",
                "a".repeat(64),
                3,
                "b".repeat(64),
                "model.pjm.project_node_detail",
                InputMode.UPSTREAM_MODEL,
                List.of(),
                List.of(new FieldMapping("raw_project_no", "project_no")),
                Map.of(
                    "targetPhysicalName", "project_node_detail",
                    "loadStrategy", "FULL",
                    "partitionFields", List.of()
                ),
                "table",
                typedFields(derived)
            );

        String stg = ModelingDbtCompiler.compile(implementation).files().get("stg_project_node_detail.sql");

        assertThat(stg).contains("from {{ ref('upstream_finance_node') }}");
    }

    @Test
    void generatedImplementationDoesNotRequireAPhysicalSource() {
        ModelingCompilerContract.CompilerModel generated = new ModelingCompilerContract.CompilerModel(
            "calendar-day-model",
            ModelingCompilerContract.Layer.DWD,
            ModelingCompilerContract.ModelType.DIMENSION,
            ModelingCompilerContract.ImplementationMode.DESIGNER_GENERATED,
            "calendar_day",
            new ModelingCompilerContract.Grain("one row per calendar day", List.of("date_key")),
            List.of(),
            List.of(),
            List.of("full_date", "year_no", "month_no", "iso_week_no", "is_workday"),
            List.of(),
            1
        );

        ModelingDbtCompiler.CompiledArtifacts artifacts = ModelingDbtCompiler.compile(new ModelSpecCompilerProjection.ImplementationProjection(
            generated,
            "tenant-a",
            "a".repeat(64),
            1,
            "b".repeat(64),
            "model.pjm.calendar_day",
            InputMode.GENERATED,
            List.of(new GeneratedInput("DATE_DIMENSION", Map.of())),
            List.of(),
            Map.of(
                "targetPhysicalName", "calendar_day",
                "loadStrategy", "FULL",
                "partitionFields", List.of()
            ),
            "table",
            typedFields(generated)
        ));

        assertThat(artifacts.files().get("stg_calendar_day.sql"))
            .contains("generate_series(")
            .contains("date_trunc('year', current_date)::date")
            .contains("date_trunc('year', current_date) + interval '2 years - 1 day'")
            .contains("to_char(day_value, 'YYYYMMDD')::integer as date_key")
            .contains("day_value::date as full_date")
            .contains("extract(year from day_value)::integer as year_no")
            .contains("extract(month from day_value)::integer as month_no")
            .contains("extract(week from day_value)::integer as iso_week_no")
            .contains("extract(isodow from day_value)::integer between 1 and 5 as is_workday")
            .doesNotContain("current_date as generated_at");
    }

    @Test
    void rejectsUntrustedDateDimensionRangeBeforeRenderingSql() {
        ModelingCompilerContract.CompilerModel generated = new ModelingCompilerContract.CompilerModel(
            "calendar-day-model",
            ModelingCompilerContract.Layer.DWD,
            ModelingCompilerContract.ModelType.DIMENSION,
            ModelingCompilerContract.ImplementationMode.DESIGNER_GENERATED,
            "calendar_day",
            new ModelingCompilerContract.Grain("one row per calendar day", List.of("date_key")),
            List.of(),
            List.of(),
            List.of("full_date"),
            List.of(),
            1
        );
        ModelSpecCompilerProjection.ImplementationProjection implementation =
            new ModelSpecCompilerProjection.ImplementationProjection(
                generated,
                "tenant-a",
                "a".repeat(64),
                1,
                "b".repeat(64),
                "model.pjm.calendar_day",
                InputMode.GENERATED,
                List.of(new GeneratedInput("DATE_DIMENSION", Map.of("start", "2026-01-01'; drop table audit; --"))),
                List.of(),
                Map.of(
                    "targetPhysicalName", "calendar_day",
                    "loadStrategy", "FULL",
                    "partitionFields", List.of()
                ),
                "table",
                typedFields(generated)
            );

        assertThatThrownBy(() -> ModelingDbtCompiler.compile(implementation))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("DATE_DIMENSION_CONFIG_INVALID");
    }

    @Test
    void usesThePinnedTechnicalNodeNameInsteadOfTheBusinessDisplayName() {
        ModelingCompilerContract.CompilerModel base = PjmModelingFixture.projectNode().compilerModel();
        ModelingCompilerContract.CompilerModel localized = new ModelingCompilerContract.CompilerModel(
            base.id(),
            base.layer(),
            base.modelType(),
            base.implementationMode(),
            "项目节点明细",
            base.grain(),
            base.standardBindings(),
            base.sourceRefs(),
            base.dimensions(),
            base.metrics(),
            base.revision()
        );

        ModelingDbtCompiler.CompiledArtifacts artifacts = ModelingDbtCompiler.compile(new ModelSpecCompilerProjection.ImplementationProjection(
            localized,
            "tenant-a",
            "a".repeat(64),
            1,
            "b".repeat(64),
            "model.plan_123.model_456",
            InputMode.PHYSICAL_ASSET,
            List.of(),
            List.of(new FieldMapping("raw_project_no", "project_no")),
            Map.of(
                "targetPhysicalName", "model_456",
                "loadStrategy", "FULL",
                "partitionFields", List.of()
            ),
            "table",
            typedFields(localized)
        ));

        assertThat(artifacts.outputDirectory()).contains("/model_456/");
        assertThat(artifacts.files()).containsKeys("model_456.sql", "model_456.yml");
        assertThat(artifacts.files().get("model_456.yml")).contains("- name: model_456").doesNotContain("- name: 项目节点明细");
    }

    @Test
    void compilesControlledMultiInputJoinsWithStableSystemAliases() {
        ModelingCompilerContract.CompilerModel model = new ModelingCompilerContract.CompilerModel(
            "model-id",
            ModelingCompilerContract.Layer.DWD,
            ModelingCompilerContract.ModelType.FACT,
            ModelingCompilerContract.ImplementationMode.DESIGNER_GENERATED,
            "客户事实",
            new ModelingCompilerContract.Grain("one row per customer", List.of("customer_id")),
            List.of(),
            List.of(
                new ModelingCompilerContract.SourceRef("TABLE", "ods.customer", ModelingCompilerContract.Layer.ODS),
                new ModelingCompilerContract.SourceRef("TABLE", "ods.customer_status", ModelingCompilerContract.Layer.ODS)
            ),
            List.of("customer_id"),
            List.of(),
            1
        );
        ModelSpecCompilerProjection.ImplementationProjection projection = new ModelSpecCompilerProjection.ImplementationProjection(
            model,
            "tenant-a",
            "a".repeat(64),
            1,
            "b".repeat(64),
            "model.plan_123.model_456",
            InputMode.PHYSICAL_ASSET,
            List.of(),
            List.of(new FieldMapping("src_0.customer_id", "customer_id")),
            Map.of(
                "targetPhysicalName", "model_456",
                "loadStrategy", "FULL",
                "partitionFields", List.of(),
                "joins", List.of(Map.of(
                    "inputIndex", 1,
                    "type", "LEFT",
                    "leftField", "src_0.customer_id",
                    "rightField", "src_1.customer_id"
                ))
            ),
            "table",
            typedFields(model)
        );

        String sql = ModelingDbtCompiler.compile(projection).files().get("stg_model_456.sql");

        assertThat(sql)
            .contains("from source_0 src_0")
            .contains("LEFT JOIN source_1 src_1 on src_0.customer_id = src_1.customer_id");
    }

	@Test
	void compilesControlledFiltersWithoutAllowingRawSqlExpressions() {
		ModelingCompilerContract.CompilerModel model = new ModelingCompilerContract.CompilerModel(
			"model-id",
			ModelingCompilerContract.Layer.DWD,
			ModelingCompilerContract.ModelType.FACT,
			ModelingCompilerContract.ImplementationMode.DESIGNER_GENERATED,
			"项目事实",
			new ModelingCompilerContract.Grain("one row per project", List.of("project_id")),
			List.of(),
			List.of(new ModelingCompilerContract.SourceRef("TABLE", "ods.project", ModelingCompilerContract.Layer.ODS)),
			List.of("project_id", "status"),
			List.of(),
			1
		);
		ModelSpecCompilerProjection.ImplementationProjection projection = new ModelSpecCompilerProjection.ImplementationProjection(
			model,
			"tenant-a",
			"a".repeat(64),
			1,
			"b".repeat(64),
			"model.plan_123.model_456",
			InputMode.PHYSICAL_ASSET,
			List.of(),
			List.of(
				new FieldMapping("src_0.project_id", "project_id"),
				new FieldMapping("src_0.status", "status")
			),
			Map.of(
				"targetPhysicalName", "model_456",
				"loadStrategy", "FULL",
				"partitionFields", List.of(),
				"filters", List.of(
					Map.of("field", "src_0.status", "operator", "IN", "valueType", "STRING", "value", List.of("ACTIVE", "O'Reilly")),
					Map.of("field", "src_0.deleted_at", "operator", "IS_NULL", "valueType", "TIMESTAMP", "value", "")
				)
			),
			"table",
			typedFields(model)
		);

		String sql = ModelingDbtCompiler.compile(projection).files().get("stg_model_456.sql");

		assertThat(sql)
			.contains("where src_0.status in ('ACTIVE', 'O''Reilly')")
			.contains("and src_0.deleted_at is null")
			.doesNotContain("drop table");
	}

	@Test
	void compilesPinnedDimensionJoinAndControlledAggregationAtTheDeclaredGrain() {
		ModelingCompilerContract.CompilerModel model = new ModelingCompilerContract.CompilerModel(
			"model-id",
			ModelingCompilerContract.Layer.DWS,
			ModelingCompilerContract.ModelType.SUMMARY,
			ModelingCompilerContract.ImplementationMode.DESIGNER_GENERATED,
			"项目月度汇总",
			new ModelingCompilerContract.Grain("one row per project", List.of("project_id")),
			List.of(),
			List.of(
				new ModelingCompilerContract.SourceRef("DBT_MODEL", "dwd_project_fact", ModelingCompilerContract.Layer.DWD),
				new ModelingCompilerContract.SourceRef("DBT_MODEL", "dim_project", ModelingCompilerContract.Layer.DWD)
			),
			List.of("project_id", "project_name"),
			List.of("total_amount"),
			1
		);
		ModelSpecCompilerProjection.ImplementationProjection projection = new ModelSpecCompilerProjection.ImplementationProjection(
			model,
			"tenant-a",
			"a".repeat(64),
			1,
			"b".repeat(64),
			"model.plan_123.model_456",
			InputMode.UPSTREAM_MODEL,
			List.of(),
			List.of(
				new FieldMapping("src_0.project_id", "project_id"),
				new FieldMapping("src_1.project_name", "project_name"),
				new FieldMapping("src_0.amount", "total_amount")
			),
			Map.of(
				"targetPhysicalName", "model_456",
				"loadStrategy", "FULL",
				"partitionFields", List.of(),
				"joins", List.of(Map.of(
					"inputIndex", 1,
					"type", "LEFT",
					"leftField", "src_0.project_id",
					"rightField", "src_1.project_id"
				)),
				"groupBy", List.of("project_id", "project_name"),
				"aggregations", List.of(Map.of(
					"targetField", "total_amount",
					"function", "SUM",
					"sourceField", "src_0.amount",
					"distinct", false
				))
			),
			"table",
			typedFields(model)
		);

		String sql = ModelingDbtCompiler.compile(projection).files().get("stg_model_456.sql");

		assertThat(sql)
			.contains("LEFT JOIN source_1 src_1 on src_0.project_id = src_1.project_id")
			.contains("sum(src_0.amount) as total_amount")
			.contains("group by src_0.project_id, src_1.project_name");
	}

    @Test
    void rejectsFreeSqlSettingsEvenWhenAProjectionBypassesTheHttpDecoder() {
        ModelingCompilerContract.CompilerModel model = PjmModelingFixture.projectNode().compilerModel();
        ModelSpecCompilerProjection.ImplementationProjection projection = new ModelSpecCompilerProjection.ImplementationProjection(
            model,
            "tenant-a",
            "a".repeat(64),
            3,
            "b".repeat(64),
            "model.pjm.project_node_detail",
            InputMode.PHYSICAL_ASSET,
            List.of(),
            List.of(new FieldMapping("raw_project_no", "project_no")),
            Map.of("filter", "is_deleted = false"),
            "table",
            typedFields(model)
        );

        assertThatThrownBy(() -> ModelingDbtCompiler.compile(projection))
            .isInstanceOf(ModelingDbtCompiler.CompileException.class)
            .hasMessageContaining("IMPLEMENTATION_SETTING_NOT_ALLOWED");
    }

    private static List<ModelSpecCompilerProjection.CompilerField> typedFields(
        ModelingCompilerContract.CompilerModel model
    ) {
        java.util.LinkedHashSet<String> names =
            new java.util.LinkedHashSet<>();
        if (model.grain() != null) {
            names.addAll(model.grain().keys());
        }
        if (model.standardBindings() != null) {
            model
                .standardBindings()
                .stream()
                .filter(java.util.Objects::nonNull)
                .map(
                    ModelingCompilerContract.StandardBinding::fieldName
                )
                .forEach(names::add);
        }
        if (model.dimensions() != null) {
            names.addAll(model.dimensions());
        }
        if (model.metrics() != null) {
            names.addAll(model.metrics());
        }
        return names
            .stream()
            .map(name ->
                new ModelSpecCompilerProjection.CompilerField(
                    name,
                    "string",
                    false
                )
            )
            .toList();
    }
}
