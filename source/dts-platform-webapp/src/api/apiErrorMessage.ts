/**
 * Spring 的 ResponseStatusException#getMessage() 形如 `409 CONFLICT "数据源连接已存在：数仓"`，
 * 后端异常翻译器会把它原样放进 detail/message。界面只应展示引号内的业务原因，
 * HTTP 状态码与英文原因短语对用户没有意义（S10DC-172）。
 */
const SPRING_STATUS_WITH_REASON = /^\s*\d{3}\s+[A-Z][A-Z_ ]*?\s+"([\s\S]*)"\s*$/;
const SPRING_STATUS_ONLY = /^\s*\d{3}\s+[A-Z][A-Z_ ]*\s*$/;

/**
 * 去掉 Spring `<status> <REASON> "..."` 包装，返回业务原因；
 * 仅剩状态码与原因短语时返回空串，由调用方回退到通用的状态提示。
 */
export function stripSpringStatusWrapper(message: unknown): string {
	if (message == null) return "";
	const text = String(message);
	const quoted = SPRING_STATUS_WITH_REASON.exec(text);
	if (quoted) return quoted[1].trim();
	if (SPRING_STATUS_ONLY.test(text)) return "";
	return text;
}
