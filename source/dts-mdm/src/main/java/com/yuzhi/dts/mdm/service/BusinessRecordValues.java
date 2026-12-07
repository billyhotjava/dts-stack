package com.yuzhi.dts.mdm.service;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Operator.NOT_EMPTY;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Condition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Field;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Rule;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

final class BusinessRecordValues {

    private static final Pattern BUSINESS_KEY = Pattern.compile("[A-Z0-9][A-Z0-9._:/-]{0,63}");
    private static final Pattern DEPARTMENT_CODE = Pattern.compile("[A-Z0-9][A-Z0-9._:/-]{0,63}");
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final Pattern INTEGER = Pattern.compile("-?[0-9]{1,38}");
    private static final Pattern DECIMAL = Pattern.compile("-?[0-9]{1,38}(?:\\.[0-9]{1,38})?");

    private BusinessRecordValues() {}

    static Validated validate(Definition definition, JsonNode input, DataSecurityLevel classification) {
        if (!(input instanceof ObjectNode values) || values.size() > definition.fields().size()) {
            throw invalid("请按已发布的对象定义填写字段");
        }
        Map<String, Field> fields = new HashMap<>();
        for (Field field : definition.fields()) fields.put(field.code(), field);
        if (!values.properties().stream().allMatch(entry -> fields.containsKey(entry.getKey()))) {
            throw invalid("提交的字段不在已发布的对象定义中");
        }

        ObjectNode normalized = JsonNodeFactory.instance.objectNode();
        for (Field field : definition.fields()) {
            JsonNode value = values.get(field.code());
            if (field.code().equals(definition.classificationField())) {
                if (value != null && !value.isNull() && (!value.isTextual() || !classification.code().equals(value.textValue()))) {
                    throw invalid("记录密级与密级字段须一致");
                }
                value = TextNode.valueOf(classification.code());
            }
            if (value == null || value.isNull() || (value.isTextual() && value.textValue().isBlank())) {
                if (Boolean.TRUE.equals(field.required())) throw fieldError(field, "为必填项");
                continue;
            }
            if (field.code().equals(definition.businessKey()) && value.isTextual()) {
                value = TextNode.valueOf(canonicalBusinessKey(value.textValue()));
            }
            normalized.set(field.code(), normalize(field, value));
        }

        JsonNode key = normalized.get(definition.businessKey());
        if (key == null || !key.isTextual()) throw invalid("请填写文本类型的业务编码");
        String businessKey = key.textValue();
        for (Rule rule : definition.rules()) {
            boolean valid = switch (rule.type()) {
                case REQUIRED_WHEN -> normalized.has(rule.field()) || !conditionMatches(rule.when(), normalized);
                case COMPARE -> comparisonMatches(rule, fields, normalized);
                case UNIQUE_WHEN -> true; // Cross-record checks run in the record service transaction.
            };
            if (!valid) {
                String field = rule.field() == null ? rule.left() : rule.field();
                throw new MdmApiException(400, "MDM_RECORD_INVALID_VALUES", rule.message(), field);
            }
        }
        return new Validated(normalized, businessKey, classification.number());
    }

    static String canonicalBusinessKey(String value) {
        String key = value.strip().toUpperCase(Locale.ROOT);
        if (!BUSINESS_KEY.matcher(key).matches()) {
            throw invalid("业务编码须为 1 至 64 个 ASCII 字母、数字或编码符号，并以字母或数字开头");
        }
        return key;
    }

    static boolean conditionMatches(Condition condition, ObjectNode values) {
        JsonNode actual = values.get(condition.field());
        return actual != null && (condition.op() == NOT_EMPTY || condition.values().contains(actual));
    }

    private static boolean comparisonMatches(Rule rule, Map<String, Field> fields, ObjectNode values) {
        JsonNode left = values.get(rule.left());
        JsonNode right = values.get(rule.right());
        if (left == null || right == null) return true;
        int order = compare(fields.get(rule.left()).dataType(), left.textValue(), right.textValue());
        return switch (rule.op()) {
            case LT -> order < 0;
            case LE -> order <= 0;
            case EQ -> order == 0;
            case GE -> order >= 0;
            case GT -> order > 0;
            default -> throw new IllegalStateException("Unsupported comparison operator: " + rule.op());
        };
    }

    static String normalizeDepartment(String department) {
        if (department == null || department.isBlank()) return "";
        String code = department.strip().toUpperCase(Locale.ROOT);
        if (!DEPARTMENT_CODE.matcher(code).matches()) throw invalid("部门编码格式无效");
        return code;
    }

