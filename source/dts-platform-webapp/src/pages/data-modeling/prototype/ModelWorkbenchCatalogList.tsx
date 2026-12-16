import { message } from "antd";
import { RefreshCw, Search } from "lucide-react";
import { useCallback, useEffect, useMemo, useState } from "react";
import { MODEL_CURRENT_PROGRESS_LABELS, type ModelCurrentProgressState } from "@/api/modelCurrentProgress";
import {
	getModelWorkbenchSummaries,
	MODEL_WORKBENCH_SUMMARY_LIMIT,
	type ModelWorkbenchSummary,
} from "@/api/modelDeliveryStatusApi";
import {
	listModelWorkbenchCatalogPage,
	type ModelWorkbenchCatalogEntry,
	type ModelWorkbenchCatalogPage,
	type ModelWorkbenchCatalogPageParams,
} from "@/api/modelSpecApi";
import type { CatalogDomain } from "@/api/services/catalogDomainService";
import { actionColumn, type CompactColumns, CompactTable } from "@/components/table";
import type { DimensionDefinitionView } from "@/features/modeling/contracts/dimensionDefinitionContract";
import type { ModelSpecLayer, ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { useRouter } from "@/routes/hooks";
import { dataModelingPath } from "../navigation";
import {
	type BatchActionKind,
	type BatchEligibilityContext,
	type BatchEligibilityResult,
	compareCatalogEntriesBySort,
	DEFAULT_MODEL_CATALOG_SORT,
	evaluateBatchActionEligibility,
	formatBatchSkippedTooltip,
	formatCatalogUpdatedAt,
	getModelCheckboxState,
	MAX_BATCH_SELECTION,
	MODEL_CATALOG_SORT_OPTIONS,
	type ModelCatalogSortKey,
} from "./modelCatalogBatchEligibility";
import { ModelRecomputePreviewAction } from "./ModelRecomputePreviewAction";
import { ModelWorkbenchBatchModal } from "./ModelWorkbenchBatchModal";
import { ModelWorkbenchCreateMenu } from "./ModelWorkbenchCreateMenu";
import { ModelWorkbenchDialog } from "./ModelWorkbenchDialog";
import { ModelBuildSummaryCell } from "./ModelWorkbenchSummaryCells";
import { OdsTemplateCatalogPanel } from "./OdsTemplateCatalogPanel";
import { Button, RequestState } from "./PrototypePrimitives";
import { ResModelDialog } from "./ResModelDialog";
import type { ModelCreateKind } from "./services/modelWorkbenchService";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";
import { useModelAccess, useModelingAuthorization } from "./useModelingAccess";
import { planDepartmentOptionLabel, useModelPlanDepartments } from "./useModelPlanDepartments";
import "./modeling-workbench.css";

const MODEL_TYPE_LABEL: Record<string, string> = {
	SOURCE: "贴源表",
	DIMENSION: "维度表",
	FACT: "明细表",
	SUMMARY: "汇总表",
	APPLICATION: "应用表",
};

const DEFAULT_PAGE_SIZE = 10;
/** Rows whose delivery is still running are re-read on this cadence; settled rows are not. */
const RUNNING_BUILD_REFRESH_MS = 10000;

type CatalogEntryWithTimestamp = ModelWorkbenchCatalogEntry & {
	updatedAt?: string | null;
	lastModifiedAt?: string | null;
};

type CatalogRow = {
	id: string;
	name: string;
	code: string;
	type: string;
	objectType: ModelWorkbenchCatalogEntry["objectType"];
	planId: string;
	domainId: string;
	layer: ModelSpecLayer | null;
	status: string;
	revision: number;
	updatedAt: string | null;
	editable: boolean;
	dimension: DimensionDefinitionView | null;
	model: ModelSpecView | null;
	open: (() => void) | null;
};

export type ModelWorkbenchCatalogListProps = {
	busy: boolean;
	scopePlanId?: string | null;
	refreshKey?: number;
	detailsReady?: boolean;
	canMaintain: boolean;
	dimensions: DimensionDefinitionView[];
	domains: CatalogDomain[];
	failureMessage: string;
	models: ModelSpecView[];
	onCloneDimension: (dimension: DimensionDefinitionView) => void;
	onChooseDimension: (dimension: DimensionDefinitionView) => void;
	onChooseModel: (model: ModelSpecView) => void;
	onOpenModelRevision?: (model: ModelSpecView, revision: number) => void;
	onOpenVersions?: (model: ModelSpecView) => void;
	onCreate: (kind: ModelCreateKind, categoryId: string) => void;
	onGoToGraphDimension: (dimension: DimensionDefinitionView) => void;
	onGoToGraphModel: (model: ModelSpecView) => void;
	onMaterialize: (models: ModelSpecView[]) => void;
	onRefresh: () => void;
	onRemoveDimension: (dimension: DimensionDefinitionView) => void;
	onRemoveModel: (model: ModelSpecView) => void;
	onRemoveModels: (models: ModelSpecView[]) => void;
};

export function ModelWorkbenchCatalogList({
	busy,
	scopePlanId,
	refreshKey = 0,
	detailsReady = true,
	canMaintain,
	dimensions,
	domains,
	failureMessage,
	models,
	onCloneDimension,
	onChooseDimension,
	onChooseModel,
	onOpenModelRevision,
	onOpenVersions,
	onCreate,
	onMaterialize,
	onRefresh,
	onRemoveDimension,
	onRemoveModel,
}: ModelWorkbenchCatalogListProps) {
	const router = useRouter();
	const permissions = useModelAccess(models.map((model) => model.id));
	const authorization = useModelingAuthorization().data;
	const canReleaseModels = authorization?.canReleaseModels === true;
	const objectAccess = useMemo(
		() => (permissions.isError ? {} : permissions.data || {}),
		[permissions.data, permissions.isError],
	);
	const [createOpen, setCreateOpen] = useState(false);
	const [resOpen, setResOpen] = useState(false);
	const openRes = () => {
		setCreateOpen(false);
		setResOpen(true);
	};
	const [catalogView, setCatalogView] = useState<"models" | "ods_templates">("models");
	const [query, setQuery] = useState("");
	const [domainFilter, setDomainFilter] = useState("");
	const [planFilter, setPlanFilter] = useState("");
	const [typeFilter, setTypeFilter] = useState<ModelWorkbenchCatalogEntry["objectType"] | "">("");
	const [layerFilter, setLayerFilter] = useState<ModelSpecLayer | "">("");
	const [statusFilter, setStatusFilter] = useState<ModelCurrentProgressState | "">("");
	const [sortKey, setSortKey] = useState<ModelCatalogSortKey>(DEFAULT_MODEL_CATALOG_SORT);
	const [catalogFailure, setCatalogFailure] = useState<string | null>(null);
	const [page, setPage] = useState(1);
	const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
	const [versionDialogModel, setVersionDialogModel] = useState<ModelSpecView | null>(null);
	const [activeBatchModal, setActiveBatchModal] = useState<BatchEligibilityResult | null>(null);

	const catalogFilters = useMemo(
		() => ({
			query: query.trim() || undefined,
			planId: scopePlanId || planFilter || undefined,
			domainId: domainFilter || undefined,
			objectType: typeFilter || undefined,
			layer: layerFilter || undefined,
			status: statusFilter || undefined,
			sort: sortKey,
		}),
		[domainFilter, layerFilter, planFilter, query, scopePlanId, sortKey, statusFilter, typeFilter],
	);
	const [catalogResult, setCatalogResult] = useState<{
		filters: typeof catalogFilters;
		page: ModelWorkbenchCatalogPage;
	} | null>(null);
	const catalogPage = catalogResult?.filters === catalogFilters ? catalogResult.page : null;
	const [catalogLoading, setCatalogLoading] = useState(true);
	const [compatibilityFallback, setCompatibilityFallback] = useState(false);
	const [selectedIds, setSelectedIds] = useState<Set<string>>(() => new Set());
	const [summaryResult, setSummaryResult] = useState<{
		identity: string;
		data: Map<string, ModelWorkbenchSummary>;
		loading: boolean;
	}>({ identity: "", data: new Map(), loading: false });
	const [selectedSummaryCache, setSelectedSummaryCache] = useState<
		Map<string, { versionKey: string; summary: ModelWorkbenchSummary }>
	>(() => new Map());
	const [crossPageSummaryLoading, setCrossPageSummaryLoading] = useState(false);
	const [runningRefreshTick, setRunningRefreshTick] = useState(0);
	const domainById = useMemo(() => new Map(domains.map((domain) => [domain.id, domain.name])), [domains]);
	const planDepartments = useModelPlanDepartments(models);
	// 只有能看到多个部门（所级账号）时才显示部门信息与筛选，部门账号只看到本部门。
	const planOptions = useMemo(
		() =>
			[...planDepartments.values()].sort((a, b) =>
				planDepartmentOptionLabel(a).localeCompare(planDepartmentOptionLabel(b), "zh-CN"),
			),
		[planDepartments],
	);
	const showDepartments =
		scopePlanId === undefined && new Set(planOptions.map((entry) => entry.departmentCode)).size > 1;
	const departmentOf = useCallback(
		(planId: string) => {
			const entry = planDepartments.get(planId);
			return entry ? planDepartmentOptionLabel(entry) : planId ? "未知部门" : "未归属规划";
		},
		[planDepartments],
	);
	const modelById = useMemo(() => new Map(models.map((model) => [model.id, model])), [models]);
	const dimensionById = useMemo(() => new Map(dimensions.map((dimension) => [dimension.id, dimension])), [dimensions]);
	const statusOptions = Object.keys(MODEL_CURRENT_PROGRESS_LABELS) as ModelCurrentProgressState[];
	const normalized = query.trim().toLowerCase();

	useEffect(() => {
		const available = new Set(models.map((model) => model.id));
		setSelectedIds((current) => new Set(Array.from(current).filter((id) => available.has(id))));
	}, [models]);

	const allLocalRows = useMemo<CatalogRow[]>(
		() =>
			models.map((model) => ({
				id: model.id,
				name: model.name,
				code: model.implementationPolicy?.physicalName || "—",
				type: MODEL_TYPE_LABEL[model.modelType] || model.modelType,
				objectType: model.modelType,
				planId: model.planId || "",
				domainId: model.domainId || "",
				layer: model.layer,
				status: model.status,
				revision: model.revision,
				updatedAt: model.updatedAt || null,
				editable:
					canMaintain &&
					objectAccess[model.id]?.canEdit === true &&
					model.compatibilityMode === "CANONICAL",
				dimension: null,
				model,
				open: () => onChooseModel(model),
			})),
		[objectAccess, canMaintain, models, onChooseModel],
	);

	const filteredLocalRows = useMemo(() => {
		const matched = allLocalRows.filter((row) => {
			if (planFilter && row.planId !== planFilter) return false;
			if (domainFilter && row.domainId !== domainFilter) return false;
			if (typeFilter && row.objectType !== typeFilter) return false;
			if (layerFilter && row.layer !== layerFilter) return false;
			if (!normalized) return true;
			return [row.name, row.code, row.type, row.status, domainById.get(row.domainId) || ""]
				.join(" ")
				.toLowerCase()
				.includes(normalized);
		});
		return [...matched].sort((left, right) => compareCatalogEntriesBySort(left, right, sortKey));
	}, [allLocalRows, domainById, domainFilter, layerFilter, normalized, planFilter, sortKey, typeFilter]);

	// biome-ignore lint/correctness/useExhaustiveDependencies: each filter/sort change intentionally resets server paging.
	useEffect(() => setPage(1), [domainFilter, layerFilter, normalized, planFilter, sortKey, statusFilter, typeFilter]);

	// biome-ignore lint/correctness/useExhaustiveDependencies: refresh delivery results without resetting list state.
	useEffect(() => {
		let active = true;
		setCatalogFailure(null);
		if (scopePlanId === null) {
			// The department has no public layer yet: nothing to page on the server, and that is not an outage.
			setCatalogResult(null);
			setCatalogLoading(false);
			setCompatibilityFallback(false);
			return;
		}
		setCatalogLoading(true);
		const requestParams = {
			page: page - 1,
			size: pageSize,
			...catalogFilters,
		} as ModelWorkbenchCatalogPageParams & { sort?: ModelCatalogSortKey };
		void listModelWorkbenchCatalogPage(requestParams)
			.then((result) => {
				if (!active) return;
				setCatalogResult({ filters: catalogFilters, page: result });
				setCompatibilityFallback(false);
			})
			.catch((error: unknown) => {
				if (!active) return;
				setCatalogResult(null);
				setCompatibilityFallback(!statusFilter);
				if (statusFilter)
					setCatalogFailure(normalizeModelingRequestFailure(error, "当前状态筛选失败，请刷新重试。").message);
			})
			.finally(() => {
				if (active) setCatalogLoading(false);
			});
		return () => {
			active = false;
		};
	}, [
		catalogFilters,
		page,
		pageSize,
		scopePlanId,
		statusFilter,
		refreshKey,
		models,
		dimensions,
		statusFilter ? runningRefreshTick : 0,
	]);

	const serverRows = useMemo<CatalogRow[]>(
		() =>
			(catalogPage?.content || [])
				.filter((entry) => entry.kind === "MODEL_SPEC")
				.map((rawEntry) => {
					const entry = rawEntry as CatalogEntryWithTimestamp;
					const model = entry.kind === "MODEL_SPEC" ? modelById.get(entry.id) || null : null;
					const dimension = entry.kind === "DIMENSION_DEFINITION" ? dimensionById.get(entry.id) || null : null;
					return {
						id: entry.id,
						name: entry.name,
						code: entry.code || model?.implementationPolicy?.physicalName || "—",
						type: MODEL_TYPE_LABEL[entry.objectType] || entry.objectType,
						objectType: entry.objectType,
						planId: entry.planId || "",
						domainId: entry.domainId,
						layer: entry.layer,
						status: entry.status,
						revision: entry.revision,
						updatedAt: entry.updatedAt || entry.lastModifiedAt || model?.updatedAt || null,
						editable: Boolean(
							canMaintain &&
								((dimension && dimension.status !== "RETIRED") ||
									(model &&
										objectAccess[model.id]?.canEdit === true &&
										model.compatibilityMode === "CANONICAL")),
						),
						dimension,
						model,
						open: dimension ? () => onChooseDimension(dimension) : model ? () => onChooseModel(model) : null,
					};
				}),
		[objectAccess, catalogPage, canMaintain, dimensionById, modelById, onChooseDimension, onChooseModel],
	);
	const departmentWithoutPlan = scopePlanId === null;
	const useLocalRows = departmentWithoutPlan || (compatibilityFallback && !statusFilter);
	const localProgressKey = filteredLocalRows
		.map((row) => (row.model ? `${row.model.id}:${row.model.revision}:${row.model.checksum}` : ""))
		.filter(Boolean)
		.join(",");
	const localRows =
		useLocalRows && statusFilter
			? summaryResult.identity === localProgressKey && !summaryResult.loading
				? filteredLocalRows.filter(
						(row) => (summaryResult.data.get(row.id)?.progress?.state || "NEEDS_ATTENTION") === statusFilter,
					)
				: []
			: filteredLocalRows;
	const localPageCount = Math.ceil(localRows.length / pageSize);
	const pageRows = useLocalRows ? localRows.slice((page - 1) * pageSize, page * pageSize) : serverRows;
	const pageModelIdsKey =
		useLocalRows && statusFilter
			? localProgressKey
			: pageRows
					.map((row) => (row.model ? `${row.model.id}:${row.model.revision}:${row.model.checksum}` : ""))
					.filter(Boolean)
					.join(",");

	// F15 K1: one bounded summary call per page; never the per-row delivery aggregation that also reads
	// quality and serving, so their outages cannot slow down or break the modeling list.
	const summaryByModel = useMemo(
		() =>
			summaryResult.identity === pageModelIdsKey ? summaryResult.data : new Map<string, ModelWorkbenchSummary>(),
		[summaryResult, pageModelIdsKey],
	);
	const summaryLoading = summaryResult.identity !== pageModelIdsKey || summaryResult.loading;
	const runningBuildIds = Array.from(summaryByModel.values())
		.filter((summary) => ["NOT_READY", "PROCESSING"].includes(summary.progress?.state || ""))
		.map((summary) => summary.modelSpecId)
		.sort()
		.join(",");

	// biome-ignore lint/correctness/useExhaustiveDependencies: refresh summaries when revisions change, and re-arm while a build runs.
	useEffect(() => {
		const modelSpecIds = pageModelIdsKey
			.split(",")
			.map((item) => item.split(":")[0])
			.filter(Boolean);
		if (!modelSpecIds.length) {
			setSummaryResult({ identity: pageModelIdsKey, data: new Map(), loading: false });
			return;
		}
		const controller = new AbortController();
		let active = true;
		const polling = runningRefreshTick > 0;
		if (!polling) setSummaryResult({ identity: pageModelIdsKey, data: new Map(), loading: true });
		const timer = setTimeout(async () => {
			let rows: ModelWorkbenchSummary[] | null = null;
			try {
				const loaded: ModelWorkbenchSummary[] = [];
				for (let offset = 0; offset < modelSpecIds.length; offset += MODEL_WORKBENCH_SUMMARY_LIMIT)
					loaded.push(
						...(await getModelWorkbenchSummaries(
							modelSpecIds.slice(offset, offset + MODEL_WORKBENCH_SUMMARY_LIMIT),
							undefined,
							controller.signal,
						)),
					);
				rows = loaded;
			} catch {
				// The query boundary marks every requested row unreadable, including previously ready rows.
			}
			if (!active) return;
			setSummaryResult((previous) => {
				const data =
					previous.identity === pageModelIdsKey ? new Map(previous.data) : new Map<string, ModelWorkbenchSummary>();
				for (const row of rows || []) data.set(row.modelSpecId, row);
				if (!rows)
					for (const id of modelSpecIds)
						data.set(id, {
							modelSpecId: id,
							modelRevision: 0,
							modelChecksum: null,
							build: null,
							published: null,
							...data.get(id),
							readState: "FAILED",
							reasonCode: "MODEL_WORKBENCH_SUMMARY_UNAVAILABLE",
							progress: null,
							publishedReadState: "FAILED",
						});
				return { identity: pageModelIdsKey, data, loading: false };
			});
		}, 0);
		return () => {
			active = false;
			clearTimeout(timer);
			controller.abort();
		};
	}, [pageModelIdsKey, models, runningRefreshTick, refreshKey]);

	useEffect(() => {
		if ((!runningBuildIds && !statusFilter) || summaryResult.loading) return;
		const timer = setTimeout(() => setRunningRefreshTick((tick) => tick + 1), RUNNING_BUILD_REFRESH_MS);
		return () => clearTimeout(timer);
	}, [runningBuildIds, summaryResult, statusFilter]);

	const totalElements = useLocalRows ? localRows.length : catalogPage?.totalElements || 0;
	const pageCount = Math.max(1, useLocalRows ? localPageCount : catalogPage?.totalPages || 0);
	const currentPage = Math.min(page, pageCount);

	const selectedModels = useMemo(
		() => models.filter((model) => selectedIds.has(model.id)),
		[models, selectedIds],
	);

	const currentPageModelIdSet = useMemo(() => {
		const ids = new Set<string>();
		for (const token of pageModelIdsKey.split(",")) {
			const id = token.split(":")[0];
			if (id) ids.add(id);
		}
		return ids;
	}, [pageModelIdsKey]);

	// T031 (F2): retain current-page summaries for selected models across pagination and prune deselected entries.
	useEffect(() => {
		setSelectedSummaryCache((previous) => {
			let changed = false;
			const next = new Map(previous);
			for (const id of next.keys()) {
				if (!selectedIds.has(id)) {
					next.delete(id);
					changed = true;
				}
			}
			if (!summaryLoading) {
				for (const model of selectedModels) {
					const currentSummary = summaryByModel.get(model.id);
					if (!currentSummary) continue;
					const versionKey = `${model.revision}:${model.checksum ?? ""}:${refreshKey}`;
					const existing = next.get(model.id);
					if (!existing || existing.versionKey !== versionKey || existing.summary !== currentSummary) {
						next.set(model.id, { versionKey, summary: currentSummary });
						changed = true;
					}
				}
			}
			return changed ? next : previous;
		});
	}, [selectedIds, selectedModels, summaryByModel, summaryLoading, refreshKey]);

	const missingCrossPageSelectedModels = useMemo(() => {
		const missing: ModelSpecView[] = [];
		for (const model of selectedModels) {
			if (currentPageModelIdSet.has(model.id)) continue;
			const cached = selectedSummaryCache.get(model.id);
			const versionKey = `${model.revision}:${model.checksum ?? ""}:${refreshKey}`;
			if (!cached || cached.versionKey !== versionKey) {
				missing.push(model);
			}
		}
		return missing;
	}, [selectedModels, currentPageModelIdSet, selectedSummaryCache, refreshKey]);

	const missingCrossPageSelectedKey = useMemo(
		() =>
			missingCrossPageSelectedModels
				.map((model) => `${model.id}:${model.revision}:${model.checksum ?? ""}:${refreshKey}`)
				.sort()
				.join("\n"),
		[missingCrossPageSelectedModels, refreshKey],
	);

	// T031 (F2): fetch missing summaries for selected cross-page models in bounded chunks so batch publish
	// never drops valid off-page selections as SUMMARY_PENDING.
	useEffect(() => {
		if (!missingCrossPageSelectedKey) {
			setCrossPageSummaryLoading(false);
			return;
		}
		const entries = missingCrossPageSelectedKey
			.split("\n")
			.filter(Boolean)
			.map((token) => {
				const firstColon = token.indexOf(":");
				return {
					id: firstColon >= 0 ? token.slice(0, firstColon) : token,
					versionKey: firstColon >= 0 ? token.slice(firstColon + 1) : "",
				};
			});
		const modelSpecIds = entries.map((entry) => entry.id);
		const versionKeyById = new Map(entries.map((entry) => [entry.id, entry.versionKey]));
		const controller = new AbortController();
		let active = true;
		setCrossPageSummaryLoading(true);
		void (async () => {
			let rows: ModelWorkbenchSummary[] | null = null;
			try {
				const loaded: ModelWorkbenchSummary[] = [];
				for (let offset = 0; offset < modelSpecIds.length; offset += MODEL_WORKBENCH_SUMMARY_LIMIT) {
					loaded.push(
						...(await getModelWorkbenchSummaries(
							modelSpecIds.slice(offset, offset + MODEL_WORKBENCH_SUMMARY_LIMIT),
							undefined,
							controller.signal,
						)),
					);
				}
				rows = loaded;
			} catch {
				// Mark requested off-page rows unreadable so eligibility reports SUMMARY_UNAVAILABLE instead of looping.
			}
			if (!active) return;
			setSelectedSummaryCache((previous) => {
				const next = new Map(previous);
				const returnedIds = new Set<string>();
				for (const row of rows || []) {
					const versionKey = versionKeyById.get(row.modelSpecId);
					if (versionKey !== undefined) {
						next.set(row.modelSpecId, { versionKey, summary: row });
						returnedIds.add(row.modelSpecId);
					}
				}
				for (const id of modelSpecIds) {
					if (returnedIds.has(id)) continue;
					const versionKey = versionKeyById.get(id);
					if (versionKey !== undefined) {
						next.set(id, {
							versionKey,
							summary: {
								modelSpecId: id,
								modelRevision: 0,
								modelChecksum: null,
								build: null,
								published: null,
								readState: "FAILED",
								reasonCode: "MODEL_WORKBENCH_SUMMARY_UNAVAILABLE",
								progress: null,
								publishedReadState: "FAILED",
							},
						});
					}
				}
				return next;
			});
			setCrossPageSummaryLoading(false);
		})();
		return () => {
			active = false;
			controller.abort();
		};
	}, [missingCrossPageSelectedKey]);

	const effectiveSummaryByModel = useMemo(() => {
		const merged = new Map<string, ModelWorkbenchSummary>();
		for (const model of selectedModels) {
			const cached = selectedSummaryCache.get(model.id);
			const versionKey = `${model.revision}:${model.checksum ?? ""}:${refreshKey}`;
			if (cached && cached.versionKey === versionKey) {
				merged.set(model.id, cached.summary);
			}
		}
		for (const [id, summary] of summaryByModel.entries()) {
			merged.set(id, summary);
		}
		return merged;
	}, [selectedModels, selectedSummaryCache, summaryByModel, refreshKey]);

	const hasSelectedOnCurrentPage = useMemo(
		() => selectedModels.some((model) => currentPageModelIdSet.has(model.id)),
		[selectedModels, currentPageModelIdSet],
	);
	const selectedSummariesLoading =
		selectedModels.length > 0 &&
		(crossPageSummaryLoading ||
			missingCrossPageSelectedModels.length > 0 ||
			(hasSelectedOnCurrentPage && summaryLoading));

	const eligibilityContext = useMemo<BatchEligibilityContext>(
		() => ({
			canMaintain,
			canReleaseModels,
			canEdit: (modelId: string) => objectAccess[modelId]?.canEdit === true,
			departmentLabel: departmentOf,
			summaryByModel: effectiveSummaryByModel,
		}),
		[canMaintain, canReleaseModels, objectAccess, departmentOf, effectiveSummaryByModel],
	);

	const deployEligibility = useMemo(
		() => evaluateBatchActionEligibility("deploy", selectedModels, eligibilityContext),
		[selectedModels, eligibilityContext],
	);
	const publishEligibility = useMemo(
		() => evaluateBatchActionEligibility("publish", selectedModels, eligibilityContext),
		[selectedModels, eligibilityContext],
	);
	const deleteEligibility = useMemo(
		() => evaluateBatchActionEligibility("delete", selectedModels, eligibilityContext),
		[selectedModels, eligibilityContext],
	);

	const pageSelectableModels = useMemo(
		() =>
			pageRows
				.map((row) => row.model)
				.filter((model): model is ModelSpecView =>
					Boolean(model && getModelCheckboxState(model, new Set(), eligibilityContext).selectable),
				),
		[pageRows, eligibilityContext],
	);

	const filteredSelectableModels = useMemo(() => {
		if (!useLocalRows && !catalogPage?.totalElements) return [];
		const matchingModels =
			statusFilter && !useLocalRows
				? (catalogPage?.matchingModelIds || []).map((id) => modelById.get(id))
				: localRows.map((row) => row.model);
		return matchingModels
			.filter((model): model is ModelSpecView =>
				Boolean(model && getModelCheckboxState(model, new Set(), eligibilityContext).selectable),
			)
			.slice(0, MAX_BATCH_SELECTION);
	}, [catalogPage, eligibilityContext, localRows, modelById, statusFilter, useLocalRows]);

	const allFilteredSelected =
		filteredSelectableModels.length > 0 && filteredSelectableModels.every((model) => selectedIds.has(model.id));
	const allPageModelsSelected =
		pageSelectableModels.length > 0 && pageSelectableModels.every((model) => selectedIds.has(model.id));

	useEffect(() => {
		if (page > pageCount) setPage(pageCount);
	}, [page, pageCount]);

	const toggleModel = useCallback(
		(model: ModelSpecView) => {
			setSelectedIds((current) => {
				const next = new Set(current);
				if (next.has(model.id)) {
					next.delete(model.id);
				} else if (next.size < MAX_BATCH_SELECTION) {
					const state = getModelCheckboxState(model, current, eligibilityContext);
					if (state.selectable && !state.disabled) next.add(model.id);
				}
				return next;
			});
		},
		[eligibilityContext],
	);

	const toggleCurrentPage = () => {
		setSelectedIds((current) => {
			const next = new Set(current);
			if (allPageModelsSelected) {
				pageSelectableModels.forEach((model) => next.delete(model.id));
			} else {
				for (const model of pageSelectableModels) {
					if (next.size >= MAX_BATCH_SELECTION) break;
					next.add(model.id);
				}
			}
			return next;
		});
	};

	const openBatchAction = (action: BatchActionKind) => {
		if (action === "publish" && selectedSummariesLoading) return;
		const plan =
			action === "deploy" ? deployEligibility : action === "publish" ? publishEligibility : deleteEligibility;
		setActiveBatchModal(plan);
	};

	const handleOpenVersions = useCallback(
		(model: ModelSpecView) => {
			if (onOpenVersions) {
				onOpenVersions(model);
			} else {
				setVersionDialogModel(model);
			}
		},
		[onOpenVersions],
	);

	const catalogColumns = useMemo<CompactColumns<CatalogRow>>(
		() => [
			{
				title: "",
				key: "select",
				width: 44,
				align: "center",
				className: "dmx-col-select",
				render: (_, row) => {
					const model = row.model;
					if (!model) return <span className="dmx-table-muted">—</span>;
					const selected = selectedIds.has(model.id);
					const checkboxState = getModelCheckboxState(model, selectedIds, eligibilityContext);
					return (
						<input
							aria-label={`选择 ${row.name}`}
							checked={selected}
							disabled={checkboxState.disabled}
							onChange={() => toggleModel(model)}
							title={checkboxState.reason}
							type="checkbox"
						/>
					);
				},
			},
			{
				title: "模型",
				dataIndex: "name",
				align: "left",
				className: "dmx-col-model",
				render: (value: string, row: CatalogRow) => {
					const hasCode = Boolean(row.code && row.code !== "—");
					const tooltip = [value, hasCode ? row.code : "", row.type, row.layer || ""].filter(Boolean).join(" · ");
					return (
						<div className="dmx-model-list-cell dmx-model-list-cell--stacked" title={tooltip}>
							{row.open ? (
								<button
									type="button"
									className="dmx-model-list-cell__title-link"
									disabled={busy || !detailsReady}
									onClick={row.open}
								>
									{value}
								</button>
							) : (
								<span className="dmx-model-list-cell__title">{value}</span>
							)}
							<div className="dmx-model-list-cell__sub">
								{hasCode ? <code className="dmx-model-list-cell__code">{row.code}</code> : null}
								{row.type ? <span className="dmx-model-list-cell__badge">{row.type}</span> : null}
								{row.layer ? (
									<span className="dmx-model-list-cell__badge dmx-model-list-cell__badge--layer">{row.layer}</span>
								) : null}
							</div>
						</div>
					);
				},
			},
			{
				title: showDepartments ? "数据域 / 部门" : "数据域",
				dataIndex: "domainId",
				align: "left",
				className: "dmx-col-domain",
				render: (value: string, row: CatalogRow) => {
					const domainLabel = domainById.get(value) || "未归属";
					const deptLabel = showDepartments ? departmentOf(row.planId) : "";
					return (
						<div className="dmx-model-list-cell dmx-model-list-cell--stacked" title={[domainLabel, deptLabel].filter(Boolean).join(" · ")}>
							<span className="dmx-model-list-cell__primary">{domainLabel}</span>
							{deptLabel ? <span className="dmx-model-list-cell__sub">{deptLabel}</span> : null}
						</div>
					);
				},
			},
			{
				title: "版本与更新",
				dataIndex: "revision",
				align: "left",
				width: 152,
				className: "dmx-col-version",
				render: (revision: number, row: CatalogRow) => {
					const summary = row.model ? summaryByModel.get(row.model.id) : undefined;
					const publishedRev = summary?.published?.modelRevision;
					const deployedRev = summary?.progress?.deployedRevision;
					const versionHint =
						publishedRev != null
							? `已发布 V${publishedRev}`
							: deployedRev != null && summary?.progress?.state !== "READY"
								? `线上 V${deployedRev}`
								: null;
					const updatedLabel = formatCatalogUpdatedAt(row.updatedAt);
					return (
						<div
							className="dmx-model-list-cell dmx-model-list-cell--stacked"
							title={[`设计版本 V${revision}`, versionHint || "", row.updatedAt ? `更新时间：${row.updatedAt}` : ""]
								.filter(Boolean)
								.join(" · ")}
						>
							<span className="dmx-model-list-cell__primary">
								V{revision}
								{versionHint ? <span className="dmx-model-list-cell__ver-hint"> · {versionHint}</span> : null}
							</span>
							<span className="dmx-model-list-cell__sub">{updatedLabel}</span>
						</div>
					);
				},
			},
			{
				title: "结构与运行",
				key: "latest-build",
				align: "left",
				className: "dmx-col-status",
				render: (_, row) =>
					row.model ? (
						<ModelBuildSummaryCell loading={summaryLoading} summary={summaryByModel.get(row.model.id)} />
					) : (
						<span className="dmx-table-muted">不适用</span>
					),
			},
			actionColumn<CatalogRow>(
				(row) =>
					row.dimension
						? [
								{
									key: "open-dimension",
									label: "打开",
									disabled: busy || !detailsReady || !row.open,
									onClick: row.open || undefined,
								},
								{
									key: "clone-dimension",
									label: "克隆",
									disabled: busy || !detailsReady || !canMaintain,
									onClick: () => onCloneDimension(row.dimension!),
								},
								{
									key: "remove-dimension",
									label: "删除",
									disabled: busy || !detailsReady || !canMaintain || row.dimension.status === "RETIRED",
									onClick: () => onRemoveDimension(row.dimension!),
								},
							]
						: [
								{
									key: "open",
									label: row.open ? "打开" : "未加载",
									disabled: busy || !detailsReady || !row.open,
									onClick: row.open || undefined,
								},
								{
									key: "versions",
									label: "版本记录",
									hidden: !row.model,
									disabled: busy || !detailsReady,
									onClick: () => handleOpenVersions(row.model!),
								},
								{
									key: "model-remove",
									label: "删除",
									hidden: !row.model,
									disabled:
										busy ||
										!detailsReady ||
										!canMaintain ||
										!objectAccess[row.id]?.canEdit ||
										row.model?.compatibilityMode !== "CANONICAL",
									onClick: () => onRemoveModel(row.model!),
								},
							],
				{ width: 172, fixed: false },
			),
		],
		[
			busy,
			objectAccess,
			detailsReady,
			canMaintain,
			domainById,
			summaryByModel,
			summaryLoading,
			eligibilityContext,
			handleOpenVersions,
			onCloneDimension,
			onRemoveDimension,
			onRemoveModel,
			selectedIds,
			departmentOf,
			showDepartments,
			toggleModel,
		],
	);

	const pageCheckbox = (
		<input
			aria-label="选择当前页"
			checked={allPageModelsSelected}
			disabled={!pageSelectableModels.length}
			onChange={toggleCurrentPage}
			type="checkbox"
		/>
	);
	const tableColumns: CompactColumns<CatalogRow> = [
		{ ...catalogColumns[0], title: pageCheckbox },
		...catalogColumns.slice(1),
	] as CompactColumns<CatalogRow>;

	return (
		<section className="dmx-model-list-workspace" aria-label="模型列表管理">
			<div className="mb-3 flex flex-wrap items-center gap-2" role="tablist" aria-label="建模目录视图">
				<Button
					primary={catalogView === "models"}
					onClick={() => setCatalogView("models")}
					aria-selected={catalogView === "models"}
					role="tab"
				>
					模型列表
				</Button>
				<Button
					primary={catalogView === "ods_templates"}
					onClick={() => setCatalogView("ods_templates")}
					aria-selected={catalogView === "ods_templates"}
					role="tab"
				>
					ODS 模板
				</Button>
			</div>
			{resOpen && canMaintain && authorization && (
				<ResModelDialog
					authorization={authorization}
					domains={domains}
					domainId={domainFilter}
					planId={scopePlanId || undefined}
					onCancel={() => setResOpen(false)}
					onCreated={() => {
						setResOpen(false);
						setCatalogView("models");
						message.success("RES-01 源模型已保存，可在离线文件接入中选择该模型。");
						onRefresh();
					}}
				/>
			)}
			{catalogView === "ods_templates" ? (
				<OdsTemplateCatalogPanel
					domains={domains}
					onCreateRes={openRes}
					createDisabled={busy || !detailsReady || !canMaintain}
				/>
			) : (
				<>
					<div className="dmx-model-list-toolbar">
						<label className="dmx-model-list-search">
							<Search size={15} aria-hidden="true" />
							<input
								aria-label="搜索模型列表"
								onChange={(event) => setQuery(event.target.value)}
								placeholder="搜索名称、编码或表名"
								value={query}
							/>
						</label>
						<fieldset className="dmx-model-list-filters" aria-label="模型组合筛选">
							{showDepartments ? (
								<select
									aria-label="按所属部门筛选"
									onChange={(event) => setPlanFilter(event.target.value)}
									value={planFilter}
								>
									<option value="">全部部门</option>
									{planOptions.map((entry) => (
										<option key={entry.planId} value={entry.planId}>
											{planDepartmentOptionLabel(entry)}
										</option>
									))}
								</select>
							) : null}
							<select
								aria-label="按数据域筛选"
								onChange={(event) => setDomainFilter(event.target.value)}
								value={domainFilter}
							>
								<option value="">全部数据域</option>
								{domains.map((domain) => (
									<option key={domain.id} value={domain.id}>
										{domain.name}
									</option>
								))}
							</select>
							<select
								aria-label="按数仓分层筛选"
								onChange={(event) => setLayerFilter(event.target.value as ModelSpecLayer | "")}
								value={layerFilter}
							>
								<option value="">全部分层</option>
								{["ODS", "STG", "DWD", "DWS", "ADS"].map((layer) => (
									<option key={layer} value={layer}>
										{layer}
									</option>
								))}
							</select>
							<select
								aria-label="按状态筛选"
								onChange={(event) => setStatusFilter(event.target.value as ModelCurrentProgressState | "")}
								value={statusFilter}
							>
								<option value="">全部状态</option>
								{statusOptions.map((status) => (
									<option key={status} value={status}>
										{MODEL_CURRENT_PROGRESS_LABELS[status]}
									</option>
								))}
							</select>
							<select
								aria-label="模型排序"
								onChange={(event) => setSortKey(event.target.value as ModelCatalogSortKey)}
								value={sortKey}
							>
								{MODEL_CATALOG_SORT_OPTIONS.map((option) => (
									<option key={option.value} value={option.value}>
										{option.label}
									</option>
								))}
							</select>
							<details className="dmx-model-list-more-filters">
								<summary>更多筛选{typeFilter ? " · 1" : ""}</summary>
								<div className="dmx-model-list-more-filters__panel">
									<select
										aria-label="按对象类型筛选"
										onChange={(event) => setTypeFilter(event.target.value as ModelWorkbenchCatalogEntry["objectType"] | "")}
										value={typeFilter}
									>
										<option value="">全部对象类型</option>
										{Object.entries(MODEL_TYPE_LABEL).map(([value, label]) => (
											<option key={value} value={value}>
												{label}
											</option>
										))}
									</select>
								</div>
							</details>
						</fieldset>
						<div className="dmx-model-list-toolbar__actions" role="toolbar" aria-label="列表主操作">
							<Button
								aria-label="刷新"
								className="dmx-model-list-refresh-btn"
								disabled={busy || catalogLoading}
								onClick={onRefresh}
								title="刷新列表"
							>
								<RefreshCw size={14} aria-hidden="true" />
								<span className="dmx-sr-only">刷新</span>
							</Button>
							<Button
								disabled={busy}
								onClick={() => router.push(dataModelingPath("dimensions", "reverse"))}
								title="从数据库或 dbt 项目逆向导入模型"
							>
								逆向建模
							</Button>
							<Button
								disabled={busy || !detailsReady || !canMaintain}
								onClick={() => setCreateOpen((open) => !open)}
								primary
								title={canMaintain ? "新建模型" : "当前账号无建模维护权限"}
							>
								新建模型
							</Button>
						</div>
					</div>

					{selectedModels.length > 0 ? (
						<section className="dmx-model-batch-bar" aria-label="批量操作">
							<div className="dmx-model-batch-bar__info">
								<span className="dmx-model-list-selected">
									已选 <strong>{selectedModels.length}</strong> 项
								</span>
								{filteredSelectableModels.length > pageSelectableModels.length && !allFilteredSelected ? (
									<Button
										disabled={busy || !detailsReady || (!useLocalRows && catalogLoading)}
										onClick={() => setSelectedIds(new Set(filteredSelectableModels.map((model) => model.id)))}
									>
										全选当前筛选（{filteredSelectableModels.length}）
									</Button>
								) : null}
								<Button onClick={() => setSelectedIds(new Set())}>取消选择</Button>
							</div>
							<div className="dmx-model-batch-bar__actions">
								<Button
									disabled={busy || !detailsReady || !deployEligibility.eligible.length}
									onClick={() => openBatchAction("deploy")}
									title={formatBatchSkippedTooltip(deployEligibility)}
								>
									批量部署结构（{deployEligibility.eligible.length}）
								</Button>
								<Button
									disabled={busy || !detailsReady || selectedSummariesLoading || !publishEligibility.eligible.length}
									onClick={() => openBatchAction("publish")}
									title={
										selectedSummariesLoading
											? "正在加载跨页已选模型的构建就绪状态…"
											: formatBatchSkippedTooltip(publishEligibility)
									}
								>
									{selectedSummariesLoading
										? "批量发布版本（状态核查中…）"
										: `批量发布版本（${publishEligibility.eligible.length}）`}
								</Button>
								<Button
									danger
									disabled={busy || !detailsReady || !deleteEligibility.eligible.length}
									onClick={() => openBatchAction("delete")}
									title={formatBatchSkippedTooltip(deleteEligibility)}
								>
									批量删除（{deleteEligibility.eligible.length}）
								</Button>
								<ModelRecomputePreviewAction models={selectedModels} disabled={busy || !detailsReady || !canReleaseModels} />
							</div>
						</section>
					) : null}

					{createOpen ? (
						<ModelWorkbenchCreateMenu
							onCreateRes={openRes}
							onCreate={(kind, categoryId) => {
								setCreateOpen(false);
								onCreate(kind, categoryId);
							}}
							saving={busy || !detailsReady || !canMaintain}
						/>
					) : null}
					{!detailsReady && !failureMessage && <output>正在准备编辑资料…</output>}
					{failureMessage ? <output className="dmx-inline-error">{failureMessage}</output> : null}
					{compatibilityFallback && !departmentWithoutPlan ? (
						<output className="dmx-model-list-feedback">
							分页服务暂不可用，当前显示本页已加载记录；刷新后可重试服务端分页。
						</output>
					) : null}
					{catalogFailure ? (
						<RequestState kind="error" title="状态筛选失败" description={catalogFailure} onRetry={onRefresh} />
					) : (catalogLoading && !useLocalRows) || (useLocalRows && statusFilter && summaryLoading) ? (
						<RequestState description="正在按当前条件读取模型。" kind="loading" title="加载模型列表" />
					) : pageRows.length ? (
						<CompactTable<CatalogRow>
							className="dmx-model-list-table"
							columns={tableColumns}
							dataSource={pageRows}
							pagination={{
								current: currentPage,
								pageSize,
								total: totalElements,
								onChange: (next, size) => {
									if (size !== pageSize) {
										setPageSize(size);
										setPage(1);
									} else setPage(next);
								},
							}}
							rowClassName={(row) => (row.model && selectedIds.has(row.model.id) ? "selected" : "")}
							rowKey={(row) => `${row.objectType}-${row.id}`}
						/>
					) : departmentWithoutPlan && !allLocalRows.length ? (
						<RequestState
							description="可以新建模型并保存草稿，也可以通过“逆向建模”导入 dbt 项目。"
							kind="empty"
							title="当前部门暂无模型"
						/>
					) : (
						<RequestState description="请调整搜索关键词后重试。" kind="empty" title="没有匹配模型" />
					)}

					{activeBatchModal ? (
						<ModelWorkbenchBatchModal
							eligibility={activeBatchModal}
							onClose={() => setActiveBatchModal(null)}
							onConfirmDeploy={(eligibleModels) => {
								setActiveBatchModal(null);
								onMaterialize(eligibleModels);
							}}
							onCompleted={({ failedIds }) => {
								setSelectedIds(new Set(failedIds));
								onRefresh();
							}}
						/>
					) : null}

					{versionDialogModel ? (
						<ModelWorkbenchDialog
							canMaintain={Boolean(canMaintain && objectAccess[versionDialogModel.id]?.canEdit)}
							dialog="versions"
							model={versionDialogModel}
							onClose={() => setVersionDialogModel(null)}
							onOpenCurrent={() => {
								setVersionDialogModel(null);
								onRefresh();
							}}
							onOpenRevision={(rev) => {
								const target = versionDialogModel;
								setVersionDialogModel(null);
								if (onOpenModelRevision) {
									onOpenModelRevision(target, rev);
								} else {
									onChooseModel(target);
								}
							}}
						/>
					) : null}
				</>
			)}
		</section>
	);
}
