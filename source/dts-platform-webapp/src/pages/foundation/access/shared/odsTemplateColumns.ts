import type { ManagedFileColumn } from "@/api/ingestion";
import type { OdsTemplate, OdsTemplateColumn } from "@/api/odsTemplateApi";
import { applyTargetSchemaTemplate, type TargetSchemaColumn } from "./fileTargetSchemaMapping";

const TECHNICAL_COLUMN_PREFIX = "_dts_";

const normalizeSqlType = (value: string) =>
	value
		.trim()
		.toLowerCase()
		.replace(/\s+/g, " ")
		.replace("character varying", "varchar")
		.replace("timestamp without time zone", "timestamp")
		.replace("timestamp with time zone", "timestamptz")
		.replace("decimal", "numeric")
		.replace("int8", "bigint")
		.replace("int4", "integer")
		.replace("int2", "smallint");

const parseTypeArgs = (dataType: string) => {
	const match = /\((\d+)(?:\s*,\s*(\d+))?\)/.exec(dataType);
	return match ? { size: Number(match[1]), digits: match[2] === undefined ? undefined : Number(match[2]) } : {};
};

const formatTemplateColumnType = (column: OdsTemplateColumn): string => {
	const raw = (column.dataType || "text").trim();
	if (raw.includes("(")) return raw;
	const lower = normalizeSqlType(raw);
	if ((lower === "varchar" || lower === "char") && column.length && column.length > 0) {
		return `${raw}(${column.length})`;
	}
	if (lower === "numeric" && column.precision && column.precision > 0) {
		return column.scale != null ? `${raw}(${column.precision},${column.scale})` : `${raw}(${column.precision})`;
	}
	return raw;
};

/** Business columns of an ODS template (platform technical _dts_* columns are managed automatically). */
export const odsTemplateBusinessColumns = (template: Pick<OdsTemplate, "columns">): OdsTemplateColumn[] =>
	(template.columns || []).filter((column) => !column.name.trim().toLowerCase().startsWith(TECHNICAL_COLUMN_PREFIX));

/** Convert ODS template columns to TargetSchemaColumn for file header alignment. */
export const odsTemplateSchemaColumns = (template: Pick<OdsTemplate, "columns">): TargetSchemaColumn[] =>
	odsTemplateBusinessColumns(template).map((column, index) => {
		const formattedType = formatTemplateColumnType(column);
		const parsed = parseTypeArgs(formattedType);
		const label = column.label?.trim() || column.description?.trim() || undefined;
		return {
			name: column.name.trim(),
			type: formattedType,
			description: label,
			defaultValue: column.defaultValue || undefined,
			nullable: column.nullable !== false,
			ordinalPosition: index + 1,
			columnSize: column.length ?? column.precision ?? parsed.size,
			decimalDigits: column.scale ?? parsed.digits,
		};
	});

/** Align uploaded file columns against an ODS template by field name and Chinese label. */
export const alignFileColumnsToOdsTemplate = (
	columns: ManagedFileColumn[],
	template: Pick<OdsTemplate, "columns">,
): ManagedFileColumn[] => applyTargetSchemaTemplate(columns, odsTemplateSchemaColumns(template));

const INT_ORDER = ["smallint", "integer", "bigint"] as const;
const FLOAT_ORDER = ["real", "double precision"] as const;

