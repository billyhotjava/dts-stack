package com.yuzhi.dts.mdm.service;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.DECIMAL;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.STRING;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Operator.EQ;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Operator.IN;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Operator.NOT_EMPTY;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Reference.ORGANIZATION;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.RuleType.COMPARE;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.RuleType.UNIQUE_WHEN;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.google.re2j.PatternSyntaxException;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.CodeRule;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Condition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Field;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Operator;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Rule;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

final class ObjectDefinitionValidator {

    private static final Pattern FIELD_CODE = Pattern.compile("[a-z][a-z0-9_]{0,63}");
    private static final Pattern CODE_PREFIX = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/-]{0,62}");
    private static final List<String> CLASSIFICATIONS = Arrays.stream(DataSecurityLevel.values()).map(DataSecurityLevel::code).toList();
    private static final Set<Operator> CONDITION_OPERATORS = Set.of(EQ, IN, NOT_EMPTY);

    private ObjectDefinitionValidator() {}

    static Definition validate(Definition definition) {
        if (definition == null || definition.fields() == null || definition.fields().isEmpty() || definition.fields().size() > 100) {
            throw invalid("请填写 1 至 100 个字段");
        }
        String name = requiredText(definition.name(), 120, "对象名称");
        String description = optionalText(definition.description(), 1000, "对象说明");
        String businessKey = definition.businessKey();
        String ownerDepartmentField = definition.ownerDepartmentField();
        String classificationField = definition.classificationField();
        Map<String, Field> fields = new LinkedHashMap<>();
        for (Field rawField : definition.fields()) {
            Field field = validateField(rawField);
            if (fields.putIfAbsent(field.code(), field) != null) {
                throw invalid("字段编码重复：" + field.code());
            }
        }

        Field key = fields.get(businessKey);
        if (key == null || key.dataType() != STRING || !key.required() || key.reference() != null || businessKey.equals(classificationField)) {
            throw invalid("业务主键须为必填文本字段，不可使用密级字段或引用字段");
        }
        if (key.maxLength() == null || key.maxLength() > 64 || !key.allowedValues().isEmpty()) {
            throw invalid("业务主键长度须为 1 至 64，且不可限制为固定枚举值");
        }
        Field owner = fields.get(ownerDepartmentField);
        if (owner == null || owner.dataType() != STRING || !owner.required() || owner.reference() != ORGANIZATION) {
            throw invalid("归口部门字段须为必填的组织引用文本字段");
        }
        DataSecurityLevel minimum = minimumLevel(definition);
        if (classificationField != null) {
            validateClassification(fields.get(classificationField), minimum);
        }
        if (definition.rules().size() > 50) {
            throw invalid("对象规则最多 50 条");
        }
        List<Rule> rules = definition.rules().stream().map(rule -> validateRule(rule, fields, businessKey)).toList();
        return new Definition(name, description, businessKey, ownerDepartmentField, classificationField, minimum.code(),
            List.copyOf(fields.values()), rules, validateCodeRule(definition.codeRule(), key));
    }

    private static CodeRule validateCodeRule(CodeRule rule, Field businessKey) {
        if (rule == null) return null;
        Integer width = rule.serialWidth();
        if (width == null || width < 1 || width > 18) {
            throw invalid("业务编码流水位数须为 1 至 18");
        }
        String prefix = rule.prefix() == null ? "" : rule.prefix().strip();
        if (!CODE_PREFIX.matcher(prefix).matches()) {
            throw invalid("业务编码前缀须以字母或数字开头并使用 ASCII 编码字符");
        }
        if (prefix.length() + width > businessKey.maxLength()) {
            throw invalid("业务编码前缀与流水总长度超出业务键字段的最大长度");
        }
        if (businessKey.pattern() != null) {
            throw invalid("自动生成编码时，业务键字段不可配置格式表达式");
        }
        return new CodeRule(prefix.toUpperCase(Locale.ROOT), width);
    }

    private static void validateClassification(Field classification, DataSecurityLevel minimum) {
        if (classification == null || classification.dataType() != STRING || classification.reference() != null
            || classification.allowedValues().isEmpty() || !CLASSIFICATIONS.containsAll(classification.allowedValues())) {
            throw invalid("密级字段须为使用平台密级编码的文本枚举字段");
        }
        if (classification.allowedValues().stream().map(DataSecurityLevel::parse).noneMatch(level -> level.number() >= minimum.number())) {
            throw invalid("密级字段至少需要一个符合对象最低密级的选项");
        }
        for (String value : classification.allowedValues()) {
            normalizeLiteral(classification, TextNode.valueOf(value), "密级字段选项无效");
        }
    }

    static void requireCompatible(Definition previous, Definition candidate) {
        if (!previous.businessKey().equals(candidate.businessKey())) {
            throw incompatible(previous.businessKey());
        }
        if (!Objects.equals(previous.codeRule(), candidate.codeRule())) {
            throw MdmApiException.conflict("MDM_OBJECT_INCOMPATIBLE_DEFINITION", "已发布对象的业务编码规则不可变更");
        }
        boolean firstOwnerBinding = previous.ownerDepartmentField() == null && candidate.ownerDepartmentField() != null;
        if ((!firstOwnerBinding && !Objects.equals(previous.ownerDepartmentField(), candidate.ownerDepartmentField()))
            || !Objects.equals(previous.classificationField(), candidate.classificationField())) {
            throw MdmApiException.conflict("MDM_OBJECT_INCOMPATIBLE_DEFINITION", "已发布对象的归口部门和密级字段不可更换");
        }
        if (minimumLevel(previous) != minimumLevel(candidate)) {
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
            validateFieldCompatibility(old, next, firstOwnerBinding && next.code().equals(candidate.ownerDepartmentField()));
        }
        for (Field added : candidateFields.values()) {
            if (added.required() && !(firstOwnerBinding && added.code().equals(candidate.ownerDepartmentField()))) {
                throw incompatible(added.code());
            }
        }
        if (candidate.rules().stream().anyMatch(rule -> previous.rules().stream().noneMatch(old -> allowsOldRule(old, rule)))) {
            throw MdmApiException.conflict("MDM_OBJECT_INCOMPATIBLE_DEFINITION", "已发布对象不可新增或收紧规则");
        }
    }

    private static void validateFieldCompatibility(Field old, Field next, boolean firstOwnerBinding) {
        boolean lengthNarrowed = next.maxLength() != null && (old.maxLength() == null || next.maxLength() < old.maxLength());
        boolean valuesNarrowed = !next.allowedValues().isEmpty()
            && (old.allowedValues() == null || old.allowedValues().isEmpty() || !next.allowedValues().containsAll(old.allowedValues()));
        boolean precisionChanged = !Objects.equals(old.precision(), next.precision()) || !Objects.equals(old.scale(), next.scale());
        boolean minNarrowed = next.minValue() != null && (old.minValue() == null
            || BusinessRecordValues.compare(next.dataType(), next.minValue(), old.minValue()) > 0);
        boolean maxNarrowed = next.maxValue() != null && (old.maxValue() == null
            || BusinessRecordValues.compare(next.dataType(), next.maxValue(), old.maxValue()) < 0);
        // A replaced expression has no proven inclusion relation with the published expression.
        boolean patternChanged = next.pattern() != null && !next.pattern().equals(old.pattern());
        if (lengthNarrowed || valuesNarrowed || (!firstOwnerBinding && !old.required() && next.required())
            || precisionChanged || minNarrowed || maxNarrowed || patternChanged) {
            throw incompatible(old.code());
        }
    }

    private static boolean allowsOldRule(Rule old, Rule next) {
        if (old.type() != next.type()) return false;
        if (old.type() == COMPARE) {
            if (old.left().equals(next.left()) && old.right().equals(next.right())) {
                return acceptedOrders(next.op()).containsAll(acceptedOrders(old.op()));
            }
            if (old.left().equals(next.right()) && old.right().equals(next.left())) {
                return acceptedOrders(next.op()).containsAll(acceptedOrders(old.op()).stream().map(order -> -order).toList());
            }
            return false;
        }
        if (!old.field().equals(next.field()) || !old.when().field().equals(next.when().field())) return false;
        return old.when().op() == NOT_EMPTY
            || (next.when().op() != NOT_EMPTY && old.when().values().containsAll(next.when().values()));
    }

    private static Set<Integer> acceptedOrders(Operator op) {
        return switch (op) {
            case LT -> Set.of(-1);
            case LE -> Set.of(-1, 0);
            case EQ -> Set.of(0);
            case GE -> Set.of(0, 1);
            case GT -> Set.of(1);
            case IN, NOT_EMPTY -> Set.of();
        };
    }

    private static DataSecurityLevel minimumLevel(Definition definition) {
        String code = optionalText(definition.minimumClassification(), 32, "最低密级");
        if (code == null) return DataSecurityLevel.INTERNAL;
        if (!CLASSIFICATIONS.contains(code) || DataSecurityLevel.PUBLIC.code().equals(code)) {
            throw invalid("对象最低密级须使用平台标准，且至少为内部");
        }
        return DataSecurityLevel.parse(code);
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
        validatePrecision(field);
        var pattern = validatePattern(field);
        if (pattern != null && normalizedValues.stream().anyMatch(value -> !pattern.matcher(value).matches())) {
            throw invalid("枚举值须符合字段格式：" + field.code());
        }
        String label = requiredText(field.label(), 120, "字段名称");
        Field base = new Field(field.code(), label, field.dataType(), maxLength, field.required(), field.reference(),
            List.copyOf(normalizedValues), optionalText(field.description(), 1000, "字段说明"), field.precision(), field.scale(), null, null, field.pattern());
        String min = normalizeBound(base, field.minValue());
        String max = normalizeBound(base, field.maxValue());
        if (min != null && max != null && BusinessRecordValues.compare(field.dataType(), min, max) > 0) {
            throw invalid("字段最小值不得大于最大值：" + field.code());
        }
        return new Field(base.code(), base.label(), base.dataType(), base.maxLength(), base.required(), base.reference(),
            base.allowedValues(), base.description(), base.precision(), base.scale(), min, max, base.pattern());
    }

    private static void validatePrecision(Field field) {
        Integer precision = field.precision();
        Integer scale = field.scale();
        if (precision == null && scale == null) return;
        if (field.dataType() != DECIMAL || (precision != null && (precision < 1 || precision > 38))
            || (scale != null && (scale < 0 || scale > (precision == null ? 38 : precision)))) {
            throw invalid("小数字段精度须为 1 至 38，小数位数须在 0 与精度之间：" + field.code());
        }
    }

    private static String normalizeBound(Field field, String value) {
        if (value == null) return null;
        if (!comparable(field.dataType())) {
            throw invalid("数值或日期字段才可配置范围：" + field.code());
        }
        return normalizeLiteral(field, TextNode.valueOf(value), "字段范围无效：" + field.code()).textValue();
    }

    private static com.google.re2j.Pattern validatePattern(Field field) {
        String expression = field.pattern();
        if (expression == null) return null;
        if (field.dataType() != STRING || field.maxLength() == null || field.maxLength() > 256
            || expression.isBlank() || expression.length() > 128 || expression.indexOf('\0') >= 0) {
            throw invalid("格式表达式仅适用于最大长度不超过 256 的文本字段，表达式最多 128 字符：" + field.code());
        }
        if (hasQuantifiedGroup(expression)) {
            throw invalid("格式表达式不能对分组使用量词：" + field.code());
        }
        try {
            return com.google.re2j.Pattern.compile(expression);
        } catch (PatternSyntaxException cause) {
            throw invalid("格式表达式无效，不支持反向引用或环视：" + field.code(), cause);
        }
    }

    // RE2/J bounds the matching cost. The contract also disallows quantified groups.
    static boolean matchesPattern(String expression, String value) {
        return com.google.re2j.Pattern.matches(expression, value);
    }

    private static boolean hasQuantifiedGroup(String expression) {
        boolean inClass = false;
        int firstClassCharacter = -1;
        for (int index = 0; index < expression.length(); index++) {
            char token = expression.charAt(index);
            if (token == '\\' && index + 1 < expression.length()) {
                if (!inClass && expression.charAt(index + 1) == 'Q') {
                    int quoteEnd = expression.indexOf("\\E", index + 2);
                    if (quoteEnd < 0) return false;
                    index = quoteEnd + 1;
                } else {
                    index++;
                }
            } else if (inClass) {
                if (token == ']' && index != firstClassCharacter) {
                    inClass = false;
                } else if (token == '[' && index + 1 < expression.length() && expression.charAt(index + 1) == ':') {
                    int elementEnd = expression.indexOf(":]", index + 2);
                    if (elementEnd >= 0) index = elementEnd + 1;
                }
            } else if (token == '[') {
                inClass = true;
                firstClassCharacter = index + 1;
                if (firstClassCharacter < expression.length() && expression.charAt(firstClassCharacter) == '^') {
                    firstClassCharacter++;
                }
            } else if (token == ')' && index + 1 < expression.length() && "?*+{".indexOf(expression.charAt(index + 1)) >= 0) {
                return true;
            }
        }
        return false;
    }

    private static Rule validateRule(Rule rule, Map<String, Field> fields, String businessKey) {
        if (rule == null || rule.type() == null) throw invalid("请选择规则类型");
        String message = rule.message();
        if (message == null || message.isBlank() || message.length() > 200 || message.indexOf('\0') >= 0) {
            throw invalid("请填写规则提示，最多 200 字符");
        }
        return switch (rule.type()) {
            case REQUIRED_WHEN, UNIQUE_WHEN -> validateConditionalRule(rule, fields, businessKey);
            case COMPARE -> validateCompare(rule, fields);
        };
    }

    private static Rule validateConditionalRule(Rule rule, Map<String, Field> fields, String businessKey) {
        Condition condition = rule.when();
        if (!fields.containsKey(rule.field()) || condition == null || !fields.containsKey(condition.field())
            || rule.field().equals(condition.field()) || condition.op() == null || !CONDITION_OPERATORS.contains(condition.op())
            || rule.left() != null || rule.right() != null || rule.op() != null) {
            throw invalid("条件规则须选择两个不同的字段和有效的条件运算符");
        }
        if (rule.type() == UNIQUE_WHEN && fields.get(rule.field()).dataType() != STRING) {
            throw invalid("条件唯一规则须选择文本字段：" + rule.field());
        }
        List<JsonNode> values = condition.values() == null ? List.of() : condition.values();
        if ((condition.op() == EQ && values.size() != 1) || (condition.op() == IN && (values.isEmpty() || values.size() > 100))
            || (condition.op() == NOT_EMPTY && !values.isEmpty())) {
            throw invalid("等于条件须填写一个值，属于条件须填写 1 至 100 个值，非空条件无需填写值");
        }
        Field field = fields.get(condition.field());
        Set<JsonNode> normalized = new LinkedHashSet<>();
        for (JsonNode value : values) {
            if (value == null || value.isNull() || (value.isTextual() && value.textValue().isBlank())) {
                throw invalid("条件值不能为空：" + field.code());
            }
            JsonNode literal = value;
            if (field.code().equals(businessKey) && value.isTextual()) {
                try {
                    literal = TextNode.valueOf(BusinessRecordValues.canonicalBusinessKey(value.textValue()));
                } catch (MdmApiException cause) {
                    throw invalid("业务主键的条件值无效：" + field.code(), cause);
                }
            }
            normalized.add(normalizeLiteral(field, literal, "条件值无效：" + field.code()));
        }
        Condition validated = new Condition(condition.field(), condition.op(), List.copyOf(normalized));
        return new Rule(rule.type(), rule.field(), validated, null, null, null, rule.message());
    }

    private static Rule validateCompare(Rule rule, Map<String, Field> fields) {
        Field left = fields.get(rule.left());
        Field right = fields.get(rule.right());
        if (left == null || right == null || left.dataType() != right.dataType() || !comparable(left.dataType())
            || rule.op() == null || acceptedOrders(rule.op()).isEmpty() || rule.field() != null || rule.when() != null) {
            throw invalid("比较规则须选择相同类型的数值或日期字段和有效的比较运算符");
        }
        return rule;
    }

    private static boolean comparable(DataType type) {
        return switch (type) {
            case INTEGER, DECIMAL, DATE -> true;
            case STRING, BOOLEAN -> false;
        };
    }

    private static JsonNode normalizeLiteral(Field field, JsonNode value, String message) {
        try {
            return BusinessRecordValues.normalize(field, value);
        } catch (MdmApiException cause) {
            throw invalid(message, cause);
        }
    }

    private static String requiredText(String value, int limit, String label) {
        String normalized = optionalText(value, limit, label);
        if (normalized == null) {
            throw invalid("请填写" + label);
        }
        return normalized;
    }

    private static MdmApiException incompatible(String fieldCode) {
        return new MdmApiException(409, "MDM_OBJECT_INCOMPATIBLE_DEFINITION", "字段变更与生效版本不兼容：" + fieldCode, fieldCode);
    }

    private static MdmApiException invalid(String message, Throwable cause) {
        MdmApiException error = invalid(message);
        error.initCause(cause);
        return error;
    }

    private static MdmApiException invalid(String message) {
        return MdmApiException.badRequest("MDM_OBJECT_INVALID_DEFINITION", message);
    }
}
