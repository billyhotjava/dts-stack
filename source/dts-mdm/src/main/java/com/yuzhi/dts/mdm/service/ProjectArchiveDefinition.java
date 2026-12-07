package com.yuzhi.dts.mdm.service;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.BOOLEAN;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.DATE;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.STRING;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.PROJECT_ARCHIVE;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Reference.ORGANIZATION;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Reference.PERSON;

import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Field;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Reference;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class ProjectArchiveDefinition {

    private static final String BUSINESS_KEY = "project_no";
    private static final Pattern FIELD_CODE = Pattern.compile("[a-z][a-z0-9_]{0,63}");
    private static final List<String> CLASSIFICATIONS = Arrays.stream(DataSecurityLevel.values()).map(DataSecurityLevel::code).toList();

    // Project data dictionary from the delivery documentation, section 6.3. Contains only field definitions.
    static final Definition TEMPLATE = new Definition(
        "项目档案",
        "科研和型号项目的统一档案定义",
        BUSINESS_KEY,
        List.of(
            new Field(BUSINESS_KEY, "项目编号", STRING, 64, true, null, List.of(), "科研或型号项目的唯一编号，使用 ASCII 编码"),
            new Field("project_model", "科研事业型号或项目名称", STRING, 256, true, null, List.of(), "项目标准名称或型号简称"),
            new Field("project_attribute", "项目类别", STRING, 64, false, null, List.of(), null),
            new Field("channel", "经费渠道", STRING, 64, false, null, List.of(), "按财务科研经费渠道标准填写"),
            new Field("is_major_project", "是否重大项目", BOOLEAN, null, true, null, List.of(), null),
            new Field("resp_dept_code", "主责部门编码", STRING, 64, true, ORGANIZATION, List.of(), "关联组织主数据的部门编码"),
            new Field("project_manager_code", "项目经理工号", STRING, 64, false, PERSON, List.of(), "关联人员主数据"),
            new Field("institute_leader_code", "分管所领导工号", STRING, 64, false, PERSON, List.of(), "关联人员主数据"),
            new Field("client_unit", "委托单位", STRING, 256, false, null, List.of(), "外部委托单位的标准全称"),
            new Field("cycle_start_date", "研制开始日期", DATE, null, false, null, List.of(), null),
            new Field("cycle_end_date", "研制结束日期", DATE, null, false, null, List.of(), "研制结束日期应等于或晚于开始日期"),
            new Field(
                "project_phase_code",
                "项目阶段",
                STRING,
                32,
                true,
                null,
                List.of("NOT_STARTED", "ACTIVE", "CLOSED_THIS_YEAR", "CLOSED_PRIOR_YEAR", "UNKNOWN"),
                null
            ),
            new Field("classification", "项目数据密级", STRING, 32, true, null, CLASSIFICATIONS, "使用平台密级字典编码")
        )
    );

    private ProjectArchiveDefinition() {}

    static Definition validate(String objectCode, Definition definition) {
        if (definition == null || definition.fields() == null || definition.fields().isEmpty() || definition.fields().size() > 100) {
            throw invalid("请填写 1 至 100 个字段");
        }
        String name = requiredText(definition.name(), 120, "对象名称");
        String description = optionalText(definition.description(), 1000, "对象说明");
        boolean project = PROJECT_ARCHIVE.equals(objectCode);
        String businessKey = definition.businessKey();
        if (project && !BUSINESS_KEY.equals(businessKey)) {
            throw invalid("项目档案的业务主键须为 project_no");
        }
        Map<String, Field> fields = new LinkedHashMap<>();
        for (Field rawField : definition.fields()) {
            Field field = validateField(rawField);
            if (fields.putIfAbsent(field.code(), field) != null) {
                throw invalid("字段编码重复：" + field.code());
            }
        }
        Field key = fields.get(businessKey);
        if (key == null || key.dataType() != STRING || !key.required() || key.reference() != null || "classification".equals(businessKey)) {
            throw invalid("业务主键须为必填文本字段，不可使用密级字段或引用字段");
        }
        if (key.maxLength() == null || key.maxLength() > 64 || !key.allowedValues().isEmpty()) {
            throw invalid("业务主键长度须为 1 至 64，且不可限制为固定枚举值");
        }
        if (project) {
            requireCoreField(fields, "project_model", null);
            requireCoreField(fields, "resp_dept_code", ORGANIZATION);
            requireCoreField(fields, "classification", null);
        }
        Field classification = fields.get("classification");
        if (classification != null && (classification.dataType() != STRING || classification.reference() != null ||
            (classification.maxLength() != null && classification.maxLength() < "CONFIDENTIAL".length()) ||
            (project && classification.allowedValues().isEmpty()) || !CLASSIFICATIONS.containsAll(classification.allowedValues()))) {
            throw invalid("数据密级须使用平台密级字典编码");
        }
        DataSecurityLevel minimum = minimumLevel(objectCode, definition);
        DataSecurityLevel baseline = project ? DataSecurityLevel.SECRET : DataSecurityLevel.INTERNAL;
        if (minimum == null || minimum.number() < baseline.number()) {
            throw invalid("对象最低密级须使用平台标准，且至少为" + baseline.labelZh());
        }
        if (classification != null && !classification.allowedValues().isEmpty() &&
            classification.allowedValues().stream().map(DataSecurityLevel::parse).noneMatch(level -> level.number() >= minimum.number())) {
            throw invalid("密级字段至少需要一个符合对象最低密级的选项");
        }
        String configuredMinimum = optionalText(definition.minimumClassification(), 32, "最低密级");
        return new Definition(name, description, businessKey, List.copyOf(fields.values()), configuredMinimum == null ? null : minimum.code());
    }

    static void requireCompatible(String objectCode, Definition previous, Definition candidate) {
        if (!previous.businessKey().equals(candidate.businessKey())) {
            throw incompatible(previous.businessKey());
        }
        if (minimumLevel(objectCode, previous) != minimumLevel(objectCode, candidate)) {
            throw MdmApiException.conflict("MDM_OBJECT_INCOMPATIBLE_DEFINITION", "已发布对象的最低密级需通过定密变更流程调整");
        }
        Map<String, Field> candidateFields = new HashMap<>();
        for (Field field : candidate.fields()) {
            candidateFields.put(field.code(), field);
        }
        for (Field old : previous.fields()) {
            Field next = candidateFields.remove(old.code());
            if (next == null || old.dataType() != next.dataType() || old.reference() != next.reference()) {
                throw incompatible(old.code());
            }
            boolean lengthNarrowed = next.maxLength() != null && (old.maxLength() == null || next.maxLength() < old.maxLength());
            boolean valuesNarrowed = !next.allowedValues().isEmpty() &&
                (old.allowedValues().isEmpty() || !next.allowedValues().containsAll(old.allowedValues()));
            if (lengthNarrowed || valuesNarrowed || (!old.required() && next.required())) {
                throw incompatible(old.code());
            }
        }
        for (Field added : candidateFields.values()) {
            if (added.required()) {
                throw incompatible(added.code());
            }
        }
    }

    private static DataSecurityLevel minimumLevel(String objectCode, Definition definition) {
        if (definition.minimumClassification() == null || definition.minimumClassification().isBlank()) {
            return PROJECT_ARCHIVE.equals(objectCode) ? DataSecurityLevel.SECRET : DataSecurityLevel.INTERNAL;
        }
        return DataSecurityLevel.parse(definition.minimumClassification());
    }

    static String optionalText(String value, int limit, String label) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.strip();
        if (normalized.length() > limit || normalized.indexOf('\0') >= 0) {
            throw invalid(label + "无效，长度须在 " + limit + " 字符以内");
        }
        return normalized;
    }

    private static Field validateField(Field field) {
        if (field == null || field.code() == null || !FIELD_CODE.matcher(field.code()).matches()) {
            throw invalid("字段编码须以小写字母开头，最多 64 个小写英文字母、数字或下划线");
        }
        if (field.dataType() == null || field.required() == null) {
            throw invalid("请选择字段类型及是否必填：" + field.code());
        }
        Integer maxLength = field.maxLength();
        if (maxLength != null && (field.dataType() != STRING || maxLength < 1 || maxLength > 4096)) {
            throw invalid("文本字段最大长度须为 1 至 4096：" + field.code());
        }
        List<String> allowed = field.allowedValues() == null ? List.of() : field.allowedValues();
        if (allowed.size() > 100 || (field.dataType() != STRING && (field.reference() != null || !allowed.isEmpty()))) {
            throw invalid("引用和枚举仅适用于文本字段，枚举值最多 100 项：" + field.code());
        }
        if (field.reference() != null && !allowed.isEmpty()) {
            throw invalid("请选择引用关系或枚举值中的一种：" + field.code());
        }
        int valueLimit = maxLength == null ? 256 : Math.min(maxLength, 256);
        Set<String> normalizedValues = new LinkedHashSet<>(allowed.size());
        for (String value : allowed) {
            String normalized = requiredText(value, valueLimit, "枚举值");
            if (!normalizedValues.add(normalized)) {
                throw invalid("枚举值重复：" + field.code());
            }
        }
        return new Field(
            field.code(),
            requiredText(field.label(), 120, "字段名称"),
            field.dataType(),
            maxLength,
            field.required(),
            field.reference(),
            List.copyOf(normalizedValues),
            optionalText(field.description(), 1000, "字段说明")
        );
    }

    private static Field requireCoreField(Map<String, Field> fields, String code, Reference reference) {
        Field field = fields.get(code);
        if (field == null || field.dataType() != STRING || !field.required() || field.reference() != reference) {
            throw invalid("请按项目档案字段字典设置必填字段：" + code);
        }
        return field;
    }

    private static String requiredText(String value, int limit, String label) {
        String normalized = optionalText(value, limit, label);
        if (normalized == null) {
            throw invalid("请填写" + label);
        }
        return normalized;
    }

    private static MdmApiException incompatible(String fieldCode) {
        return MdmApiException.conflict("MDM_OBJECT_INCOMPATIBLE_DEFINITION", "字段变更与生效版本不兼容：" + fieldCode);
    }

    private static MdmApiException invalid(String message) {
        return MdmApiException.badRequest("MDM_OBJECT_INVALID_DEFINITION", message);
    }
}
