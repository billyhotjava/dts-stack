package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditActionCatalog;
import com.yuzhi.dts.common.audit.AuditStage;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.DefaultResourceLoader;

class ModelDefinitionAuditCatalogTest {
    @ParameterizedTest
    @ValueSource(strings={"MODELING_DEFINITION_PUBLISH","MODELING_DEFINITION_WITHDRAW"})
    void definitionActionsResolveToTheExistingModelDefinitionAuditCategory(String code) {
        var catalog=new AuditActionCatalog(new ObjectMapper(),new DefaultResourceLoader(),
            "classpath:/config/audit-action-catalog.json",false,"","",".sig");
        var action=catalog.findByCode(code).orElseThrow();
        assertThat(action.getModuleKey()).isEqualTo("modeling");
        assertThat(action.getEntryKey()).isEqualTo("modeling.model-spec");
        assertThat(action.getDisplay()).isEqualTo(code.endsWith("WITHDRAW") ? "撤回模型定义发布" : "发布模型定义");
        assertThat(action.isStageSupported(AuditStage.SUCCESS)).isTrue();
    }
}
