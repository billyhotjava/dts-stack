import { CLASSIFICATION_LABELS_ZH, normalizeClassification } from "@/utils/classification";

export function getScreenClassificationErrorMessage(error: { status: number; bodyText: string }): string {
	if (error.status === 403) {
		return "密级修改失败：仅大屏所有者可修改密级，请联系大屏所有者处理。";
	}
	let body: { error?: unknown; effectiveClassification?: unknown } | null = null;
	try {
		const parsed: unknown = JSON.parse(error.bodyText);
		if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) body = parsed;
	} catch {
		// 网关或旧版本响应可能不是 JSON，统一使用可操作的提示。
	}
	if (error.status === 409) {
		const level =
			typeof body?.effectiveClassification === "string"
				? normalizeClassification(body.effectiveClassification, undefined)
				: undefined;
		if (body?.error === "effective classification cannot be downgraded" && level) {
			return `密级修改失败：当前大屏有效密级为“${CLASSIFICATION_LABELS_ZH[level]}”，按现行规则不能降低。请恢复为当前密级或选择更高密级后保存。`;
		}
		return "密级修改失败：密级校验未通过，请刷新大屏确认当前密级后重新保存。";
	}
	if (error.status === 400) return "密级修改失败：请选择有效密级后重新保存。";
	return "密级修改失败：服务暂时不可用，请稍后重试。";
}
