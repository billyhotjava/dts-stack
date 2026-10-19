import Papa from "papaparse";
export type ImportWorksheetIdentity = {
	packageChecksum: string;
	planId: string;
	runId: string;
	previewHash: string;
	configurationVersion: string;
};
const IDENTITY_COLUMNS = {
	package_checksum: "packageChecksum",
	plan_id: "planId",
	run_id: "runId",
	preview_hash: "previewHash",
	configuration_version: "configurationVersion",
} as const;
const MAX_BYTES = 20 * 1024 * 1024;
const invalid = (message: string) => ({ ok: false as const, errors: [message] });
function parse(text: string) {
	return Papa.parse<Record<string, string>>(text.replace(/^\uFEFF/, ""), {
		header: true,
		skipEmptyLines: true,
		preview: 100_001,
	});
}
export function attachWorksheetIdentity(csv: string, identity: ImportWorksheetIdentity): string {
	const parsed = parse(csv);
	if (parsed.meta.truncated || parsed.data.length > 100_000) throw new Error("工作表超过 100000 行，请缩小模型范围");
	const fields = [...Object.keys(IDENTITY_COLUMNS), ...(parsed.meta.fields || [])];
	const rows = parsed.data.map((row) => [
		...Object.values(IDENTITY_COLUMNS).map((key) => identity[key]),
		...(parsed.meta.fields || []).map((key) => row[key]),
	]);
	const result = `\uFEFF${Papa.unparse({ fields, data: rows }, { escapeFormulae: true })}`;
	if (new TextEncoder().encode(result).length > MAX_BYTES) throw new Error("工作表超过 20 MiB，请缩小模型范围");
	return result;
}
export function verifyWorksheetIdentity(
	text: string,
	identity: ImportWorksheetIdentity,
): { ok: true; csv: string } | { ok: false; errors: string[] } {
	if (text.length > MAX_BYTES || new TextEncoder().encode(text).length > MAX_BYTES) return invalid("文件超过 20 MiB");
	const first = Papa.parse<string[]>(text.replace(/^\uFEFF/, ""), { skipEmptyLines: true, preview: 1 }).data[0] || [];
	if (new Set(first).size !== first.length) return invalid("存在重复列，请重新导出");
	const parsed = parse(text);
	if (parsed.meta.truncated || parsed.data.length > 100_000) return invalid("工作表超过 100000 行");
	if (parsed.errors.length) return invalid("CSV 列数或引号格式不正确，请重新导出");
	const headers = parsed.meta.fields || [];
	if (Object.keys(IDENTITY_COLUMNS).some((key) => !headers.includes(key)))
		return invalid("缺少导出版本，请重新导出当前配置");
	if (
		parsed.data.some((row) => Object.entries(IDENTITY_COLUMNS).some(([column, key]) => row[column] !== identity[key]))
	) {
		return invalid("导入包、规划、预览或配置已变化，请重新导出后填写");
	}
	const fields = headers.filter((key) => !(key in IDENTITY_COLUMNS));
	return { ok: true, csv: Papa.unparse({ fields, data: parsed.data.map((row) => fields.map((key) => row[key])) }) };
}
export function readWorksheetRows(
	text: string,
	columns: readonly string[],
	identity: ImportWorksheetIdentity,
	maxRows = 10_000,
): { ok: true; rows: Record<string, string>[] } | { ok: false; errors: string[] } {
	const verified = verifyWorksheetIdentity(text, identity);
	if (!verified.ok) return verified;
	const parsed = parse(verified.csv);
	const headers = parsed.meta.fields || [];
	const missing = columns.filter((key) => !headers.includes(key));
	const unknown = headers.filter((key) => !columns.includes(key));
	if (missing.length || unknown.length)
		return invalid(`工作表列不匹配；缺少：${missing.join("、")}；未知：${unknown.join("、")}`);
	if (parsed.data.length > maxRows) return invalid(`超过 ${maxRows} 行`);
	if (!parsed.data.length) return invalid("工作表没有数据行");
	return { ok: true, rows: parsed.data };
}
