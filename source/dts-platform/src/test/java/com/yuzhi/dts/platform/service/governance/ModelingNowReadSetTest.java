package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.modeling.ModelingSqlReadSetGuard;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ModelingNowReadSetTest {
    @ParameterizedTest
    @ValueSource(strings = {"now()", "NOW()", "coalesce(now(), CURRENT_TIMESTAMP)"})
    void acceptsReadOnlyBuildTimestampsWithoutLosingDeclaredSources(String expression) {
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared(
            "WITH stg AS (SELECT * FROM {{ ref('stg_pm__budget_v2') }}) SELECT " + expression + " AS etl_time FROM stg",
            List.of()
        )).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"now(1)", "now((SELECT secret FROM hidden.asset))", "public.now()", "pg_sleep(1)", "nextval('secret_seq')"})
    void rejectsOverloadsQualifiedFunctionsAndUnsafeFunctions(String expression) {
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("SELECT " + expression, List.of()))
            .isInstanceOf(ModelSpecException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SELECT now() FROM hidden.asset", "SELECT now(), (SELECT secret FROM hidden.asset) FROM allowed.asset"})
    void stillRejectsEveryUndeclaredRead(String sql) {
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared(sql, List.of("allowed.asset")))
            .isInstanceOf(ModelSpecException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"POSTGRESQL", "HIVE"})
    void doesNotExpandTheQualityRuleFunctionPolicy(String sourceType) {
        assertThat(QualitySqlScopeValidator.checkScope("SELECT now() FROM allowed.asset", "allowed", "asset", sourceType).allowed()).isFalse();
    }
}
