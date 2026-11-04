package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class OdsBlockerTextTest {
    @Test void fieldCodesNameTheField() {
        assertThat(OdsBlockerText.text("ODS_EXTRA_COLUMN:remark")).isEqualTo("实际表多出字段 remark，模型里没有声明");
        assertThat(OdsBlockerText.text("ODS_COLUMN_TYPE_UNSUPPORTED:amount")).contains("字段 amount");
    }
    @Test void everyStaleCodeSharesOneMessage() {
        assertThat(OdsBlockerText.texts(List.of("ODS_SCHEMA_PREVIEW_STALE","ODS_DEFINITION_PREVIEW_STALE","ODS_EXECUTION_TARGET_CHANGED")))
            .containsOnly(OdsBlockerText.RECHECK);
        assertThat(OdsBlockerText.text("ODS_PHYSICAL_OBJECT_CHANGED")).isNotEqualTo(OdsBlockerText.RECHECK);
    }
    @Test void unknownCodesFallBackToAStructureHint() {
        assertThat(OdsBlockerText.text("ODS_SOMETHING_NEW")).isEqualTo("字段结构不兼容，请核对下方声明与实际结构");
    }
}
