import type { DataMartView } from "@/features/modeling/contracts/dataMartContract";
import type { DimensionDefinitionView } from "@/features/modeling/contracts/dimensionDefinitionContract";
import type { SubjectDomainView } from "@/features/modeling/contracts/subjectDomainContract";
import { listDataMarts } from "../dataMartApi";
import { getModelSpecCreationContext, initializeModelSpecCreationContext } from "../modelSpecApi";
import * as platformApi from "../platformApi";
import { listBusinessProcessesApi, type Sprint64BusinessProcess } from "../sprint64GovernanceApi";
import { listSubjectDomains } from "../subjectDomainApi";
import {
	getWarehousePlan,
	getWarehousePlanCategories,
	getWarehousePlanSources,
	type WarehousePlanCategoryBindingView,
	type WarehousePlanSourceBindingView,
} from "../warehousePlanApi";

export type ModelingImportContextHeader = {
	id: string;
	code: string;
	name: string;
};

export type ModelingImportDomainBinding = WarehousePlanCategoryBindingView;
export type ModelingImportSourceBinding = WarehousePlanSourceBindingView;

export type ModelingImportContext = {
	domains: ModelingImportDomainBinding[];
	dimensionDefinitions?: DimensionDefinitionView[];
	sources: ModelingImportSourceBinding[];
	businessProcesses: Sprint64BusinessProcess[];
	dataMarts: DataMartView[];
	subjectDomains: SubjectDomainView[];
};

type CatalogDomainNode = {
	id?: unknown;
	code?: unknown;
	name?: unknown;
	lifecycleStatus?: unknown;
	parentId?: unknown;
	children?: unknown;
};

const text = (value: unknown): string => (value == null ? "" : String(value).trim());

function extractDomainNodes(raw: unknown): unknown[] {
	if (Array.isArray(raw)) return raw;
	if (!raw || typeof raw !== "object") return [];
	const record = raw as Record<string, unknown>;
	if (Array.isArray(record.tree)) return record.tree;
	if (Array.isArray(record.content)) return record.content;
	if (Array.isArray(record.data)) return record.data;
	if (record.data && typeof record.data === "object") {
		const inner = record.data as Record<string, unknown>;
		if (Array.isArray(inner.tree)) return inner.tree;
		if (Array.isArray(inner.content)) return inner.content;
	}
	return [];
}

function activeCatalogDataDomains(raw: unknown): WarehousePlanCategoryBindingView[] {
	const roots = extractDomainNodes(raw);
	const seen = new Set<string>();
	const domains: WarehousePlanCategoryBindingView[] = [];
	const visit = (nodes: unknown[]) => {
		for (const value of nodes) {
			if (!value || typeof value !== "object") continue;
			const node = value as CatalogDomainNode;
			const domainId = text(node.id);
			const code = text(node.code);
			const name = text(node.name);
			const lifecycleStatus = text(node.lifecycleStatus).toUpperCase();
			if (domainId && (name || code) && (!lifecycleStatus || lifecycleStatus === "ACTIVE") && !seen.has(domainId)) {
				seen.add(domainId);
				domains.push({
					domainId,
					confirmationStatus: "CONFIRMED",
					resolutionStatus: "AVAILABLE",
					name: name || code,
					...(code ? { code } : {}),
				});
			}
			if (Array.isArray(node.children)) visit(node.children);
		}
	};
	visit(roots);
	return domains;
}

async function loadActiveCatalogDomains(): Promise<WarehousePlanCategoryBindingView[]> {
	const fromTree = activeCatalogDataDomains(await platformApi.getDomainTree().catch(() => null));
	if (fromTree.length > 0) return fromTree;
	try {
		const fetchList = platformApi.listDomains;
		if (typeof fetchList !== "function") return [];
		return activeCatalogDataDomains(await fetchList(0, 500, ""));
	} catch {
		return [];
	}
}

/**
 * Compatibility boundary for the current import API. Prototype pages consume a
 * neutral modeling context and do not expose the retired planning workflow.
 */
