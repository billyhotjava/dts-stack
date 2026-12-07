package com.yuzhi.dts.mdm.service;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.DATE;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.DECIMAL;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.STRING;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Reference.ORGANIZATION;

import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Field;
import java.util.List;

/** Core identity templates based on the supplier and contract delivery dictionaries. */
public final class MdmObjectTemplates {

    private static final List<Template> TEMPLATES = List.of(
        new Template("MDM_SUPPLIER", "供应商档案", new Definition(
            "供应商档案", "供应商身份及归口部门", "supplier_code", List.of(
                new Field("supplier_code", "供应商统一编码", STRING, 64, true, null, List.of(), "统一社会信用代码或院所合格供方编码"),
                new Field("supplier_name", "供应商规范名称", STRING, 256, true, null, List.of(), null),
                new Field("resp_dept_code", "归口责任部门编码", STRING, 64, true, ORGANIZATION, List.of(), null),
                new Field("supplier_grade_code", "履约评价等级", STRING, 32, false, null,
                    List.of("SG-A", "SG-B", "SG-C", "SG-D", "SG-BLACKLIST"), null),
                new Field("supplier_risk_code", "履约风险等级", STRING, 32, false, null,
                    List.of("SR-NORMAL", "SR-WATCH", "SR-WARN", "SR-SUSPEND"), null)
            ), "INTERNAL"
        )),
        new Template("MDM_CONTRACT", "合同档案", new Definition(
            "合同档案", "合同跟踪编码、签订状态及归口部门", "contract_req_code", List.of(
                new Field("contract_req_code", "合同申请跟踪单号", STRING, 64, true, null, List.of(), null),
                new Field("contract_no", "正式合同编号", STRING, 64, false, null, List.of(), "已签订或归档时填写正式合同编号"),
                new Field("contract_name", "合同名称", STRING, 256, true, null, List.of(), null),
                new Field("contract_type_code", "合同类型", STRING, 32, true, null,
                    List.of("CT-PURCHASE", "CT-OUTSOURCE", "CT-TECH_SERVICE", "CT-FRAMEWORK", "CT-OTHER"), null),
                new Field("signing_stage_code", "签订阶段", STRING, 32, true, null,
                    List.of("SS-INIT", "SS-REVIEW", "SS-APPROVING", "SS-SIGNED", "SS-ARCHIVED", "SS-TERMINATED"), null),
                new Field("resp_dept_code", "责任部门编码", STRING, 64, true, ORGANIZATION, List.of(), null),
                new Field("actual_sign_date", "实际签订日", DATE, null, false, null, List.of(), null),
                new Field("signed_amount_wan", "合同签订金额（万元）", DECIMAL, null, false, null, List.of(), null)
            ), "SECRET"
        ))
    );

    private MdmObjectTemplates() {}

    public static List<Template> businessTemplates() {
        return TEMPLATES;
    }

    public record Template(String objectCode, String name, Definition definition) {}
}
