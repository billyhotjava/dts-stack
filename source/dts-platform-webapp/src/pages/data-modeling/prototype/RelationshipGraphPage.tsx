import { ArrowLeft, RotateCcw, Search, X } from "lucide-react";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useLocation, useNavigate, useSearchParams } from "react-router";
import { getModelingAuthorization } from "@/api/modelingAccessApi";
import {
	classifyModelingRelationshipGraphFailure,
	listModelingRelationshipPlans,
	loadModelingRelationshipGraph,
	type ModelingRelationshipContextHeader,
	type ModelingRelationshipGraph,
	type ModelingRelationshipGraphFailure,
	modelingRelationshipNodePath,
} from "@/api/services/modelingRelationshipGraphService";
import { LineageGraph } from "@/components/lineage";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { formatWarehousePlanOptionLabels } from "@/utils/warehousePlanLabel";
import type { DataModelingRoute } from "../types";
import { ModelRelationshipGraphAction } from "./ModelRelationshipGraphAction";
import { ModelVersionGraphPanel } from "./ModelVersionGraphPanel";
import { Button, PageHeader, RequestState, Status } from "./PrototypePrimitives";
import { RelationshipReferenceDialog } from "./RelationshipReferenceDialog";
import { mergeRelationshipGraph, type RelationshipFilters } from "./relationshipGraphFilters";
import { listViewRelationshipNodes, projectModelingRelationshipGraph } from "./relationshipGraphProjection";

const emptyStateByView: Record<string, { title: string; description: string }> = {
	models: {
		title: "暂无模型关系",
		description: "当前规划中的模型尚未建立模型依赖或维度引用关系。",
	},
	standards: {
		title: "暂无标准关系",
		description: "当前规划中的模型字段尚未关联可展示的数据标准。",
	},
	metrics: {
		title: "暂无指标血缘",
		description: "当前规划中的模型与指标尚未建立引用或依赖关系。",
	},
};

const fallbackBackPathByView: Record<string, string> = {
	models: "/data-modeling/dimensions/workbench",
	standards: "/governance/standards/elements",
	metrics: "/data-modeling/metrics/atomic",
};

function readFiltersFromParams(params: URLSearchParams): RelationshipFilters {
	return {
		kind: (params.get("kind") || undefined) as RelationshipFilters["kind"],
		focus: params.get("focus") || undefined,
		direction: (params.get("direction") || "ALL") as RelationshipFilters["direction"],
	};
}