    static String comment(String comment, boolean required) {
        if (comment == null || comment.isBlank()) {
            if (required) throw invalid("请填写处理原因");
            return null;
        }
        String note = comment.strip();
        if (note.length() > 1000 || note.indexOf(0) >= 0) throw invalid("说明须在 1000 字符以内");
        return note;
    }

    static MdmApiException invalid(String message) {
        return MdmApiException.badRequest("MDM_RECORD_INVALID_VALUES", message);
    }

    static JsonNode normalize(Field field, JsonNode value) {
        JsonNode normalized = switch (field.dataType()) {
            case STRING -> text(field, value);
            case BOOLEAN -> {
                if (!value.isBoolean()) throw fieldError(field, "须填写布尔值");
                yield BooleanNode.valueOf(value.booleanValue());
            }
            case DATE -> date(field, value);
            case INTEGER -> integer(field, value);
            case DECIMAL -> decimal(field, value);
        };
        if ((field.minValue() != null && compare(field.dataType(), normalized.textValue(), field.minValue()) < 0)
            || (field.maxValue() != null && compare(field.dataType(), normalized.textValue(), field.maxValue()) > 0)) {
            throw fieldError(field, "超出定义的取值范围");
        }
        return normalized;
    }

    static int compare(DataType type, String left, String right) {
        return switch (type) {
            case INTEGER -> new BigInteger(left).compareTo(new BigInteger(right));
            case DECIMAL -> new BigDecimal(left).compareTo(new BigDecimal(right));
            case DATE -> LocalDate.parse(left).compareTo(LocalDate.parse(right));
            default -> throw new IllegalArgumentException("Unsupported range type: " + type);
        };
    }

    private static TextNode text(Field field, JsonNode value) {
        if (!value.isTextual()) throw fieldError(field, "须填写文本");
        String text = value.textValue().strip();
        int maxLength = field.maxLength() == null ? 4096 : field.maxLength();
        if (text.length() > maxLength || text.indexOf(0) >= 0) throw fieldError(field, "文本超过限制或包含无效字符");
        if (field.allowedValues() != null && !field.allowedValues().isEmpty() && !field.allowedValues().contains(text)) {
            throw fieldError(field, "须选择已发布定义中的值");
        }
        if (field.pattern() != null && !ObjectDefinitionValidator.matchesPattern(field.pattern(), text)) {
            throw fieldError(field, "格式不符合已发布定义");
        }
        return TextNode.valueOf(text);
    }

    private static TextNode date(Field field, JsonNode value) {
        if (!value.isTextual() || !DATE.matcher(value.textValue()).matches()) throw fieldError(field, "须填写 YYYY-MM-DD 日期");
        try {
            return TextNode.valueOf(LocalDate.parse(value.textValue()).toString());
        } catch (DateTimeParseException cause) {
            MdmApiException error = fieldError(field, "须填写有效日期");
            error.initCause(cause);
            throw error;
        }
    }

    private static TextNode integer(Field field, JsonNode value) {
        if ((!value.isIntegralNumber() && !value.isTextual()) || !INTEGER.matcher(value.asText()).matches()) {
            throw fieldError(field, "须填写整数");
        }
        return TextNode.valueOf(new BigInteger(value.asText()).toString());
    }

    private static TextNode decimal(Field field, JsonNode value) {
        if (!value.isNumber() && (!value.isTextual() || !DECIMAL.matcher(value.textValue()).matches())) {
            throw fieldError(field, "须填写十进制小数");
        }
        BigDecimal number = (value.isNumber() ? value.decimalValue() : new BigDecimal(value.textValue())).stripTrailingZeros();
        int precision = field.precision() == null ? 38 : field.precision();
        int scale = field.scale() == null ? Math.min(18, precision) : field.scale();
        long integerDigits = number.signum() == 0 ? 0 : Math.max(0L, (long) number.precision() - number.scale());
        int maxIntegerDigits = field.scale() == null ? precision : precision - scale;
        if (number.precision() > precision || number.scale() > scale || integerDigits > maxIntegerDigits) {
            throw fieldError(field, "超出定义的小数精度或小数位数");
        }
        return TextNode.valueOf(number.toPlainString());
    }

    private static MdmApiException fieldError(Field field, String reason) {
        return new MdmApiException(400, "MDM_RECORD_INVALID_VALUES", field.label() + reason, field.code());
    }

    record Validated(ObjectNode values, String businessKey, int level) {}
}
