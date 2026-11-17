/**
 * 人员显示名清洗（S10DC-395）。
 *
 * 历史数据里同时存在三种「串码」来源，展示前统一修复：
 * 1. Keycloak 早期回填把中文名按 RFC 2047 编码成 `=?UTF-8?B?...?=`；
 * 2. 网关/代理按 ISO-8859-1 解码 UTF-8 字节，得到 `ä»…` 这类拉丁乱码；
 * 3. 数据库或接口把 UTF-8 当成 Latin-1 存储后回读。
 *
 * 只需要「展示层可读」：修复失败时保留原值，绝不抛错中断页面。
 * 本函数在 analyticsApi 与授权面板共用，避免两处各写一份修复逻辑。
 */
export function sanitizeDisplayText(raw: string | null | undefined): string {
	const text = (raw || "").trim();
	if (!text) return "";
	if (text.startsWith("=?UTF-8?B?") && text.endsWith("?=")) {
		try {
			const binary = atob(text.slice(10, -2));
			const bytes = new Uint8Array(binary.length);
			for (let i = 0; i < binary.length; i += 1) {
				bytes[i] = binary.charCodeAt(i);
			}
			return new TextDecoder("utf-8", { fatal: true }).decode(bytes).trim();
		} catch {
			return "";
		}
	}
	let hasLatin1High = false;
	for (let i = 0; i < text.length; i += 1) {
		const code = text.charCodeAt(i);
		if (code > 0xff) return text;
		if (code >= 0x80) hasLatin1High = true;
	}
	if (hasLatin1High) {
		try {
			const bytes = new Uint8Array(text.length);
			for (let i = 0; i < text.length; i += 1) {
				bytes[i] = text.charCodeAt(i) & 0xff;
			}
			const repaired = new TextDecoder("utf-8", { fatal: true }).decode(bytes).trim();
			if (repaired) return repaired;
		} catch {
			// 不是合法的 UTF-8 字节序列，保持原值。
		}
	}
	return text;
}
