import type {
	CardData,
	DataTransformComputeOp,
	DataTransformConfig,
	DataTransformFilterOp,
	DataTransformStep,
} from "../types";

/**
 * Pure, safe, declarative data transform pipeline (Sprint113 S9/T03).
 *
 * Uses explicit structured step handlers only (zero dynamic script execution)
 * and standard ES2020 array/object operations for Chrome 95 compatibility.
 */

function findColumnIndex(
	cols: Array<{ name: string; display_name: string; base_type: string }>,
	fieldName: string,
): number {
	const target = String(fieldName || "").trim();
	if (!target) return -1;
	for (let i = 0; i < cols.length; i += 1) {
		if (cols[i].name === target || cols[i].display_name === target) {
			return i;
		}
	}
	const lowered = target.toLowerCase();
	for (let i = 0; i < cols.length; i += 1) {
		if (cols[i].name.toLowerCase() === lowered || cols[i].display_name.toLowerCase() === lowered) {
			return i;
		}
	}
	return -1;
}

function parseFiniteNumber(value: unknown): number | null {
	if (typeof value === "number") {
		return Number.isFinite(value) ? value : null;
	}
	if (typeof value === "string") {
		const trimmed = value.trim();
		if (!trimmed) return null;
		const parsed = Number(trimmed);
		return Number.isFinite(parsed) ? parsed : null;
	}
	return null;
}

function matchesFilter(cell: unknown, operator: DataTransformFilterOp, rawTarget: string): boolean {
	const cellStr = cell == null ? "" : String(cell);
	const targetStr = String(rawTarget ?? "");
	const cellNum = parseFiniteNumber(cell);
	const targetNum = parseFiniteNumber(targetStr);
	const bothNumeric = cellNum !== null && targetNum !== null;

	switch (operator) {
		case "equals":
			if (bothNumeric) return cellNum === targetNum;
			return cellStr === targetStr;
		case "notEquals":
			if (bothNumeric) return cellNum !== targetNum;
			return cellStr !== targetStr;
		case "contains":
			return cellStr.toLowerCase().includes(targetStr.toLowerCase());
		case "gt":
			if (bothNumeric) return cellNum > targetNum;
			return cellStr > targetStr;
		case "lt":
			if (bothNumeric) return cellNum < targetNum;
			return cellStr < targetStr;
		case "gte":
			if (bothNumeric) return cellNum >= targetNum;
			return cellStr >= targetStr;
		case "lte":
			if (bothNumeric) return cellNum <= targetNum;
			return cellStr <= targetStr;
		default:
			return true;
	}
}

function compareCells(a: unknown, b: unknown, order: "asc" | "desc"): number {
	const aEmpty = a == null || a === "";
	const bEmpty = b == null || b === "";
	if (aEmpty && bEmpty) return 0;
	if (aEmpty) return 1;
	if (bEmpty) return -1;

	const dir = order === "desc" ? -1 : 1;
	const aNum = parseFiniteNumber(a);
	const bNum = parseFiniteNumber(b);
	if (aNum !== null && bNum !== null) {
		return (aNum - bNum) * dir;
	}
	return String(a).localeCompare(String(b), "zh-CN") * dir;
}

function computeArithmetic(left: number, right: number, operator: DataTransformComputeOp): number | null {
	switch (operator) {
		case "add":
			return left + right;
		case "sub":
			return left - right;
		case "mul":
			return left * right;
		case "div":
			return right === 0 ? null : left / right;
		default:
			return null;
	}
}

