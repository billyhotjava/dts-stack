import type { CardData, FieldMapping } from "../types";

function isNumericValue(value: unknown): boolean {
	return (
		(typeof value === "number" || (typeof value === "string" && value.trim() !== "")) && Number.isFinite(Number(value))
	);
}

/** Dynamic number cards must never report designer samples as query results. */
export function resolveNumberCardDataState(
	sourceType: string | undefined,
	config: Record<string, unknown>,
	data: CardData | null,
	loading: boolean,
	error: string | null,
): Record<string, unknown> | undefined {
	if (
		!sourceType ||
		sourceType === "static" ||
		String(config.valueSourceMode ?? "data")
			.trim()
			.toLowerCase() === "manual"
	)
		return undefined;

	let status: string | undefined;
	if (error) status = "查询失败";
	else if (loading) status = "加载中";
	else if (!data) status = "未取数";
	else if (!data.cols?.length || !data.rows?.length) status = "暂无数据";
	else {
		const mapping = config._useFieldMapping !== false ? (config._fieldMapping as FieldMapping | undefined) : undefined;
		const measure = mapping?.measures?.[0];
		const measureIndex = measure ? data.cols.findIndex((col) => col.name === measure) : -1;
		const valueIndex = config.valueField ? data.cols.findIndex((col) => col.name === config.valueField) : -1;
		// Explicit measures may sort rows. Only flag them empty when all values are absent.
		// Automatic mapping reads the last row for a matching valueField, otherwise the first cell.
		const values =
			measureIndex >= 0
				? data.rows.map((row) => row[measureIndex])
				: [data.rows[valueIndex >= 0 ? data.rows.length - 1 : 0]?.[valueIndex >= 0 ? valueIndex : 0]];
		if (!values.some(isNumericValue)) status = "暂无数据";
	}
	return status ? { ...config, value: null, _valueStatus: status } : undefined;
}
