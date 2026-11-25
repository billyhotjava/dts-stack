import { Search } from "lucide-react";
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
} from "@/api/modelSpecApi";
import type { CatalogDomain } from "@/api/services/catalogDomainService";
import { actionColumn, type CompactColumns, CompactTable } from "@/components/table";
import type { DimensionDefinitionView } from "@/features/modeling/contracts/dimensionDefinitionContract";
import type { ModelSpecLayer, ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelRecomputePreviewAction } from "./ModelRecomputePreviewAction";
import { ModelWorkbenchCreateMenu } from "./ModelWorkbenchCreateMenu";
import { ModelBuildSummaryCell } from "./ModelWorkbenchSummaryCells";
import { OdsTemplateCatalogPanel } from "./OdsTemplateCatalogPanel";
import { Button, RequestState } from "./PrototypePrimitives";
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
	onCreate,
	onGoToGraphDimension,
	onGoToGraphModel,
	onMaterialize,
	onRefresh,
	onRemoveDimension,
	onRemoveModel,
	onRemoveModels,
}: ModelWorkbenchCatalogListProps) {
	const permissions = useModelAccess(models.map((model) => model.id));
	const canReleaseModels = useModelingAuthorization().data?.canReleaseModels === true;
	const objectAccess = useMemo(
		() => (permissions.isError ? {} : permissions.data || {}),
		[permissions.data, permissions.isError],
	);
	const [createOpen, setCreateOpen] = useState(false);
	const [catalogView, setCatalogView] = useState<"models" | "ods_templates">("models");
	const [query, setQuery] = useState("");
	const [domainFilter, setDomainFilter] = useState("");
	const [planFilter, setPlanFilter] = useState("");
	const [typeFilter, setTypeFilter] = useState<ModelWorkbenchCatalogEntry["objectType"] | "">("");
	const [layerFilter, setLayerFilter] = useState<ModelSpecLayer | "">("");
	const [statusFilter, setStatusFilter] = useState<ModelCurrentProgressState | "">("");
	const [catalogFailure, setCatalogFailure] = useState<string | null>(null);
	const [page, setPage] = useState(1);
	const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
	const catalogFilters = useMemo(
		() => ({
			query: query.trim() || undefined,
			planId: scopePlanId || planFilter || undefined,
			domainId: domainFilter || undefined,
			objectType: typeFilter || undefined,
			layer: layerFilter || undefined,
			status: statusFilter || undefined,
		}),
		[domainFilter, layerFilter, planFilter, query, scopePlanId, statusFilter, typeFilter],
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
	const [runningRefreshTick, setRunningRefreshTick] = useState(0);
	const domainById = useMemo(() => new Map(domains.map((domain) => [domain.id, domain.name])), [domains]);
	const planDepartments = useModelPlanDepartments(models);
	// 只有能看到多个部门（所级账号）时才显示“所属部门”，部门账号只看到本部门，不必多一列。
	const planOptions = useMemo(
		() =>
			Array.from(planDepartments.values()).sort((a, b) =>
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
		() => [
			...models.map((model) => ({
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
				editable:
					canMaintain &&
					objectAccess[model.id]?.canEdit === true &&
					model.compatibilityMode === "CANONICAL",
				dimension: null,
				model,
				open: () => onChooseModel(model),
			})),
		],
		[objectAccess, canMaintain, dimensions, models, onChooseDimension, onChooseModel],
	);

	const filteredLocalRows = useMemo(
		() =>
			allLocalRows.filter((row) => {
				if (planFilter && row.planId !== planFilter) return false;
				if (domainFilter && row.domainId !== domainFilter) return false;
				if (typeFilter && row.objectType !== typeFilter) return false;
				if (layerFilter && row.layer !== layerFilter) return false;
				if (!normalized) return true;
				return [row.name, row.code, row.type, row.status, domainById.get(row.domainId) || ""]
					.join(" ")
					.toLowerCase()
					.includes(normalized);
			}),
		[allLocalRows, domainById, domainFilter, layerFilter, normalized, planFilter, typeFilter],
	);

	// biome-ignore lint/correctness/useExhaustiveDependencies: each filter change intentionally resets server paging.
	useEffect(() => setPage(1), [domainFilter, layerFilter, normalized, planFilter, statusFilter, typeFilter]);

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
		void listModelWorkbenchCatalogPage({
			page: page - 1,
			size: pageSize,
			...catalogFilters,
		})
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
				.map((entry) => {
					const model = entry.kind === "MODEL_SPEC" ? modelById.get(entry.id) || null : null;
					const dimension = entry.kind === "DIMENSION_DEFINITION" ? dimensionById.get(entry.id) || null : null;
					return {
						id: entry.id,
						name: entry.name,
						code: entry.code,
						type: MODEL_TYPE_LABEL[entry.objectType] || entry.objectType,
						objectType: entry.objectType,
						planId: entry.planId || "",
						domainId: entry.domainId,
						layer: entry.layer,
						status: entry.status,
						revision: entry.revision,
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
	const summaryByModel =
		summaryResult.identity === pageModelIdsKey ? summaryResult.data : new Map<string, ModelWorkbenchSummary>();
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
		const timer = setTimeout(
			async () => {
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
			},
			// The running-build tick already waited RUNNING_BUILD_REFRESH_MS; read right away.
			0,
		);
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
	const selectedModels = models.filter((model) => selectedIds.has(model.id));
	// 批量操作只能针对同一个规划（部门）的模型；没有规划的模型自成一组，不能和有规划的混选。
	const selectedPlanKey = selectedModels.length ? selectedModels[0].planId || "" : null;
	// 每个批量按钮只统计所选模型中能执行该动作的数量，不能执行的跳过并在悬停说明里写原因。
	const deletableModels = selectedModels.filter(
		(model) => canMaintain && objectAccess[model.id]?.canEdit && model.compatibilityMode === "CANONICAL",
	);
	const buildableModels = selectedModels.filter(
		(model) => canMaintain && canReleaseModels && objectAccess[model.id]?.canEdit,
	);
	const skippedTitle = (count: number, reason: string) =>
		selectedModels.length > count ? `${selectedModels.length - count} 个所选模型${reason}，将跳过` : undefined;
	const samePlanAsSelection = useCallback(
		(model: ModelSpecView) => selectedPlanKey === null || (model.planId || "") === selectedPlanKey,
		[selectedPlanKey],
	);
	const pageSelectableModels = pageRows
		.map((row) => row.model)
		.filter((model): model is ModelSpecView =>
			Boolean(
				model &&
					canMaintain &&
					objectAccess[model.id]?.canEdit &&
					model.compatibilityMode === "CANONICAL" &&
					samePlanAsSelection(model),
			),
		);
	const filteredSelectableModels = useMemo(() => {
		if (!useLocalRows && !catalogPage?.totalElements) return [];

		const matchingModels =
			statusFilter && !useLocalRows
				? (catalogPage?.matchingModelIds || []).map((id) => modelById.get(id))
				: localRows.map((row) => row.model);
		const candidates = matchingModels
			.filter((model): model is ModelSpecView =>
				Boolean(
					model &&
						canMaintain &&
						objectAccess[model.id]?.canEdit &&
						model.compatibilityMode === "CANONICAL" &&
						samePlanAsSelection(model),
				),
			);
		const targetPlanKey = selectedPlanKey ?? (candidates[0]?.planId || "");
		return candidates.filter((model) => (model.planId || "") === targetPlanKey).slice(0, 100);
	}, [
		canMaintain,
		catalogPage,
		localRows,
		modelById,
		objectAccess,
		samePlanAsSelection,
		selectedPlanKey,
		statusFilter,
		useLocalRows,
	]);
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
				if (next.has(model.id)) next.delete(model.id);
				else if (samePlanAsSelection(model) && next.size < 100) next.add(model.id);
				return next;
			});
		},
		[samePlanAsSelection],
	);
	const toggleCurrentPage = () => {
		setSelectedIds((current) => {
			const next = new Set(current);
			if (allPageModelsSelected) pageSelectableModels.forEach((model) => next.delete(model.id));
			else {
				const planKey = selectedPlanKey ?? (pageSelectableModels[0]?.planId || "");
				for (const model of pageSelectableModels) {
					if (next.size >= 100) break;
					if ((model.planId || "") === planKey) next.add(model.id);
				}
			}
			return next;
		});
	};

	const catalogColumns = useMemo<CompactColumns<CatalogRow>>(
		() => [
			{
				title: "",
				key: "select",
				width: 60,
				align: "center",
				render: (_, row) => {
					const model = row.model;
					if (!model) return <span className="dmx-table-muted">—</span>;
					const selected = selectedIds.has(model.id);
					const otherPlan = !selected && !samePlanAsSelection(model);
					const selectable = Boolean(
						canMaintain && objectAccess[model.id]?.canEdit && model.compatibilityMode === "CANONICAL" && !otherPlan,
					);
					return (
						<input
							aria-label={`选择 ${row.name}`}
							checked={selected}
							disabled={!selectable || (!selected && selectedIds.size >= 100)}
							onChange={() => toggleModel(model)}
							title={
								otherPlan
									? `只能批量选择同一部门的模型；已选模型属于“${departmentOf(selectedPlanKey || "")}”`
									: undefined
							}
							type="checkbox"
						/>
					);
				},
			},
			{
				title: "对象名称",
				dataIndex: "name",
				align: "left",
				render: (value: string, row: CatalogRow) => (
					<div
						className="dmx-model-list-cell"
						title={[value, row.code !== "—" ? row.code : "", row.type, row.layer || ""].filter(Boolean).join(" · ")}
					>
						<span className="dmx-model-list-cell__title">{value}</span>
					</div>
				),
			},
			{
				title: "数据域",
				dataIndex: "domainId",
				render: (value: string) => domainById.get(value) || "未归属",
			},
			...(showDepartments
				? [
						{
							title: "所属部门",
							key: "department",
							render: (_: unknown, row: CatalogRow) => departmentOf(row.planId),
						},
					]
				: []),
			{
				title: "版本号",
				dataIndex: "revision",
				width: 80,
				render: (revision: number) => `V${revision}`,
			},
			{
				title: "当前状态",
				key: "latest-build",
				render: (_, row) =>
					row.model ? (
						<ModelBuildSummaryCell loading={summaryLoading} summary={summaryByModel.get(row.model.id)} />
					) : (
						"不适用"
					),
			},
			actionColumn<CatalogRow>(
				(row) => [
					{
						key: "open",
						label: row.open ? (row.editable ? "编辑" : "查看") : "详情未加载",
						disabled: busy || !detailsReady || !row.open,
						onClick: row.open || undefined,
					},
					{
						key: "model-graph",
						label: "关系图",
						hidden: !row.model,
						disabled: busy || !detailsReady,
						onClick: () => onGoToGraphModel(row.model as ModelSpecView),
					},
					{
						key: "materialize",
						label: "构建",
						hidden: !row.model,
						disabled: busy || !detailsReady || !canMaintain || !canReleaseModels || !objectAccess[row.id]?.canEdit,
						onClick: () => onMaterialize([row.model as ModelSpecView]),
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
						onClick: () => onRemoveModel(row.model as ModelSpecView),
					},
				],
				{ width: 250, fixed: false },
			),
		],
		[
			busy,
			objectAccess,
			detailsReady,
			canMaintain,
			canReleaseModels,
			domainById,
			summaryByModel,
			summaryLoading,
			onCloneDimension,
			onGoToGraphDimension,
			onGoToGraphModel,
			onMaterialize,
			onRemoveDimension,
			onRemoveModel,
			selectedIds,
			selectedPlanKey,
			samePlanAsSelection,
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
			{catalogView === "ods_templates" ? (
				<OdsTemplateCatalogPanel domains={domains} />
			) : (
				<>
			<div className="dmx-model-list-toolbar">
				<label>
					<Search size={15} />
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
				</fieldset>
				<div className="dmx-model-list-toolbar__actions">
					{filteredSelectableModels.length > pageSelectableModels.length && !allFilteredSelected ? (
						<Button
							disabled={busy || !detailsReady || (!useLocalRows && catalogLoading)}
							onClick={() => setSelectedIds(new Set(filteredSelectableModels.map((model) => model.id)))}
						>
							全选当前筛选（{filteredSelectableModels.length}）
						</Button>
					) : null}
					{selectedModels.length ? (
						<>
							<span className="dmx-model-list-selected">已选 {selectedModels.length} 项</span>
							<Button onClick={() => setSelectedIds(new Set())}>清空已选</Button>
							<ModelRecomputePreviewAction models={selectedModels} disabled={busy || !detailsReady || !canReleaseModels} />
						</>
					) : null}
					<Button disabled={busy || catalogLoading} onClick={onRefresh}>
						刷新
					</Button>
					<Button
						disabled={busy || !detailsReady || !deletableModels.length}
						onClick={() => onRemoveModels(deletableModels)}
						title={skippedTitle(deletableModels.length, "没有删除权限")}
					>
						删除（{deletableModels.length}）
					</Button>
					<Button
						disabled={busy || !detailsReady || !buildableModels.length}
						onClick={() => onMaterialize(buildableModels)}
						title={
							selectedModels.length && !canReleaseModels
								? "当前账号没有发布职责，不能生成构建发布单"
								: skippedTitle(buildableModels.length, "没有编辑权限")
						}
					>
						生成构建发布单（{buildableModels.length}）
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
			{createOpen ? (
				<ModelWorkbenchCreateMenu
					onCreate={(kind, categoryId) => {
						setCreateOpen(false);
						onCreate(kind, categoryId);
					}}
					saving={busy || !detailsReady}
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
				</>
			)}
		</section>
	);
}
