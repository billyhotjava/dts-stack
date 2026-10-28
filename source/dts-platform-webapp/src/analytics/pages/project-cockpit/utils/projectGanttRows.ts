import type { CardData } from "../../screens/types";
import { type GanttFieldKey, resolveGanttColumns } from "./ganttFields";
import type { FlatProjectNodeRow } from "./majorProjectAggregator";

/**
 * Build FlatProjectNodeRow[] from CardData {rows, cols} where cols.name uses
 * Chinese aliases matching the SQL query in F6-T01 (e.g. "重大项目", "子项目").
 * Unrecognized columns are silently ignored; missing columns map to undefined.
 * Sprint108 F3-T01: the column names come from ganttFields.ts and `config.ganttFields` can rename them.
 */
export function buildFlatRowsFromCardData(
	cardData: CardData,
	fieldOverrides: Partial<Record<GanttFieldKey, string>> = {},
	/** Keep each row by column name for the configured detail fields (F3-T04). */
	keepRaw = false,
): FlatProjectNodeRow[] {
	const columns = resolveGanttColumns(
		(cardData.cols ?? []).map((c) => c.name),
		"project",
		fieldOverrides,
	);
	const at = (field: GanttFieldKey) => columns.index[field] ?? -1;
	const indices = {
		重大项目: at("majorProjectName"),
		子项目: at("subprojectName"),
		任务: at("node"),
		类型: at("stage"),
		计划开始日期: at("planStart"),
		计划完成日期: at("planEnd"),
		实际开始日期: at("actualStart"),
		实际完成日期: at("actualEnd"),
		基线开始日期: at("baselineStart"),
		基线结束日期: at("baselineEnd"),
		计划日期: at("planDate"),
		实际日期: at("actualDate"),
		基线日期: at("baselineDate"),
		是否完成: at("completed"),
		是否超期完成: at("overdueCompleted"),
		是否未完成: at("incomplete"),
		延期天数: at("delayDays"),
		风险等级: at("risk"),
		完成情况: at("statusLabel"),
		责任科室: at("unit"),
		责任人: at("owner"),
		项目经理: at("manager"),
		所领导: at("leader"),
		风险内容: at("riskContent"),
		延期影响: at("delayImpact"),
	};

	const pickStr = (row: unknown[], idx: number): string | null => {
		if (idx < 0) return null;
		const v = row[idx];
		return v == null ? null : String(v);
	};
	const pickBool = (row: unknown[], idx: number): boolean | null => {
		if (idx < 0) return null;
		const v = row[idx];
		if (v == null) return null;
		if (typeof v === "boolean") return v;
		if (typeof v === "number") return v !== 0;
		const s = String(v).trim().toLowerCase();
		if (s === "true" || s === "t" || s === "1" || s === "yes") return true;
		if (s === "false" || s === "f" || s === "0" || s === "no") return false;
		return null;
	};
	const pickNum = (row: unknown[], idx: number): number | null => {
		if (idx < 0) return null;
		const v = row[idx];
		if (v == null) return null;
		const n = Number(v);
		return Number.isFinite(n) ? n : null;
	};

	return cardData.rows.map(
		(row): FlatProjectNodeRow => ({
			重大项目: pickStr(row, indices.重大项目),
			子项目: pickStr(row, indices.子项目),
			任务: pickStr(row, indices.任务),
			类型: pickStr(row, indices.类型),
			计划开始日期: pickStr(row, indices.计划开始日期),
			计划完成日期: pickStr(row, indices.计划完成日期),
			实际开始日期: pickStr(row, indices.实际开始日期),
			实际完成日期: pickStr(row, indices.实际完成日期),
			基线开始日期: pickStr(row, indices.基线开始日期),
			基线结束日期: pickStr(row, indices.基线结束日期),
			计划日期: pickStr(row, indices.计划日期),
			实际日期: pickStr(row, indices.实际日期),
			基线日期: pickStr(row, indices.基线日期),
			是否完成: pickBool(row, indices.是否完成),
			是否超期完成: pickBool(row, indices.是否超期完成),
			是否未完成: pickBool(row, indices.是否未完成),
			延期天数: pickNum(row, indices.延期天数),
			风险等级: pickStr(row, indices.风险等级),
			完成情况: pickStr(row, indices.完成情况),
			责任科室: pickStr(row, indices.责任科室),
			责任人: pickStr(row, indices.责任人),
			项目经理: pickStr(row, indices.项目经理),
			所领导: pickStr(row, indices.所领导),
			风险内容: pickStr(row, indices.风险内容),
			延期影响: pickStr(row, indices.延期影响),
			...(keepRaw ? { raw: Object.fromEntries((cardData.cols ?? []).map((col, i) => [col.name, row[i]])) } : {}),
		}),
	);
}
