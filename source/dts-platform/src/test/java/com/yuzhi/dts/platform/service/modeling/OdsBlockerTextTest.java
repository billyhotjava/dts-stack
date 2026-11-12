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
    @Test void dependencyCodesNameTheObjects() {
        assertThat(OdsBlockerText.text("ODS_TARGET_DEPENDENCIES_REQUIRE_REVIEW:MATERIALIZED_VIEW:pm.mv;FOREIGN_KEY:pm.child;+2"))
            .isEqualTo("以下对象依赖这张表，需人工核对后再改结构：物化视图 pm.mv、外键所在表 pm.child，另有 2 个");
        assertThat(OdsBlockerText.text("ODS_TARGET_DEPENDENCIES_REQUIRE_REVIEW:VIEW_IN_USE:pm.v;CONSTRAINT:ck_x;dependent_view"))
            .isEqualTo("以下对象依赖这张表，需人工核对后再改结构：被其他对象引用的视图 pm.v、约束 ck_x、dependent_view");
        assertThat(OdsBlockerText.text("ODS_VIEW_REBUILD_FAILED")).contains("已全部撤回");
        assertThat(OdsBlockerText.text("ODS_TARGET_DEPENDENCIES_REQUIRE_REVIEW")).isEqualTo("有视图或其他对象依赖这张表，需人工核对后再改结构");
    }
}
