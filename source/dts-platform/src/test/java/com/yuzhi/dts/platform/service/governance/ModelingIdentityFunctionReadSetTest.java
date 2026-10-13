package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.modeling.ModelingSqlReadSetGuard;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ModelingIdentityFunctionReadSetTest {
    @ParameterizedTest
    @ValueSource(strings = {"md5('project')", "chr(31)", "concat_ws(':', 'project', 'node')", "md5(concat_ws(chr(31), 'project', 'node'))"})
    void acceptsPureFunctionsUsedByImportedBusinessIdentifiers(String expression) {
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared("SELECT " + expression + " FROM allowed.asset", List.of("allowed.asset")))
            .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"md5()", "md5('a', 'b')", "chr()", "chr(31, 32)", "concat_ws()", "concat_ws(':')", "public.md5('a')", "md5((SELECT secret FROM hidden.asset))", "concat_ws(':', 'a', pg_read_file('/etc/passwd'))"})
    void rejectsInvalidAritiesQualifiedCallsAndUnsafeArguments(String expression) {
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("SELECT " + expression, List.of()))
            .isInstanceOf(ModelSpecException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"md5('project')", "chr(31)", "concat_ws(':', 'project', 'node')"})
    void keepsQualityRulesOnTheirExistingFunctionPolicy(String expression) {
        for (String sourceType : List.of("POSTGRESQL", "HIVE")) {
            assertThat(QualitySqlScopeValidator.checkScope("SELECT " + expression + " FROM allowed.asset", "allowed", "asset", sourceType).allowed()).isFalse();
        }
    }
}
