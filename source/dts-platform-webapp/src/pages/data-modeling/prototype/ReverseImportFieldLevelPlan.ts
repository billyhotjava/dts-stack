import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import { normalizeClassification } from "@/utils/classification";
import { belowImportFloor, packageClassificationFloor } from "./ReverseImportPackageMetadata";

type Overrides = Record<string, ModelSpecImportSemanticOverride>;
export type ImportClassificationFloors = Record<string, string>;
export const FIELD_LEVEL_ROWS_LIMIT = 100_000;
export type FieldLevelPlan =
	| { ok: true; changes: Overrides; changedFields: number; confirmedFields: number }
	| { ok: false; errors: string[] };

/** Shared planning rules for CSV rows and direct confirmation; callers supply decoded identities. */
export function planFieldLevelRows(
	rows: Record<string, string>[],
	inspection: DbtArchiveInspection,
	effective: Overrides,
	floors: ImportClassificationFloors,
	options: { confirmAll?: boolean } = {},
): FieldLevelPlan {
	if (rows.length > FIELD_LEVEL_ROWS_LIMIT) return { ok: false, errors: ["字段数量超过单次确认上限，请缩小范围"] };
	const fields = new Set(
		inspection.package.models.flatMap((model) =>
			(model.columns || []).map((column) => `${model.dbtUniqueId}\0${column.name}`),
		),
	);
	const models = new Map(inspection.package.models.map((model) => [model.dbtUniqueId, model]));
	const seen = new Set<string>(),
		errors: string[] = [],
		changes: Overrides = {};
	let changedFields = 0;
	rows.forEach((raw, index) => {
		const row = raw;
		const id = `${row.unique_id}\0${row.field}`;
		const error = (message: string) =>
			errors.push(
				options.confirmAll ? `${row.unique_id} / ${row.field}：${message}` : `第 ${index + 2} 行：${message}`,
			);
		if (!fields.has(id)) {
			error("模型或字段不在当前导入包中");
			return;
		}
		if (seen.has(id)) {
			error("模型字段重复");
			return;
		}
		seen.add(id);
		if (row.upstream_level !== (floors[row.unique_id] || "")) {
			error("upstream_level 为只读列，请重新导出");
			return;
		}
		const model = models.get(row.unique_id);
		const packageFloor = model ? packageClassificationFloor(model) : "";
		if ((row.package_floor || "") !== packageFloor) {
			error("package_floor 为只读列，请重新导出");
			return;
		}
		const before = effective[row.unique_id] || { modelUniqueId: row.unique_id };
		const old = before.standardBindings?.find((binding) => binding.fieldName === row.field);
		const level = row.confirmed_level ? normalizeClassification(row.confirmed_level, undefined) : undefined;
		if (row.confirmed_level && !level) {
			error("confirmed_level 密级无效");
			return;
		}
		// Same rule as every other entry point: only the compliance floors bind; earlier draft values may be lowered.
		// A blank level leaves the field unconfirmed, which only a package floor (already applied) forbids.
		if (model && (level || packageFloor) && belowImportFloor(model, level || "", floors)) {
			error("确认密级不能低于包内声明下限或上游封存密级");
			return;
		}
		const changed = (level || "") !== (old?.securityLevel || "");
		if (!changed && !options.confirmAll) return;
		const next = changes[row.unique_id] || { ...before, standardBindings: [...(before.standardBindings || [])] };
		const bindings = next.standardBindings || [],
			target = bindings.findIndex((binding) => binding.fieldName === row.field);
		const binding = { ...old, fieldName: row.field, securityLevel: level };
		if (target < 0) bindings.push(binding);
		else bindings[target] = binding;
		next.standardBindings = bindings;
		changes[row.unique_id] = next;
		if (changed) changedFields++;
	});
	return errors.length ? { ok: false, errors } : { ok: true, changes, changedFields, confirmedFields: rows.length };
}

/** An explicit confirmation freezes all selected columns, including values that were inherited unchanged. */
export function planFieldLevelConfirmation(
	inspection: DbtArchiveInspection,
	effective: Overrides,
	floors: ImportClassificationFloors,
	requestedLevel: string,
): FieldLevelPlan {
	const level = normalizeClassification(requestedLevel, undefined);
	if (!level) return { ok: false, errors: ["请选择有效的确认密级"] };
	if (!inspection.package.models.length) return { ok: false, errors: ["请选择要确认的模型范围"] };
	const rows: Record<string, string>[] = [];
	for (const model of inspection.package.models) {
		if (!model.columns?.length) return { ok: false, errors: [`${model.dbtUniqueId} 尚未提供字段契约，整批未确认`] };
		for (const column of model.columns) {
			if (rows.length >= FIELD_LEVEL_ROWS_LIMIT) return { ok: false, errors: ["字段数量超过单次确认上限，请缩小范围"] };
			rows.push({
				unique_id: model.dbtUniqueId,
				field: column.name,
				upstream_level: floors[model.dbtUniqueId] || "",
				package_floor: packageClassificationFloor(model),
				confirmed_level: level,
			});
		}
	}
	return planFieldLevelRows(rows, inspection, effective, floors, { confirmAll: true });
}
