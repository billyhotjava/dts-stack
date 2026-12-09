import type { ObjectCodeRule, ObjectDefinitionField } from "@/api/services/masterDataDefinitionService";

export const codeRulePrefixPattern = /^[A-Za-z0-9][A-Za-z0-9._:/-]{0,62}$/;
export const codeRuleMaxSerialWidth = 18;
export const normalizeCodeRulePrefix = (prefix: string) => prefix.trim().toUpperCase();

export function codeRuleValidationMessage(
	rule: Partial<ObjectCodeRule> | null | undefined,
	businessKey: Pick<ObjectDefinitionField, "maxLength" | "pattern"> | undefined,
): string | undefined {
	const prefix = rule?.prefix?.trim() ?? "";
	if (!codeRulePrefixPattern.test(prefix)) return "前缀须以英文字母或数字开头，后续可使用英文字母、数字和 . _ : / -。";
	const width = rule?.serialWidth ?? 0;
	if (!Number.isInteger(width) || width < 1 || width > codeRuleMaxSerialWidth) return "流水位数须为 1 至 18 的整数。";
	if (businessKey?.maxLength == null) return "请先为业务主键设置文本长度上限。";
	if (businessKey.pattern?.trim()) return "启用自动取号前，请清除业务主键的正则格式。";
	if (prefix.length + width > businessKey.maxLength)
		return `编码长度不能超过业务主键的 ${businessKey.maxLength} 字符上限。`;
}

export const firstObjectCodeExample = ({ prefix, serialWidth }: ObjectCodeRule) =>
	`${normalizeCodeRulePrefix(prefix)}${"1".padStart(serialWidth, "0")}`;