export function RelationshipGraphPage({ route }: { route: DataModelingRoute }) {
	const navigate = useNavigate();
	const location = useLocation();
	const [searchParams, setSearchParams] = useSearchParams();
	const searchParamsRef = useRef(searchParams);
	searchParamsRef.current = searchParams;
	const requestEpoch = useRef(0);
	const [plans, setPlans] = useState<ModelingRelationshipContextHeader[]>([]);
	const [departmentNames, setDepartmentNames] = useState<Map<string, string> | null>(null);
	const [planId, setPlanId] = useState("");
	const [graph, setGraph] = useState<ModelingRelationshipGraph | null>(null);
	const [query, setQuery] = useState(() => searchParams.get("query") || "");
	const [filters, setFilters] = useState<RelationshipFilters>(() => readFiltersFromParams(searchParams));
	const [reference, setReference] = useState<ModelingRelationshipGraph["nodes"][number] | null>(null);
	const [loading, setLoading] = useState(true);
	const [failure, setFailure] = useState<ModelingRelationshipGraphFailure | null>(null);
	const load = useCallback(
		async (requestedPlanId?: string, requestedQuery = "", cursor?: string) => {
			const epoch = ++requestEpoch.current;
			setLoading(true);
			setFailure(null);
			try {
				const [nextPlans, authorization] = await Promise.all([
					listModelingRelationshipPlans(),
					getModelingAuthorization().catch(() => null),
				]);
				if (requestEpoch.current !== epoch) return;
				setPlans(nextPlans);
				setDepartmentNames(
					authorization ? new Map((authorization.departments || []).map(({ code, name }) => [code, name])) : null,
				);
				const nextPlanId = nextPlans.some((plan) => plan.id === requestedPlanId)
					? requestedPlanId || ""
					: requestedPlanId
						? ""
						: nextPlans[0]?.id || "";
				const nextGraph = nextPlanId
					? await loadModelingRelationshipGraph(nextPlanId, { view: route.view, query: requestedQuery, cursor })
					: null;
				if (requestEpoch.current !== epoch) return;
				setPlanId(nextPlanId);
				setGraph((previous) =>
					cursor && previous && nextGraph ? mergeRelationshipGraph(previous, nextGraph) : nextGraph,
				);
			} catch (error) {
				if (requestEpoch.current !== epoch) return;
				setPlans([]);
				setPlanId("");
				setGraph(null);
				setFailure(classifyModelingRelationshipGraphFailure(error));
			} finally {
				if (requestEpoch.current === epoch) setLoading(false);
			}
		},
		[route.view],
	);
	useEffect(() => {
		const params = searchParamsRef.current;
		const nextQuery = params.get("query") || "";
		const nextPlanId = params.get("planId") || "";
		setQuery(nextQuery);
		setFilters(readFiltersFromParams(params));
		setReference(null);
		void load(nextPlanId, nextQuery);
		return () => {
			requestEpoch.current += 1;
		};
	}, [load]);
	const projection = useMemo(
		() => (graph ? projectModelingRelationshipGraph(graph, route.view, query, filters) : null),
		[graph, query, route.view, filters],
	);
	const sourceNodeMap = useMemo(() => new Map(graph?.nodes.map((node) => [node.id, node]) || []), [graph?.nodes]);
	const sourceNodeMapRef = useRef(sourceNodeMap);
	sourceNodeMapRef.current = sourceNodeMap;
	const openNode = useCallback(
		(node: { id?: string }) => {
			const source = node.id ? sourceNodeMapRef.current.get(node.id) : null;
			const path = source ? modelingRelationshipNodePath(source) : null;
			if (path) navigate(path);
			else if (source) setReference(source);
		},
		[navigate],
	);
	useEffect(() => {
		if (loading || (!planId && searchParams.has("planId"))) return;
		const next = new URLSearchParams();
		if (planId) next.set("planId", planId);
		if (query) next.set("query", query);
		if (filters.kind) next.set("kind", filters.kind);
		if (filters.focus) next.set("focus", filters.focus);
		if (filters.direction && filters.direction !== "ALL") next.set("direction", filters.direction);
		if (next.toString() !== searchParams.toString()) setSearchParams(next, { replace: true });
	}, [loading, planId, query, filters, searchParams, setSearchParams]);
	const handleBack = useCallback(() => {
		const historyState = window.history.state as { idx?: unknown } | null;
		const canStepBack =
			typeof historyState?.idx === "number"
				? historyState.idx > 0
				: location.key !== "default" && window.history.length > 1;
		if (canStepBack) {
			navigate(-1);
			return;
		}
		navigate(fallbackBackPathByView[route.view] || fallbackBackPathByView.models);
	}, [location.key, navigate, route.view]);
	const hasActiveFilters = Boolean(
		query.trim() || filters.kind || filters.focus || (filters.direction && filters.direction !== "ALL"),
	);
	const resetFilters = () => {
		setQuery("");
		setFilters({ direction: "ALL" });
	};
	const exportGraph = () => {
		if (!graph || !projection) return;
		const nodes = graph.nodes.filter((n) => projection.nodes.some((p) => p.id === n.id));
		const ids = new Set(nodes.map((n) => n.id));
		const payload = {
			schemaVersion: 1,
			planId,
			view: route.view,
			filters,
			query,
			partial: Boolean(graph.truncated || projection.limited),
			nodes,
			edges: graph.edges.filter((e) => ids.has(e.source) && ids.has(e.target)),
		};
		const url = URL.createObjectURL(new Blob([JSON.stringify(payload, null, 2)], { type: "application/json" }));
		const anchor = document.createElement("a");
		anchor.href = url;
		anchor.download = "model-relationships.json";
		anchor.click();
		setTimeout(() => URL.revokeObjectURL(url), 1000);
	};
	const planLabels = useMemo(
		() => formatWarehousePlanOptionLabels(plans, departmentNames, (plan) => statusLabel(plan.lifecycleStatus)),
		[plans, departmentNames],
	);
	const focusCandidates = useMemo(
		() => (graph ? listViewRelationshipNodes(graph, route.view, filters.kind, filters.focus) : []),
		[graph, route.view, filters.kind, filters.focus],
	);
	const focusedNode = useMemo(
		() => (filters.focus ? graph?.nodes.find((node) => node.id === filters.focus) : undefined),
		[graph?.nodes, filters.focus],
	);
	const emptyState = emptyStateByView[route.view] || emptyStateByView.models;

	return (
		<main className="dmx-page dmx-graph-page">
			<PageHeader
				actions={
					<>
						<Button disabled={!projection?.nodes.length || loading} onClick={exportGraph}>
							导出当前关系
						</Button>
						<Button disabled={loading} onClick={() => void load(planId, query)}>
							刷新数据
						</Button>
					</>
				}
				onBack={handleBack}
				title={route.title}
				trail="数据建模 / 关系图"
			/>
			<section className="dmx-graph-card" aria-label="关系图工作区">
				<div className="dmx-graph-toolbar">
					<div className="dmx-graph-field">
						<span className="dmx-graph-field__label">数仓规划</span>
						<select
							aria-label="选择数仓规划"
							className="dmx-graph-select dmx-graph-select--plan"
							disabled={loading || !plans.length}
							onChange={(event) => {
								setFilters({ direction: "ALL" });
								void load(event.target.value, query);
							}}
							title={planLabels.get(planId) || undefined}
							value={planId}
						>
							{plans.length ? null : <option value="">暂无可用规划</option>}
							{plans.map((plan) => (
								<option key={plan.id} value={plan.id}>
									{planLabels.get(plan.id) || `${plan.name} · ${statusLabel(plan.lifecycleStatus)}`}
								</option>
							))}
						</select>
					</div>
					<div className="dmx-graph-search">
						<Search className="dmx-graph-search__icon" size={14} aria-hidden="true" />
						<input
							aria-label="搜索关系节点"
							disabled={!planId || loading}
							onChange={(event) => setQuery(event.target.value)}
							onKeyDown={(event) => {
								if (event.key === "Enter") void load(planId, query);
							}}
							placeholder="搜索节点名称或状态"
							value={query}
						/>
						{query ? (
							<button
								aria-label="清空搜索关键词"
								className="dmx-graph-search__clear"
								disabled={loading}
								onClick={() => setQuery("")}
								title="清空搜索"
								type="button"
							>
								<X size={13} aria-hidden="true" />
							</button>
						) : null}
					</div>
					<Button disabled={!planId || loading} onClick={() => void load(planId, query)} primary>
						查询
					</Button>
					{hasActiveFilters ? (
						<Button className="dmx-graph-reset-btn" disabled={loading} onClick={resetFilters}>
							<RotateCcw size={13} aria-hidden="true" />
							<span>重置</span>
						</Button>
					) : null}
					<div className="dmx-graph-toolbar__meta">
						{projection?.nodes.length ? (
							<strong className="dmx-graph-summary">
								{projection.nodes.length} 个节点 · {projection.edges.length} 条关系
							</strong>
						) : null}
					</div>
				</div>
				<div className="dmx-graph-filters">
					<div className="dmx-graph-field">
						<span className="dmx-graph-field__label">对象类型</span>
						<select
							aria-label="关注对象类型"
							className="dmx-graph-select dmx-graph-select--kind"
							disabled={loading || !graph}
							onChange={(e) => setFilters({ kind: e.target.value as RelationshipFilters["kind"], direction: "ALL" })}
							value={filters.kind || ""}
						>
							<option value="">全部对象类型</option>
							<option value="MODEL">模型</option>
							<option value="DIMENSION">维度</option>
							<option value="STANDARD">标准</option>
							<option value="INDICATOR">指标</option>
						</select>
					</div>
					<div className="dmx-graph-field">
						<span className="dmx-graph-field__label">焦点对象</span>
						<select
							aria-label="关系焦点对象"
							className="dmx-graph-select dmx-graph-select--focus"
							disabled={loading || !focusCandidates.length}
							onChange={(e) =>
								setFilters((v) => ({
									...v,
									focus: e.target.value || undefined,
									direction: e.target.value ? v.direction || "ALL" : "ALL",
								}))
							}
							value={filters.focus || ""}
						>
							<option value="">选择焦点对象</option>
							{focusCandidates.map((n) => (
								<option key={n.id} value={n.id}>
									{n.label}
								</option>
							))}
						</select>
					</div>
					<div className="dmx-graph-field">
						<span className="dmx-graph-field__label">关系方向</span>
						<select
							aria-label="关系方向"
							className="dmx-graph-select dmx-graph-select--direction"
							disabled={!filters.focus}
							onChange={(e) =>
								setFilters((v) => ({ ...v, direction: e.target.value as RelationshipFilters["direction"] }))
							}
							title={!filters.focus ? "请先选择焦点对象" : undefined}
							value={filters.direction || "ALL"}
						>
							<option value="ALL">全部关联</option>
							<option value="UPSTREAM">上游来源</option>
							<option value="DOWNSTREAM">下游使用</option>
						</select>
					</div>
					<div className="dmx-graph-filters__extra">
						{route.view === "models" ? <ModelRelationshipGraphAction node={focusedNode} /> : null}
						<span className="dmx-graph-hint">点击节点打开详情 · 滚轮缩放 · 拖拽画布</span>
					</div>
				</div>
				{graph?.nextCursor || graph?.truncated ? (
					<output className="dmx-graph-notice">
						<span>
							{graph?.truncated
								? "当前为已加载范围，可继续加载或缩小对象范围；未加载的关系不计入当前结果。"
								: "当前仅展示已加载的部分关系数据。"}
						</span>
						{graph?.nextCursor ? (
							<Button
								disabled={loading || graph.nodes.length >= 2000}
								onClick={() => void load(planId, query, graph.nextCursor || undefined)}
							>
								继续加载关系
							</Button>
						) : null}
					</output>
				) : null}
				{loading ? (
					<div className="dmx-graph-state">
						<RequestState kind="loading" title="正在加载关系图" />
					</div>
				) : failure ? (
					<div className="dmx-graph-state">
						<RequestState
							description={failure.message}
							kind={failure.kind === "permission" ? "permission" : "error"}
							onRetry={failure.kind === "request" ? () => void load(planId, query) : undefined}
							title={failure.kind === "permission" ? "无权访问关系图" : "关系图加载失败"}
						/>
					</div>
				) : !graph ? (
					<div className="dmx-graph-state">
						<RequestState description="服务端尚未返回可用的模型关系数据。" kind="empty" title="暂无关系数据" />
					</div>
				) : !projection?.nodes.length ? (
					<div className="dmx-graph-state">
						<RequestState
							description={
								hasActiveFilters
									? "当前筛选或已加载范围未命中关联，请清空条件、调整关键词或继续加载关系。"
									: emptyState.description
							}
							kind="empty"
							title={hasActiveFilters ? "未找到关联节点" : emptyState.title}
						/>
						{hasActiveFilters ? (
							<div className="dmx-graph-state__actions">
								<Button onClick={resetFilters}>清空筛选条件</Button>
								<Button onClick={handleBack}>
									<ArrowLeft size={14} aria-hidden="true" />
									<span>返回上一页</span>
								</Button>
							</div>
						) : null}
					</div>
				) : (
					<div className="dmx-graph-canvas">
						<LineageGraph
							borderless
							edges={projection.edges}
							emptyText={emptyState.title}
							height={620}
							layoutDirection="LR"
							minimumReadableZoom={0.65}
							nodes={projection.nodes}
							onNodeClick={openNode}
							selectedNodeId={filters.focus || null}
							showMiniMap={false}
						/>
						{graph.truncated || projection.limited ? (
							<div className="dmx-graph-truncated">
								<Status tone="warning">当前图谱已精简</Status>
								<span>
									{projection.limited
										? `共有 ${projection.totalNodeCount} 个关联节点，当前展示前 80 个，请搜索定位。`
										: graph.nextHint || "请使用搜索缩小范围。"}
								</span>
							</div>
						) : null}
					</div>
				)}
			</section>
			{reference ? <RelationshipReferenceDialog node={reference} onClose={() => setReference(null)} /> : null}
			{route.view === "models" && planId ? <ModelVersionGraphPanel key={planId} planId={planId} /> : null}
		</main>
	);
}
