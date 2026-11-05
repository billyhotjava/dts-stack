import type { ManagedFileColumn } from "@/api/ingestion";
import type { ModelIngestionTarget } from "@/api/modelIngestionTargetApi";
import { applyTargetSchemaTemplate, type TargetSchemaColumn } from "./fileTargetSchemaMapping";

/** Platform-filled ODS technical columns; an ingestion file never supplies them. */
const TECHNICAL_COLUMN_PREFIX = "_dts_";
const DEFAULT_STRING_LENGTH = 500;
const DEFAULT_NUMERIC = { precision: 18, scale: 2 };

const normalizeType = (value: string) =>
	value
		.trim()
		.toLowerCase()
		.replace("character varying", "varchar")
		.replace("timestamp without time zone", "timestamp")
		.replace("timestamp with time zone", "timestamptz")
		.replace("decimal", "numeric")
		.replace("int8", "bigint")
		.replace("int4", "integer")
		.replace("int2", "smallint")
		.replace(/\s+/g, "");

const typeArguments = (dataType: string) => {
	const match = /\((\d+)(?:\s*,\s*(\d+))?\)/.exec(dataType);
	return match ? { size: Number(match[1]), digits: match[2] === undefined ? undefined : Number(match[2]) } : {};
};

/** The model columns a file writes: the primary key and platform technical columns are filled by the platform. */
export const modelTargetFileColumns = (target: Pick<ModelIngestionTarget, "columns">) =>
	target.columns.filter(
		(column) => !column.primaryKey && !column.name.toLowerCase().startsWith(TECHNICAL_COLUMN_PREFIX),
	);

/** Model field name -> Chinese display name, taken from the model definition. */
export type ModelFieldLabels = Record<string, string>;

export const modelFieldLabels = (fields: Array<{ name: string; displayName?: string | null }> | undefined) => {
	const labels: ModelFieldLabels = {};
	for (const field of fields || []) {
		const label = field.displayName?.trim();
		if (label && label !== field.name) labels[field.name] = label;
	}
	return labels;
};

/** The model columns a file can write, as mapping targets; the Chinese name rides in the description. */
export const modelTargetSchemaColumns = (
	target: Pick<ModelIngestionTarget, "columns">,
	labels: ModelFieldLabels = {},
): TargetSchemaColumn[] =>
	modelTargetFileColumns(target).map((column, index) => {
		const { size, digits } = typeArguments(column.dataType);
		return {
			name: column.name,
			type: column.dataType,
			description: labels[column.name],
			nullable: column.nullable,
			ordinalPosition: index + 1,
			columnSize: size,
			decimalDigits: digits,
		};
	});

/**
 * Aligns names and types for model fields matching a file column by name or Chinese name.
 * Unmatched fields keep their names so the user can map them explicitly before saving.
 */
export const alignFileColumnsToModelTarget = (
	columns: ManagedFileColumn[],
	target: Pick<ModelIngestionTarget, "columns">,
	labels: ModelFieldLabels = {},
): ManagedFileColumn[] => applyTargetSchemaTemplate(columns, modelTargetSchemaColumns(target, labels));

/** Mirrors the ingestion runtime guard (ModelTargetGuard.compatible) so mismatches are caught before saving. */
const compatible = (column: ManagedFileColumn, targetType: string) => {
	const source = normalizeType(column.type || "string");
	const target = normalizeType(targetType);
	if (source.startsWith("numeric")) {
		const precision = column.precision ?? DEFAULT_NUMERIC.precision;
		const scale = column.scale ?? DEFAULT_NUMERIC.scale;
		return target === "numeric" || target === `numeric(${precision},${scale})`;
	}
	switch (source) {
		case "long":
		case "bigint":
		case "bigserial":
		case "serial8":
			return target === "bigint";
		case "integer":
		case "int":
		case "serial":
		case "serial4":
			return target === "integer" || target === "bigint";
		case "smallint":
		case "smallserial":
		case "serial2":
			return ["smallint", "integer", "bigint"].includes(target);
		case "double":
		case "doubleprecision":
		case "float8":
			return target === "doubleprecision";
		case "real":
		case "float4":
			return target === "real" || target === "doubleprecision";
		case "date":
		case "timestamp":
		case "timestamptz":
			return target === source;
		case "boolean":
		case "bool":
			return target === "boolean";
		case "json":
		case "jsonb":
		case "uuid":
			return target === source;
		default: {
			if (target === "text" || target === "varchar") return true;
			const limit = /^varchar\((\d+)\)$/.exec(target);
			return Boolean(limit && (column.length ?? DEFAULT_STRING_LENGTH) <= Number(limit[1]));
		}
	}
};

/** Shown to the user as is: it names only file headers, field names and types. */
export class ModelTargetColumnsError extends Error {
	constructor(readonly issues: string[]) {
		super(
			`文件字段与绑定的模型表不一致：${issues.slice(0, 3).join("；")}${issues.length > 3 ? ` 等 ${issues.length} 处` : ""}。请在“资源定义”步骤核对字段对应关系。`,
		);
		this.name = "ModelTargetColumnsError";
	}
}

/** Problems that would stop the run: unknown names, incompatible types and required model fields the file never fills. */
export const modelTargetColumnIssues = (
	columns: ManagedFileColumn[],
	target: Pick<ModelIngestionTarget, "columns">,
): string[] => {
	const expected = new Map(target.columns.map((column) => [column.name, column]));
	const issues: string[] = [];
	const written = new Set<string>();
	for (const column of columns) {
		const name = column.name.trim();
		written.add(name);
		const destination = expected.get(name);
		if (!destination) issues.push(`文件列“${column.label || name}”还没有选择模型字段`);
		else if (!compatible(column, destination.dataType))
			issues.push(`字段 ${name} 的类型 ${column.type} 不能写入模型字段类型 ${destination.dataType}`);
	}
	for (const column of modelTargetFileColumns(target)) {
		if (!column.nullable && !written.has(column.name)) issues.push(`模型必填字段 ${column.name} 没有对应的文件字段`);
	}
	return issues;
};
