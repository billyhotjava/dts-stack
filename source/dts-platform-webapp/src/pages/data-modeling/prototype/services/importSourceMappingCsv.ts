import Papa from "papaparse";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import { protect, unprotect } from "../ReverseImportSpreadsheet";
import { isCurrentImportSource } from "./importSourceMapping";

/**
 * S106 F3-T01: a mapping sheet (source_name, table_name, asset_key) assigns many dbt sources to platform sources at
 * once. It ranks above automatic matching and below mappings already chosen on the page, which it never overwrites.
 * Like the settings sheet (F2-T03) it is applied all-or-nothing, with formula characters escaped on export.
 */
export const SOURCE_MAPPING_COLUMNS = ["source_name", "table_name", "asset_key"] as const;
const MAX_ROWS = 20_000;

type SourceRelation = readonly [string, string, string?];

/** dbt source ids are source.<project>.<source_name>.<table_name>; other relations keep their name as table. */
export function sourceParts([id, name]: SourceRelation): { sourceName: string; tableName: string } {
	const parts = id.split(".");
	return parts.length >= 4 && parts[0] === "source"
		? { sourceName: parts[2], tableName: parts.slice(3).join(".") }
		: { sourceName: "", tableName: name };
}

const rowKey = (sourceName: string, tableName: string) => `${sourceName.toLowerCase()}\u0000${tableName.toLowerCase()}`;

export function exportSourceMappingSheet(
	relations: SourceRelation[],
	sources: WarehousePlanSourceBindingView[],
	mappings: Record<string, string>,
): string {
	const bindings = new Map(sources.map((source) => [source.bindingId, source]));
	const rows = relations.map((relation) => {
		const { sourceName, tableName } = sourceParts(relation);
		const mapped = mappings[relation[0]] ? bindings.get(mappings[relation[0]])?.locator?.assetId : undefined;
		return [sourceName, tableName, mapped || relation[2] || ""].map((value) => protect(value || ""));
	});
	return `﻿${Papa.unparse({ fields: [...SOURCE_MAPPING_COLUMNS], data: rows })}`;
}

export type SourceMappingSheetResult =
	| { ok: true; applied: Record<string, string>; keptExisting: string[] }
	| { ok: false; errors: string[] };

export function importSourceMappingSheet(
	text: string,
	relations: SourceRelation[],
	sources: WarehousePlanSourceBindingView[],
	mappings: Record<string, string>,
): SourceMappingSheetResult {
	const parsed = Papa.parse<Record<string, string>>(text.replace(/^﻿/, ""), { header: true, skipEmptyLines: true });
	const headers = parsed.meta.fields || [];
	const missing = SOURCE_MAPPING_COLUMNS.filter((column) => !headers.includes(column));
	if (missing.length) return { ok: false, errors: [`缺少列：${missing.join("、")}`] };
	if (parsed.data.length > MAX_ROWS) return { ok: false, errors: [`超过 ${MAX_ROWS} 行`] };

	const byName = new Map(
		relations.map((relation) => {
			const { sourceName, tableName } = sourceParts(relation);
			return [rowKey(sourceName, tableName), relation] as const;
		}),
	);
	const byAsset = new Map<string, WarehousePlanSourceBindingView[]>();
	for (const source of sources) {
		const assetId = source.locator?.assetId;
		if (!assetId || !isCurrentImportSource(source)) continue;
		byAsset.set(assetId.toLowerCase(), [...(byAsset.get(assetId.toLowerCase()) || []), source]);
	}

	const errors: string[] = [];
	const seen = new Set<string>();
	const applied: Record<string, string> = {};
	const keptExisting: string[] = [];
	parsed.data.forEach((raw, index) => {
		const line = index + 2;
		const sourceName = unprotect(raw.source_name);
		const tableName = unprotect(raw.table_name);
		const assetKey = unprotect(raw.asset_key);
		const relation = byName.get(rowKey(sourceName, tableName));
		const label = sourceName ? `${sourceName}.${tableName}` : tableName;
		if (!relation) {
			errors.push(`第 ${line} 行：来源 ${label || "（空）"} 不是所选模型需要的来源`);
			return;
		}
		if (seen.has(relation[0])) {
			errors.push(`第 ${line} 行：来源 ${label} 重复`);
			return;
		}
		seen.add(relation[0]);
		if (!assetKey) return;
		const candidates = byAsset.get(assetKey.toLowerCase()) || [];
		if (candidates.length !== 1) {
			errors.push(
				candidates.length
					? `第 ${line} 行：资产 ${assetKey} 对应多个已确认来源，请在页面上明确选择`
					: `第 ${line} 行：资产 ${assetKey} 不是当前规划已确认且可用的来源`,
			);
			return;
		}
		const bindingId = candidates[0].bindingId;
		const existing = mappings[relation[0]];
		if (existing && existing !== bindingId) {
			keptExisting.push(label);
			return;
		}
		if (existing !== bindingId) applied[relation[0]] = bindingId;
	});
	return errors.length ? { ok: false, errors } : { ok: true, applied, keptExisting };
}
