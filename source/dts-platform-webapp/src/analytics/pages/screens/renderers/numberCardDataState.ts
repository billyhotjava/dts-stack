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
		const field = measure || config.valueField;
		const index = field ? data.cols.findIndex((col) => col.name === field) : 0;
		const column = index >= 0 ? index : 0;
		// Explicit measures aggregate rows; automatic valueField reads the last row.
		const values =
			measure && index >= 0
				? data.rows.map((row) => row[column])
				: [data.rows[config.valueField ? data.rows.length - 1 : 0]?.[column]];
		if (!values.some(isNumericValue)) status = "暂无数据";
	}
	return status ? { ...config, value: null, _valueStatus: status } : undefined;
}
