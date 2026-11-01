package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ModelingJsonArrayReadSetTest {
    @Test
    void qualityTemplatesKeepTheirOwnFunctionAllowlist() {
        assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(
            "select json_build_array(id) from ods.patents", "ods", "patents", "POSTGRESQL")).isFalse();
    }
}
