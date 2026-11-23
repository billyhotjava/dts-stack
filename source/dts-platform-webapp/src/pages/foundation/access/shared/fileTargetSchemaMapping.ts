import type { ManagedFileColumn } from "@/api/ingestion";

export type FileStructureMode = "manual" | "reference_existing";
export type FileLandingMode = "create_new" | "recreate_existing";
/** replace: keep only this task's latest file; append: keep earlier files, a re-run of the same file replaces itself. */
export type FileLoadMode = "replace" | "replace_scope" | "append";
export const FILE_APPEND_RECREATE_CONFLICT = "追加写入会保留已有数据，不能与“全量重建原表”同时使用";

export type TargetSchemaColumn = {
	name: string;
	type: string;
	description?: string;
	defaultValue?: string;
	nullable?: boolean;
	autoIncrement?: boolean;
	ordinalPosition?: number;
	columnSize?: number;
	decimalDigits?: number;
};

export type FileLandingSpec = {
	version: 1;
	structureMode: FileStructureMode;
	landingMode: FileLandingMode;
	loadMode?: FileLoadMode;
	scopeCode?: string;
	periodCode?: string;
	expectedBatchId?: string | null;
	expectedObjectId?: number | null;
	scopeConfirmed?: boolean;
	referenceDataSourceId?: string;
	referenceTable?: string;
	targetTable: string;
	recreateConfirmed?: boolean;
	independentSourceConfirmed?: boolean;
	columns: ManagedFileColumn[];
};

export type FileTargetColumnValidationIssue = {
	index: number;
	code: "REQUIRED" | "INVALID_IDENTIFIER" | "DUPLICATE";
	message: string;
};

const TARGET_IDENTIFIER_PATTERN = /^[A-Za-z_][A-Za-z0-9_]*$/;

export const isTargetFieldIdentifier = (value: string): boolean => TARGET_IDENTIFIER_PATTERN.test(value.trim());

export const normalizeTargetFieldKey = (value: string): string =>
	value
		.trim()
		.toLocaleLowerCase()
		.replace(/[\s_]+/g, "");

const orderedTargetColumns = (columns: TargetSchemaColumn[]): TargetSchemaColumn[] =>
	columns
		.map((column, index) => ({ ...column, ordinalPosition: column.ordinalPosition ?? index + 1 }))
		.sort((left, right) => (left.ordinalPosition ?? 0) - (right.ordinalPosition ?? 0));

/** Writes one target column's name, type and size onto a file column and marks it matched. */
export const applyTargetColumn = (source: ManagedFileColumn, target: TargetSchemaColumn): ManagedFileColumn => {
	const type = target.type || source.type;
	const normalizedType = type.trim().toLocaleLowerCase();
	const stringLike = /char|text|string/.test(normalizedType);
	const numeric = /numeric|decimal/.test(normalizedType);
	return {
		...source,
		name: target.name,
		type,
		description: target.description,
		length: stringLike && target.columnSize ? target.columnSize : source.length,
		precision: numeric && target.columnSize ? target.columnSize : source.precision,
		scale: numeric && target.decimalDigits !== undefined ? target.decimalDigits : source.scale,
		_odsMatched: true,
	};
};

/**
 * Matches file columns to target columns: exact name or header first, then the target's description
 * (e.g. a model field's Chinese name), then names that differ only in case, spaces or underscores.
 */
export const applyTargetSchemaTemplate = (
	fileColumns: ManagedFileColumn[],
	targetColumns: TargetSchemaColumn[],
): ManagedFileColumn[] => {
	const ordered = orderedTargetColumns(targetColumns);
	const consumed = new Set<string>();

	return fileColumns.map((source) => {
		const keys = [source.name.trim(), source.label?.trim()].filter((value): value is string => Boolean(value));
		const normalizedKeys = keys.map(normalizeTargetFieldKey);
		const pick = (matches: (target: TargetSchemaColumn) => boolean) =>
			ordered.find((target) => !consumed.has(target.name) && matches(target));
		const target =
			pick((candidate) => keys.includes(candidate.name)) ??
			pick((candidate) => Boolean(candidate.description?.trim() && keys.includes(candidate.description.trim()))) ??
			pick((candidate) => normalizedKeys.includes(normalizeTargetFieldKey(candidate.name)));
		if (!target) return { ...source, _odsMatched: false };
		consumed.add(target.name);
		return applyTargetColumn(source, target);
	});
};

export const fillUnmatchedByPosition = (
	fileColumns: ManagedFileColumn[],
	targetColumns: TargetSchemaColumn[],
	fileAutoId = false,
): ManagedFileColumn[] => {
	const ordered = orderedTargetColumns(targetColumns);
	const alreadyMatched = new Set(
		fileColumns.filter((column) => column._odsMatched).map((column) => column.name.toLocaleLowerCase()),
	);
	const available = ordered.filter((column) => {
		const name = column.name.trim().toLocaleLowerCase();
		return (
			!column.autoIncrement && !name.startsWith("_dts_") && !(fileAutoId && name === "id") && !alreadyMatched.has(name)
		);
	});
	let availableIndex = 0;

	return fileColumns.map((source) => {
		if (source._odsMatched) return source;
		const target = available[availableIndex++];
		return target ? applyTargetColumn(source, target) : source;
	});
};

export const validateFileTargetColumns = (columns: ManagedFileColumn[]): FileTargetColumnValidationIssue[] => {
	const normalizedNames = columns.map((column) => column.name.trim().toLocaleLowerCase());
	const duplicateNames = new Set(
		normalizedNames.filter((name, index) => Boolean(name) && normalizedNames.indexOf(name) !== index),
	);

	return columns.flatMap<FileTargetColumnValidationIssue>((column, index) => {
		const name = column.name.trim();
		if (!name) return [{ index, code: "REQUIRED" as const, message: "目标字段名不能为空" }];
		if (!TARGET_IDENTIFIER_PATTERN.test(name)) {
			return [
				{
					index,
					code: "INVALID_IDENTIFIER" as const,
					message: "目标字段名只能包含字母、数字和下划线，且不能以数字开头",
				},
			];
		}
		if (duplicateNames.has(name.toLocaleLowerCase())) {
			return [{ index, code: "DUPLICATE" as const, message: "目标字段名不能重复" }];
		}
		return [];
	});
};
