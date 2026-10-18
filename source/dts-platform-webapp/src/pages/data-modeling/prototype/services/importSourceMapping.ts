import type { DbtArchiveInspection, ModelPackageJson, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";

/** [dbt source id, name, platform asset key from the offline kit when present]. */
type SourceRelation = readonly [string, string, string?];

export type PreviewReadinessInput = {
	inspection: DbtArchiveInspection | null;
	planId: string;
	selected: string[];
	packageDomains: string[];
	domainMappings: Record<string, string>;
	semanticOverrides: Record<string, ModelSpecImportSemanticOverride>;
	sources?: WarehousePlanSourceBindingView[];
	sourceMappings?: Record<string, string>;
};

export function isCurrentImportSource(source: WarehousePlanSourceBindingView): boolean {
	return (
		source.confirmationStatus === "CONFIRMED" &&
		source.resolutionStatus === "AVAILABLE" &&
		source.freshness === "CURRENT"
	);
}

function matchingImportSources([id, name, assetKey]: SourceRelation, sources: WarehousePlanSourceBindingView[]) {
	// S106 F3-T01: a source written from the offline kit names its platform asset; that is an exact identity,
	// so it decides alone and name matching is never consulted for it.
	if (assetKey) {
		return sources.filter((source) => isCurrentImportSource(source) && source.locator?.assetId === assetKey);
	}
	const tableName = name.split(".").pop() || name;
	const names = new Set([tableName, `ods_${tableName}`]);
	return sources.filter(
		(source) =>
			isCurrentImportSource(source) &&
			([
				source.bindingId,
				source.sourceId,
				source.locator?.uniqueId,
				source.locator?.objectName,
				source.displayName,
			].some((value) => Boolean(value && (value === id || value === name))) ||
				[source.locator?.objectName, source.displayName?.split(/[\s/.]+/).pop()].some((value) =>
					Boolean(value && names.has(value)),
				)),
	);
}

/** Only unique, current confirmed matches are proposed; explicit mappings are retained. */
export function suggestImportSourceMappings(
	relations: SourceRelation[],
	sources: WarehousePlanSourceBindingView[],
	existing: Record<string, string>,
) {
	const mappings = { ...existing };
	for (const relation of relations) {
		if (mappings[relation[0]]) continue;
		const matches = matchingImportSources(relation, sources);
		if (matches.length === 1) mappings[relation[0]] = matches[0].bindingId;
	}
	return mappings;
}

/** External sources reachable from the selection, including dependencies of upstream models. */
export function requiredImportSources(modelPackage: ModelPackageJson, selected: string[]): SourceRelation[] {
	const sourceNames = new Map((modelPackage.sources || []).map((source) => [source.dbtUniqueId, source.name]));
	const assetKeys = new Map((modelPackage.sources || []).map((source) => [source.dbtUniqueId, source.assetKey || undefined]));
	const models = new Map(modelPackage.models.map((model) => [model.dbtUniqueId, model]));
	const nodes = new Map<string, { dbtUniqueId: string; dependencies?: string[] }>([
		...(modelPackage.technicalNodes || []).map((node) => [node.dbtUniqueId, node] as const),
		...modelPackage.models.map((model) => [model.dbtUniqueId, model] as const),
	]);
	const relations = new Map<string, string>();
	const pending = [...selected];
	const visited = new Set<string>();
	while (pending.length) {
		const id = pending.pop()!;
		if (visited.has(id)) continue;
		visited.add(id);
		if (sourceNames.has(id) || id.startsWith("source.")) {
			relations.set(id, sourceNames.get(id) || id);
			continue;
		}
		for (const dependency of nodes.get(id)?.dependencies || []) pending.push(dependency);
		for (const source of models.get(id)?.semantics?.sourceRefs || []) {
			const ref = source.ref?.trim();
			if (!ref) continue;
			if (source.kind?.trim().toUpperCase() === "DBT_MODEL" && nodes.has(ref)) {
				pending.push(ref);
				continue;
			}
			relations.set(ref, sourceNames.get(ref) || ref);
		}
	}
	return Array.from(relations.entries()).map(([id, name]) => [id, name, assetKeys.get(id)] as const);
}

export function resolveImportSourceReadiness(
	modelPackage: ModelPackageJson,
	selected: string[],
	sources: WarehousePlanSourceBindingView[],
	existing: Record<string, string>,
) {
	const relations = requiredImportSources(modelPackage, selected);
	const mappings = suggestImportSourceMappings(relations, sources, existing);
	const issues: string[] = [];
	for (const [id, name, assetKey] of relations) {
		const mapped = mappings[id];
		if (mapped) {
			const binding = sources.find((source) => source.bindingId === mapped);
			if (!binding || !isCurrentImportSource(binding)) {
				issues.push(`来源 ${name}：所选映射已失效，请重新选择已确认且当前可用的来源`);
			}
		} else if (matchingImportSources([id, name, assetKey], sources).length > 1) {
			issues.push(`来源 ${name}：匹配到多个已确认来源，请明确选择一个`);
		} else if (assetKey) {
			issues.push(`来源 ${name}：离线开发包中的资产在当前规划没有已确认且可用的来源，请确认来源或重新导出开发包`);
		} else {
			issues.push(`来源 ${name}：未找到已确认且当前可用的来源，请先登记并确认来源，或取消勾选依赖该来源的模型`);
		}
	}
	return { relations, mappings, issues };
}