export async function listModelingImportContexts(
	departmentCode: string,
	departmentName: string,
	initialize = false,
): Promise<{ plans: ModelingImportContextHeader[]; writable: boolean }> {
	const context = initialize
		? await initializeModelSpecCreationContext(departmentCode)
		: await getModelSpecCreationContext(departmentCode);
	if (context.departmentCode !== departmentCode) throw new Error("返回的建模部门与所选部门不一致。");
	if (!context.writable) return { plans: [], writable: false };
	if (!context.planId) {
		if (initialize) throw new Error("建模部门初始化未完成，请重新开始识别。");
		return { plans: [], writable: true };
	}
	const plan = await getWarehousePlan(context.planId);
	if (plan.id !== context.planId || plan.ownerDepartmentId !== departmentCode) {
		throw new Error("数仓规划归属与所选部门不一致。");
	}
	if (plan.lifecycleStatus === "ARCHIVED" || plan.lifecycleStatus === "PUBLISHED") {
		return { plans: [], writable: false };
	}
	return { plans: [{ id: plan.id, code: plan.code, name: departmentName }], writable: true };
}

export async function resolveDefaultModelingContextId(): Promise<string> {
	return (await getModelSpecCreationContext()).planId || "";
}

type SourcePageLoader = (
	contextId: string,
	page: number,
	size: number,
) => Promise<{ bindings: WarehousePlanSourceBindingView[]; totalPages?: number }>;

export async function collectCurrentWarehousePlanSources(
	contextId: string,
	loadPage: SourcePageLoader = getWarehousePlanSources,
): Promise<WarehousePlanSourceBindingView[]> {
	const pageSize = 200;
	const sources: WarehousePlanSourceBindingView[] = [];
	let page = 0;
	let totalPages = 1;
	do {
		const inventory = await loadPage(contextId, page, pageSize);
		sources.push(
			...inventory.bindings.filter(
				(item) =>
					item.confirmationStatus === "CONFIRMED" &&
					item.resolutionStatus === "AVAILABLE" &&
					item.freshness === "CURRENT",
			),
		);
		totalPages = Math.max(1, inventory.totalPages ?? 1);
		page += 1;
	} while (page < totalPages);
	return sources;
}

export async function loadModelingImportContext(contextId: string): Promise<ModelingImportContext> {
	if (!contextId) return { domains: [], sources: [], businessProcesses: [], dataMarts: [], subjectDomains: [] };
	const [categories, globalDomains, sources, dataMarts, subjectDomains, dimensionDefinitions] = await Promise.all([
		getWarehousePlanCategories(contextId).catch(() => ({ value: { domainBindings: [] } })),
		loadActiveCatalogDomains(),
		collectCurrentWarehousePlanSources(contextId),
		listDataMarts({ status: "CURRENT", offset: 0, limit: 100 }),
		listSubjectDomains({ status: "CURRENT", offset: 0, limit: 100 }),
		// Dimension choices are optional in the wizard; a denied or oversized listing must not block the other choices.
		loadCurrentImportDimensions().catch(() => []),
	]);
	const legacyDomains = (categories?.value?.domainBindings || []).filter(
		(item) => item.confirmationStatus === "CONFIRMED" && item.resolutionStatus === "AVAILABLE",
	);
	const domains = globalDomains.length > 0 ? globalDomains : legacyDomains;
	const businessProcesses = (
		await Promise.all(domains.map((domain) => listBusinessProcessesApi(domain.domainId).catch(() => [])))
	)
		.flat()
		.filter((process) => process.confirmed && String(process.lifecycleStatus || "ACTIVE").toUpperCase() !== "RETIRED");
	return {
		domains,
		sources,
		businessProcesses,
		dimensionDefinitions,
		dataMarts,
		subjectDomains,
	};
}

async function loadCurrentImportDimensions(): Promise<DimensionDefinitionView[]> {
	const { listDimensionDefinitions } = await import("../dimensionDefinitionApi");
	const definitions: DimensionDefinitionView[] = [];
	const pageSize = 100;
	for (let offset = 0; offset < 10_000; offset += pageSize) {
		const page = await listDimensionDefinitions({ status: "CURRENT", offset, limit: pageSize });
		definitions.push(...page);
		if (page.length < pageSize) return definitions;
	}
	throw new Error("可用维度定义超过导入选择上限，请缩小可见范围后重试");
}
