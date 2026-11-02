package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationSourceAvailabilityGuard.PinnedSourceDefinition;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelingSqlReadSetGuardTest {
    @Test void acceptsOnlyDeclaredPhysicalRelationsIncludingCteAndNestedQueries() {
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared("with a as (select id from ods.orders) select count(*) from a where id in (select id from ods.orders)", List.of("ods.orders"))).doesNotThrowAnyException();
    }
    @Test void acceptsStaticDbtReferencesAndInertConfiguration() {
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared("{{ config(materialized='table') }} select x.id from {{ ref('orders') }} x join {{ source('raw','items') }} y on x.id=y.id", List.of())).doesNotThrowAnyException();
    }
    @Test void detectsForeignRelationInsideNestedQueryOrUnion() {
        for (String sql : List.of("select id from ods.orders union all select id from secret.payroll", "select id from ods.orders where id in (select id from secret.payroll)", "with a as (select id from secret.payroll) select * from a"))
            assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared(sql, List.of("ods.orders"))).isInstanceOf(ModelSpecException.class);
    }
    @Test void rejectsDynamicReferencesWritesFunctionsAndUnqualifiedPhysicalAliases() {
        for (String sql : List.of("select * from {{ ref(var('table')) }}", "delete from ods.orders", "select * into copied from ods.orders", "select pg_read_file('/etc/passwd') from ods.orders", "select * from orders", "{{ config(post_hook='delete from x') }} select * from {{ ref('orders') }}", "select * from ods.orders;select * from ods.orders"))
            assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared(sql,List.of("ods.orders"))).isInstanceOf(ModelSpecException.class);
    }
    @Test void cannotGuessInternalPlaceholderOrBorrowCaseSensitiveNames() {
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("select * from {{ ref('orders') }} join f9_declared_reference_0 x on 1=1",List.of())).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("select * from ods.\"ORDERS\"",List.of("ods.orders"))).isInstanceOf(ModelSpecException.class);
    }
    @Test void acceptsGeneratedLiteralMetadataAndColumnsButRejectsExecutableConfiguration() {
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared("{{ config(materialized='dts_schema_only', tags=['generated'], meta={'revision':1, 'modelSpecId':'abc'}, dts_columns=[{'name':'id','nullable':False,'data_type':'bigint'}], dts_primary_keys=['id']) }} select cast(null as bigint) as id", List.of())).doesNotThrowAnyException();
        for (String config : List.of("pre_hook='delete from secret'", "meta=env_var('SECRET')", "tags=['{{ run_query(1) }}']")) {
            assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("{{ config(" + config + ") }} select 1", List.of())).isInstanceOf(ModelSpecException.class);
        }
    }
    @Test void acceptsCompilerDateDimensionAndDeduplicationWithoutHidingNestedSources() {
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared("select to_char(day_value,'YYYYMMDD')::integer, extract(year from day_value) from generate_series(date '2025-01-01',date '2025-12-31',interval '1 day') as calendar(day_value)",List.of())).doesNotThrowAnyException();
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared("select row_number() over(partition by id order by id) as n from ods.orders",List.of("ods.orders"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("select row_number() over(order by (select id from secret.payroll)) from ods.orders",List.of("ods.orders"))).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("select * from generate_series(1,(select id from secret.payroll))",List.of())).isInstanceOf(ModelSpecException.class);
    }

    private static final String NULLIF = "{% macro nullif_placeholder(expr) -%}\n(case when {{ expr }} is null then null else nullif(btrim(regexp_replace(cast({{ expr }} as text), '[\\u00A0]', '', 'g')), '') end)\n{%- endmacro %}";
    private static final String NUMERIC = "{% macro parse_numeric_safe(expr) -%}\n(case when translate({{ nullif_placeholder(expr) }}, '０', '0') ~ '^-?[0-9]+$' then {{ nullif_placeholder(expr) }}::double precision::numeric else null end)\n{%- endmacro %}";
    private static final String DATE = "{% macro parse_date_safe(expr) -%}\npublic.dts_try_to_date(cast({{ nullif_placeholder(expr) }} as text))\n{%- endmacro %}";
    private static final String STG = "{{ config(materialized='view', tags=['stg']) }}\nselect {{ nullif_placeholder(\"o.project_no\") }} as project_no, {{ parse_numeric_safe('o.amount') }}::numeric as amount, {{ parse_date_safe(\"o.plan_date\") }} as plan_date from {{ source('pm_ods_v2', 'budget_v2') }} o";
    private static void requireArtifacts(String... pathAndContent) {
        List<CandidateArtifact> artifacts = new ArrayList<>();
        for (int i = 0; i < pathAndContent.length; i += 2) artifacts.add(new CandidateArtifact(pathAndContent[i], "x", pathAndContent[i + 1]));
        ModelingSqlReadSetGuard.requireArtifacts(List.of(new CandidateArtifactEntry(UUID.randomUUID(), 1, "m", 1, "i", "model.p.stg", artifacts)),
            List.of(new PinnedSourceDefinition(UUID.randomUUID(), "v1", "pm_ods_v2", "public", "ods_budget_v2")));
    }
    @Test void expandsPackageExpressionMacrosBeforeVerifyingTheReadSet() {
        assertThatCode(() -> requireArtifacts("macros/nullif_placeholder.sql", NULLIF, "macros/parse_numeric_safe.sql", NUMERIC, "macros/parse_date_safe.sql", DATE, "models/stg/stg_budget.sql", STG)).doesNotThrowAnyException();
    }
    @Test void identicalMacroCopiesFromSeveralModelsCountOnceButDivergingCopiesAreRejected() {
        List<CandidateArtifact> first = List.of(new CandidateArtifact("macros/nullif_placeholder.sql", "x", NULLIF), new CandidateArtifact("models/a.sql", "x", "select {{ nullif_placeholder('o.a') }} from {{ source('pm_ods_v2', 'budget_v2') }} o"));
        List<CandidateArtifact> second = List.of(new CandidateArtifact("macros/nullif_placeholder.sql", "x", NULLIF), new CandidateArtifact("models/b.sql", "x", "select 1"));
        var sources = List.of(new PinnedSourceDefinition(UUID.randomUUID(), "v1", "pm_ods_v2", "public", "ods_budget_v2"));
        assertThatCode(() -> ModelingSqlReadSetGuard.requireArtifacts(List.of(new CandidateArtifactEntry(UUID.randomUUID(), 1, "m", 1, "i", "model.p.a", first), new CandidateArtifactEntry(UUID.randomUUID(), 1, "m", 1, "i", "model.p.b", second)), sources)).doesNotThrowAnyException();
        List<CandidateArtifact> diverging = List.of(new CandidateArtifact("macros/nullif_placeholder.sql", "x", NULLIF.replace("btrim", "trim")), new CandidateArtifact("models/b.sql", "x", "select 1"));
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireArtifacts(List.of(new CandidateArtifactEntry(UUID.randomUUID(), 1, "m", 1, "i", "model.p.a", first), new CandidateArtifactEntry(UUID.randomUUID(), 1, "m", 1, "i", "model.p.b", diverging)), sources)).isInstanceOf(ModelSpecException.class);
    }
    @Test void macroExpansionCannotHideAForeignRelationOrUseDynamicJinja() {
        String leak = "{% macro lookup(expr) -%}(select max(salary) from secret.payroll where id = {{ expr }}){%- endmacro %}";
        for (String[] scope : List.of(
            new String[] { "macros/lookup.sql", leak, "models/a.sql", "select {{ lookup('o.id') }} from {{ source('pm_ods_v2', 'budget_v2') }} o" },
            new String[] { "macros/nullif_placeholder.sql", NULLIF, "models/a.sql", "select {{ nullif_placeholder('(select max(x) from secret.payroll)') }}" },
            new String[] { "macros/run.sql", "{% macro run(expr) -%}{{ run_query(expr) }}{%- endmacro %}", "models/a.sql", "select 1" },
            new String[] { "macros/cond.sql", "{% macro cond(expr) -%}{% if expr %}{{ expr }}{% endif %}{%- endmacro %}", "models/a.sql", "select 1" },
            new String[] { "macros/var.sql", "{% macro pick(expr) -%}{{ var('t') }}{%- endmacro %}", "models/a.sql", "select {{ pick('x') }}" },
            new String[] { "macros/nullif_placeholder.sql", NULLIF, "models/a.sql", "select {{ nullif_placeholder(var('c')) }} from {{ source('pm_ods_v2', 'budget_v2') }}" },
            new String[] { "macros/nullif_placeholder.sql", NULLIF, "models/a.sql", "select {{ nullif_placeholder('{{ x }}') }}" },
            new String[] { "macros/schema.sql", "{% macro generate_schema_name(custom_schema_name, node) -%}secret{%- endmacro %}", "models/a.sql", "select 1" },
            new String[] { "macros/hook.sql", "{% macro ensure_date_helpers() %}drop table secret.payroll{% endmacro %}", "models/a.sql", "select 1" },
            new String[] { "macros/loop.sql", "{% macro a(x) -%}{{ b(x) }}{%- endmacro %}{% macro b(x) -%}{{ a(x) }}{%- endmacro %}", "models/a.sql", "select {{ a('1') }}" },
            new String[] { "macros/extra.sql", NULLIF + "\nselect 1", "models/a.sql", "select 1" }))
            assertThatThrownBy(() -> requireArtifacts(scope)).isInstanceOf(ModelSpecException.class);
    }
    @Test void modelPolicyAcceptsStringCleaningAndOnlyThePlatformDateHelper() {
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared("select translate(regexp_replace(replace(o.a, ',', ''), '[%]', '', 'g'), '０', '0')::double precision, public.dts_try_to_date(o.d) from ods.orders o", List.of("ods.orders"))).doesNotThrowAnyException();
        for (String sql : List.of("select public.dts_try_to_date(o.d, 'x') from ods.orders o", "select public.pg_read_file(o.d) from ods.orders o", "select other.dts_try_to_date(o.d) from ods.orders o", "select public.dts_try_to_date((select max(d) from secret.payroll)) from ods.orders o"))
            assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared(sql, List.of("ods.orders"))).isInstanceOf(ModelSpecException.class);
    }

    @Test void previewReportsTextProblemsPerModelButLeavesSourcePinsToDispatch() {
        java.util.UUID good = java.util.UUID.randomUUID(), bad = java.util.UUID.randomUUID(), undeclared = java.util.UUID.randomUUID();
        var problems = ModelingSqlReadSetGuard.syntaxProblems(List.of(
            entry(good, "models/good.sql", "select {{ nullif_placeholder('o.a') }} from {{ source('pm_ods_v2', 'budget_v2') }} o"),
            entry(bad, "models/bad.sql", "select pg_read_file('x') from {{ ref('good') }}"),
            entry(undeclared, "models/other.sql", "select o.code from ods.secret o"),
            new CandidateArtifactEntry(java.util.UUID.randomUUID(), 1, "c", 1, "c", "macros",
                List.of(new CandidateArtifact("macros/nullif_placeholder.sql", "c", NULLIF)))
        ));
        assertThat(problems).singleElement().satisfies(problem -> {
            assertThat(problem.modelSpecId()).isEqualTo(bad);
            assertThat(problem.message()).contains("函数 pg_read_file").contains("models/bad.sql").doesNotContain("f9_declared_");
        });
        assertThat(ModelingSqlReadSetGuard.syntaxProblems(List.of(entry(good, "models/m.sql", "select {{ missing_macro('x') }} from {{ ref('a') }}")))).isEmpty();
    }
    private static CandidateArtifactEntry entry(java.util.UUID id, String path, String sql) {
        return new CandidateArtifactEntry(id, 1, "c", 1, "c", "model." + id, List.of(new CandidateArtifact(path, "c", sql)));
    }
    @Test void denialsNameTheConcreteReason() {
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("select o.code from ods.orders o join ods.secret s on s.id = o.id", List.of("ods.orders")))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("未声明的表 ods.secret");
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("select pg_read_file('x') from ods.orders o", List.of("ods.orders")))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("函数 pg_read_file");
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("{% if true %}select 1 from ods.orders{% endif %}", List.of("ods.orders")))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("Jinja");
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("{{ config(post_hook='drop table x') }} select o.code from ods.orders o", List.of("ods.orders")))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("post_hook");
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("select from where", List.of("ods.orders")))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("无法解析")
            .extracting(failure -> ((ModelSpecException) failure).code()).isEqualTo("MODELING_SOURCE_READ_SET_UNVERIFIABLE");
    }
    @Test void sizedCastTypesKeepTheReadSetVerifiable() {
        // Generated schema-only ODS models and dbt projects declare lengths and precisions on their casts (S106 EQP/PJM).
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared("{{ config(materialized='dts_schema_only') }} select cast(null as bigint) as id, cast(null as varchar(500)) as name, cast(null as numeric(18,2)) as amount where false", List.of())).doesNotThrowAnyException();
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared("select o.code::varchar(64), cast(o.amount as decimal(38, 4)) from ods.orders o", List.of("ods.orders"))).doesNotThrowAnyException();
        for (String sql : List.of("select cast(o.code as varchar(max)) from ods.orders o", "select cast(o.code as varchar(1, 2, 3)) from ods.orders o",
            "select cast(o.code as custom_type(10)) from ods.orders o", "select cast((select max(salary) from secret.payroll) as varchar(10)) from ods.orders o"))
            assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared(sql, List.of("ods.orders"))).isInstanceOf(ModelSpecException.class);
    }
    private static final String PARSE_DATES = "{% macro eqp_parse_date(expr) -%}\npublic.dts_try_to_date(cast({{ nullif_placeholder(expr) }} as text))\n{%- endmacro %}\n\n"
        + "{% macro eqp_parse_ratio(expr) -%}\nround({{ parse_numeric_safe(expr) }} * 100, 2)\n{%- endmacro %}";
    @Test void anUnusedMacroCallingAMacroOutsideTheScopeDoesNotRejectItsFile() {
        // A file defines two macros; this model reaches only the first, so the second's callee is not in its closure.
        String stg = "select {{ eqp_parse_date('o.plan_date') }} as plan_date from {{ source('pm_ods_v2', 'budget_v2') }} o";
        assertThatCode(() -> requireArtifacts("macros/nullif_placeholder.sql", NULLIF, "macros/eqp_parse_date.sql", PARSE_DATES, "models/stg/stg_plan.sql", stg)).doesNotThrowAnyException();
        String usesIncomplete = "select {{ eqp_parse_ratio('o.ratio') }} as ratio from {{ source('pm_ods_v2', 'budget_v2') }} o";
        assertThatThrownBy(() -> requireArtifacts("macros/nullif_placeholder.sql", NULLIF, "macros/eqp_parse_date.sql", PARSE_DATES, "models/stg/stg_plan.sql", usesIncomplete)).isInstanceOf(ModelSpecException.class);
        String unsafeCallee = "{% macro wrapper(expr) -%}{{ run_query(expr) }}{%- endmacro %}";
        assertThatThrownBy(() -> requireArtifacts("macros/nullif_placeholder.sql", NULLIF, "macros/wrapper.sql", unsafeCallee, "models/stg/stg_plan.sql", stg.replace("eqp_parse_date", "nullif_placeholder"))).isInstanceOf(ModelSpecException.class);
    }

    @Test
    void largeStagingSqlGetsTheModelingParseBudgetWhileATimeoutStillDenies() {
        // Shape of an imported staging model: one wide projection of CASE expressions over a single declared source.
        StringBuilder sql = new StringBuilder("select ");
        for (int column = 0; column < 600; column++) {
            if (column > 0) sql.append(",\n");
            sql.append("case when nullif(trim(c").append(column).append("), '') ~ '^[0-9]{8}$' then to_date(c")
                .append(column).append(", 'YYYYMMDD') else null end as d").append(column);
        }
        sql.append("\nfrom ods.wide_source");

        assertThat(com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator.modelingReadTables(sql.toString(), ModelingSqlReadSetGuard.PARSE_TIMEOUT_MILLIS))
            .containsExactly("ods.wide_source");
        assertThatThrownBy(() -> com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator.modelingReadTables(sql.toString(), 1))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(ModelingSqlReadSetGuard.PARSE_TIMEOUT_MILLIS).isGreaterThan(2_000);
    }
}