const isWideningTypeChange = (currentType: string, nextType: string): boolean => {
	const cur = normalizeSqlType(currentType);
	const nxt = normalizeSqlType(nextType);
	if (!cur || !nxt || cur === nxt) return false;
	if (nxt === "text" && (cur === "string" || cur.startsWith("varchar") || cur.startsWith("char"))) return true;
	const curVarchar = /^varchar\((\d+)\)$/.exec(cur);
	const nxtVarchar = /^varchar\((\d+)\)$/.exec(nxt);
	if (curVarchar && nxtVarchar) return Number(nxtVarchar[1]) > Number(curVarchar[1]);
	if (curVarchar && nxt === "varchar") return true;
	const curInt = INT_ORDER.indexOf(cur as (typeof INT_ORDER)[number]);
	const nxtInt = INT_ORDER.indexOf(nxt as (typeof INT_ORDER)[number]);
	if (curInt >= 0 && nxtInt > curInt) return true;
	const curFloat = FLOAT_ORDER.indexOf(cur as (typeof FLOAT_ORDER)[number]);
	const nxtFloat = FLOAT_ORDER.indexOf(nxt as (typeof FLOAT_ORDER)[number]);
	if (curFloat >= 0 && nxtFloat > curFloat) return true;
	const curNum = /^numeric\((\d+)(?:\s*,\s*(\d+))?\)$/.exec(cur);
	const nxtNum = /^numeric\((\d+)(?:\s*,\s*(\d+))?\)$/.exec(nxt);
	if (curNum && nxtNum) {
		const p1 = Number(curNum[1]);
		const s1 = Number(curNum[2] ?? 0);
		const p2 = Number(nxtNum[1]);
		const s2 = Number(nxtNum[2] ?? 0);
		return (p2 > p1 || s2 > s1) && p2 - s2 >= p1 - s1 && s2 >= s1;
	}
	if (curNum && nxt === "numeric") return true;
	return false;
};

export type OdsTemplateDiff = {
	addedColumns: OdsTemplateColumn[];
	widenedColumns: Array<{ name: string; label?: string | null; beforeType: string; afterType: string }>;
	ignoredChanges: Array<{ name: string; reason: string }>;
	hasApplicableChanges: boolean;
};

/** Compute non-destructive differences (added columns and widened types) from a task's current columns to a newer template. */
export const diffOdsTemplateColumns = (
	currentColumns: Array<{ name: string; type?: string; length?: number; precision?: number; scale?: number }>,
	template: Pick<OdsTemplate, "columns">,
): OdsTemplateDiff => {
	const currentByName = new Map<string, string>();
	for (const column of currentColumns) {
		const key = column.name.trim().toLowerCase();
		if (!key || key.startsWith(TECHNICAL_COLUMN_PREFIX)) continue;
		const rawType = column.type || "text";
		let fullType = rawType;
		if (!rawType.includes("(")) {
			const lower = normalizeSqlType(rawType);
			if ((lower === "varchar" || lower === "string") && column.length) {
				fullType = `varchar(${column.length})`;
			} else if (lower === "numeric" && column.precision) {
				fullType = column.scale != null ? `numeric(${column.precision},${column.scale})` : `numeric(${column.precision})`;
			}
		}
		currentByName.set(key, fullType);
	}

	const addedColumns: OdsTemplateColumn[] = [];
	const widenedColumns: OdsTemplateDiff["widenedColumns"] = [];
	const ignoredChanges: OdsTemplateDiff["ignoredChanges"] = [];
	const templateKeys = new Set<string>();

	for (const col of odsTemplateBusinessColumns(template)) {
		const key = col.name.trim().toLowerCase();
		templateKeys.add(key);
		const nextType = formatTemplateColumnType(col);
		const curType = currentByName.get(key);
		if (!curType) {
			addedColumns.push(col);
			continue;
		}
		if (normalizeSqlType(curType) !== normalizeSqlType(nextType)) {
			if (isWideningTypeChange(curType, nextType)) {
				widenedColumns.push({ name: col.name, label: col.label, beforeType: curType, afterType: nextType });
			} else {
				ignoredChanges.push({ name: col.name, reason: `${curType} → ${nextType}（不自动收窄或变更不兼容类型）` });
			}
		}
	}

	for (const [key] of currentByName) {
		if (!templateKeys.has(key)) {
			ignoredChanges.push({ name: key, reason: "模板已移除该列（不自动删除已有列）" });
		}
	}

	return {
		addedColumns,
		widenedColumns,
		ignoredChanges,
		hasApplicableChanges: addedColumns.length > 0 || widenedColumns.length > 0,
	};
};
