package com.yuzhi.dts.mdm.service;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.PROJECT_ARCHIVE;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Field;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class BusinessRecordValues {

    private static final Pattern BUSINESS_KEY = Pattern.compile("[A-Z0-9][A-Z0-9._:/-]{0,127}");
    private static final Pattern DEPARTMENT_CODE = Pattern.compile("[A-Z0-9][A-Z0-9._:/-]{0,63}");
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final Pattern INTEGER = Pattern.compile("-?[0-9]{1,38}");
    private static final Pattern DECIMAL = Pattern.compile("-?[0-9]{1,38}(?:\\.[0-9]{1,18})?");

    private BusinessRecordValues() {}

    static Validated validate(String objectCode, Definition definition, JsonNode input, DataSecurityLevel classification) {
        if (!(input instanceof ObjectNode values) || values.size() > definition.fields().size()) {
            throw invalid("请按已发布的对象定义填写字段");
        }
        Set<String> knownCodes = new HashSet<>();
        for (Field field : definition.fields()) knownCodes.add(field.code());
        if (!values.properties().stream().allMatch(entry -> knownCodes.contains(entry.getKey()))) {
            throw invalid("提交的字段不在已发布的对象定义中");
        }

        ObjectNode normalized = JsonNodeFactory.instance.objectNode();
        for (Field field : definition.fields()) {
            JsonNode value = values.get(field.code());
            if ("classification".equals(field.code())) {
                if (value != null && !value.isNull() && (!value.isTextual() || !classification.code().equals(value.textValue()))) {
                    throw invalid("记录密级与密级字段须一致");
                }
                value = TextNode.valueOf(classification.code());
            }
            if (value == null || value.isNull() || (value.isTextual() && value.textValue().isBlank())) {
                if (Boolean.TRUE.equals(field.required())) throw fieldError(field, "为必填项");
                continue;
            }
            normalized.set(field.code(), normalize(field, value));
        }

        JsonNode key = normalized.get(definition.businessKey());
        if (key == null || !key.isTextual()) throw invalid("请填写文本类型的业务编码");
        String businessKey = key.textValue().toUpperCase(Locale.ROOT);
        if (!BUSINESS_KEY.matcher(businessKey).matches()) {
            throw invalid("业务编码须为 1 至 128 个 ASCII 字母、数字或编码符号，并以字母或数字开头");
        }
        normalized.put(definition.businessKey(), businessKey);
        if (PROJECT_ARCHIVE.equals(objectCode) && normalized.has("cycle_start_date") && normalized.has("cycle_end_date")
            && normalized.path("cycle_start_date").isTextual() && normalized.path("cycle_end_date").isTextual()
            && DATE.matcher(normalized.path("cycle_start_date").asText()).matches()
            && DATE.matcher(normalized.path("cycle_end_date").asText()).matches()
            && normalized.path("cycle_end_date").asText().compareTo(normalized.path("cycle_start_date").asText()) < 0) {
            throw invalid("研制结束日期须等于或晚于开始日期");
        }
        if ("MDM_CONTRACT".equals(objectCode)) validateContract(normalized);
        return new Validated(normalized, businessKey, classification.number());
    }

    private static void validateContract(ObjectNode values) {
        String phase = values.path("signing_stage_code").asText();
        boolean signed = "SS-SIGNED".equals(phase) || "SS-ARCHIVED".equals(phase);
        if (signed && !values.has("contract_no")) throw invalid("已签订或归档的合同须填写正式合同编号");
        JsonNode amount = values.get("signed_amount_wan");
        if (amount == null) {
            if (signed) throw invalid("已签订或归档的合同须填写签订金额");
            return;
        }
        if (!amount.isTextual() || !DECIMAL.matcher(amount.textValue()).matches()) {
            throw invalid("合同签订金额须为有效的十进制数值");
        }
        BigDecimal signedAmount = new BigDecimal(amount.textValue());
        if (signedAmount.signum() < 0 || signedAmount.scale() > 4 || signedAmount.precision() - signedAmount.scale() > 14) {
            throw invalid("合同签订金额须为非负数，最多 14 位整数和 4 位小数");
        }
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

    private static JsonNode normalize(Field field, JsonNode value) {
        return switch (field.dataType()) {
            case STRING -> text(field, value);
            case BOOLEAN -> {
                if (!value.isBoolean()) throw fieldError(field, "须填写布尔值");
                yield BooleanNode.valueOf(value.booleanValue());
            }
            case DATE -> date(field, value);
            case INTEGER -> integer(field, value);
            case DECIMAL -> decimal(field, value);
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
        BigDecimal number = value.isNumber() ? value.decimalValue() : new BigDecimal(value.textValue());
        if (number.precision() > 38 || number.scale() > 18 || (long) number.precision() - number.scale() > 38) {
            throw fieldError(field, "须填写不超过 38 位有效数字和 18 位小数的数值");
        }
        return TextNode.valueOf(number.stripTrailingZeros().toPlainString());
    }

    private static MdmApiException fieldError(Field field, String reason) {
        return invalid(field.label() + reason);
    }

    record Validated(ObjectNode values, String businessKey, int level) {}
}