function applyStep(cardData: CardData, step: DataTransformStep): CardData {
	if (!step || typeof step !== "object") return cardData;
	const cols = Array.isArray(cardData.cols) ? cardData.cols : [];
	const rows = Array.isArray(cardData.rows) ? cardData.rows : [];

	if (step.kind === "fieldMap") {
		const validMappings = (Array.isArray(step.mappings) ? step.mappings : [])
			.map((item) => ({
				source: String(item?.source ?? "").trim(),
				target: String(item?.target ?? "").trim(),
			}))
			.filter((item) => item.source.length > 0);
		if (validMappings.length === 0) return cardData;

		if (step.pickOnly) {
			const pickedCols: Array<{ name: string; display_name: string; base_type: string }> = [];
			const pickedIdxs: number[] = [];
			for (const mapping of validMappings) {
				const idx = findColumnIndex(cols, mapping.source);
				if (idx < 0) continue;
				const nextName = mapping.target || cols[idx].name;
				pickedCols.push({
					name: nextName,
					display_name: nextName,
					base_type: cols[idx].base_type,
				});
				pickedIdxs.push(idx);
			}
			if (pickedCols.length === 0) return cardData;
			return {
				...cardData,
				cols: pickedCols,
				rows: rows.map((row) => pickedIdxs.map((idx) => row[idx])),
			};
		}

		const renameByIndex = new Map<number, string>();
		for (const mapping of validMappings) {
			const idx = findColumnIndex(cols, mapping.source);
			if (idx >= 0 && mapping.target) {
				renameByIndex.set(idx, mapping.target);
			}
		}
		if (renameByIndex.size === 0) return cardData;
		return {
			...cardData,
			cols: cols.map((col, idx) => {
				const renamed = renameByIndex.get(idx);
				return renamed ? { ...col, name: renamed, display_name: renamed } : col;
			}),
		};
	}

	if (step.kind === "filter") {
		const idx = findColumnIndex(cols, step.field);
		if (idx < 0) return cardData;
		return {
			...cardData,
			rows: rows.filter((row) => matchesFilter(row[idx], step.operator, step.value)),
		};
	}

	if (step.kind === "sort") {
		const idx = findColumnIndex(cols, step.field);
		if (idx < 0) return cardData;
		const order = step.order === "desc" ? "desc" : "asc";
		const copied = rows.slice();
		copied.sort((a, b) => compareCells(a[idx], b[idx], order));
		return {
			...cardData,
			rows: copied,
		};
	}

	if (step.kind === "limit") {
		const count = Number(step.count);
		if (!Number.isFinite(count) || count < 0) return cardData;
		return {
			...cardData,
			rows: rows.slice(0, Math.floor(count)),
		};
	}

	if (step.kind === "compute") {
		const outputField = String(step.outputField ?? "").trim();
		const leftIdx = findColumnIndex(cols, step.leftField);
		if (!outputField || leftIdx < 0) return cardData;

		const useConstant =
			step.rightMode === "constant" ||
			(!String(step.rightField ?? "").trim() && step.rightConstant !== undefined);
		const rightIdx = useConstant ? -1 : findColumnIndex(cols, String(step.rightField ?? ""));
		if (!useConstant && rightIdx < 0) return cardData;

		const constantVal = parseFiniteNumber(step.rightConstant) ?? 0;
		const existingOutIdx = findColumnIndex(cols, outputField);

		const nextCols =
			existingOutIdx >= 0
				? cols.slice()
				: [...cols, { name: outputField, display_name: outputField, base_type: "type/Float" }];
		const nextRows = rows.map((row) => {
			const leftNum = parseFiniteNumber(row[leftIdx]);
			const rightNum = useConstant ? constantVal : parseFiniteNumber(row[rightIdx]);
			const computed =
				leftNum !== null && rightNum !== null ? computeArithmetic(leftNum, rightNum, step.operator) : null;
			const copy = row.slice();
			if (existingOutIdx >= 0) {
				copy[existingOutIdx] = computed;
			} else {
				copy.push(computed);
			}
			return copy;
		});

		return {
			...cardData,
			cols: nextCols,
			rows: nextRows,
		};
	}

	if (step.kind === "map-values") {
		const idx = findColumnIndex(cols, step.field);
		if (idx < 0) return cardData;
		const mappings = step.mappings && typeof step.mappings === "object" ? step.mappings : {};
		const hasDefault = step.defaultValue !== undefined;
		return {
			...cardData,
			rows: rows.map((row) => {
				const cell = row[idx];
				const key = cell == null ? "" : String(cell);
				const copy = row.slice();
				if (Object.prototype.hasOwnProperty.call(mappings, key)) {
					copy[idx] = mappings[key];
				} else if (hasDefault) {
					copy[idx] = step.defaultValue;
				}
				return copy;
			}),
		};
	}

	return cardData;
}

/** Applies a declarative transform pipeline to CardData without mutating the input. */
export function applyDataTransform(cardData: CardData, config?: DataTransformConfig | null): CardData {
	if (!cardData || !config || !config.enabled || !Array.isArray(config.steps) || config.steps.length === 0) {
		return cardData;
	}
	let current: CardData = cardData;
	for (const step of config.steps) {
		current = applyStep(current, step);
	}
	return current;
}

/** Convenience helper for transforming plain object row arrays with the same pipeline. */
export function applyDataTransformRows(
	rows: Record<string, unknown>[],
	config?: DataTransformConfig | null,
): Record<string, unknown>[] {
	if (!Array.isArray(rows) || rows.length === 0) return [];
	if (!config || !config.enabled || !Array.isArray(config.steps) || config.steps.length === 0) {
		return rows;
	}
	const keySet = new Set<string>();
	const keys: string[] = [];
	for (const row of rows) {
		for (const k of Object.keys(row || {})) {
			if (!keySet.has(k)) {
				keySet.add(k);
				keys.push(k);
			}
		}
	}
	const asCard: CardData = {
		cols: keys.map((k) => ({ name: k, display_name: k, base_type: "type/Text" })),
		rows: rows.map((row) => keys.map((k) => row?.[k])),
	};
	const transformed = applyDataTransform(asCard, config);
	return transformed.rows.map((tuple) => {
		const obj: Record<string, unknown> = {};
		transformed.cols.forEach((col, index) => {
			obj[col.name] = tuple[index];
		});
		return obj;
	});
}
