import { RelationshipReferenceDialog } from "./RelationshipReferenceDialog";
import { mergeRelationshipGraph, type RelationshipFilters } from "./relationshipGraphFilters";
import { Search } from "lucide-react";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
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
import type { DataModelingRoute } from "../types";
import { Button, PageHeader, RequestState, Status } from "./PrototypePrimitives";
import { projectModelingRelationshipGraph } from "./relationshipGraphProjection";
import { ModelVersionGraphPanel } from "./ModelVersionGraphPanel";
import { ModelRelationshipGraphAction } from "./ModelRelationshipGraphAction";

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

export function RelationshipGraphPage({ route }: { route: DataModelingRoute }) {
	const navigate = useNavigate();
	const [searchParams, setSearchParams] = useSearchParams();
	const requestEpoch = useRef(0);
	const initialQuery = useRef(searchParams.get("query") || "");
	const initialPlanId = useRef(searchParams.get("planId") || "");
	const [plans, setPlans] = useState<ModelingRelationshipContextHeader[]>([]);
	const [planId, setPlanId] = useState("");
	const [graph, setGraph] = useState<ModelingRelationshipGraph | null>(null);
	const [query, setQuery] = useState("");
	const [filters, setFilters] = useState<RelationshipFilters>({
		kind: (searchParams.get("kind") || undefined) as RelationshipFilters["kind"],
		focus: searchParams.get("focus") || undefined,
		direction: (searchParams.get("direction") || "ALL") as RelationshipFilters["direction"],
	});
	const [reference, setReference] = useState<ModelingRelationshipGraph["nodes"][number] | null>(null);
	const [loading, setLoading] = useState(true);
	const [failure, setFailure] = useState<ModelingRelationshipGraphFailure | null>(null);
	const load = useCallback(
		async (requestedPlanId?: string, requestedQuery = "", cursor?: string) => {
			const epoch = ++requestEpoch.current;
			setLoading(true);
			setFailure(null);
			try {
				const nextPlans = await listModelingRelationshipPlans();
				if (requestEpoch.current !== epoch) return;
				setPlans(nextPlans);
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
		setQuery(initialQuery.current);
		void load(initialPlanId.current, initialQuery.current);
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
				title={route.title}
				trail="数据建模 / 关系图"
			/>
			<div className="dmx-graph-toolbar">
				<select
					aria-label="选择数仓规划"
					disabled={loading || !plans.length}
					onChange={(event) => {
						setFilters({});
						void load(event.target.value, query);
					}}
					value={planId}
				>
					{plans.length ? null : <option value="">暂无可用规划</option>}
					{plans.map((plan) => (
						<option key={plan.id} value={plan.id}>
							{plan.name} · {statusLabel(plan.lifecycleStatus)}
						</option>
					))}
				</select>
				<div className="dmx-graph-search">
					<Search size={14} />
					<input
						aria-label="搜索关系节点"
						disabled={!planId || loading}
						onChange={(event) => setQuery(event.target.value)}
						onKeyDown={(event) => {
							if (event.key === "Enter") void load(planId, query);
						}}
						placeholder="搜索节点"
						value={query}
					/>
				</div>
				<Button disabled={!planId || loading} onClick={() => void load(planId, query)}>
					查询
				</Button>
				<select
					aria-label="关注对象类型"
					value={filters.kind || ""}
					onChange={(e) => setFilters({ kind: e.target.value as RelationshipFilters["kind"] })}
				>
					<option value="">全部对象类型</option>
					<option value="MODEL">模型</option>
					<option value="DIMENSION">维度</option>
					<option value="STANDARD">标准</option>
					<option value="INDICATOR">指标</option>
				</select>
				<select
					aria-label="关系焦点对象"
					value={filters.focus || ""}
					onChange={(e) => setFilters((v) => ({ ...v, focus: e.target.value }))}
				>
					<option value="">选择焦点对象</option>
					{graph?.nodes
						.filter((n) => n.kind !== "PLAN" && (!filters.kind || n.kind === filters.kind))
						.map((n) => (
							<option key={n.id} value={n.id}>
								{n.label}
							</option>
						))}
				</select>
				<select
					aria-label="关系方向"
					disabled={!filters.focus}
					value={filters.direction || "ALL"}
					title={!filters.focus ? "请先选择焦点对象" : undefined}
					onChange={(e) => setFilters((v) => ({ ...v, direction: e.target.value as RelationshipFilters["direction"] }))}
				>
					<option value="ALL">全部关联</option>
					<option value="UPSTREAM">上游来源</option>
					<option value="DOWNSTREAM">下游使用</option>
				</select>
				<span />
				{projection?.nodes.length ? (
					<strong className="dmx-graph-summary">
						{projection.nodes.length} 个节点 · {projection.edges.length} 条关系
					</strong>
				) : null}
			</div>
			{graph?.nextCursor ? (
				<Button
					disabled={loading || graph.nodes.length >= 2000}
					onClick={() => void load(planId, query, graph.nextCursor || undefined)}
				>
					继续加载关系
				</Button>
			) : null}
			{graph?.truncated ? <p>当前为已加载范围，可继续加载或缩小对象范围；未加载的关系不计入当前结果。</p> : null}
			{loading ? (
				<RequestState kind="loading" title="正在加载关系图" />
			) : failure ? (
				<RequestState
					description={failure.message}
					kind={failure.kind === "permission" ? "permission" : "error"}
					onRetry={failure.kind === "request" ? () => void load(planId, query) : undefined}
					title={failure.kind === "permission" ? "无权访问关系图" : "关系图加载失败"}
				/>
			) : !graph ? (
				<RequestState description="服务端尚未返回可用的模型关系数据。" kind="empty" title="暂无关系数据" />
			) : !projection?.nodes.length ? (
				<RequestState
					description={query.trim() ? "当前已加载范围未命中关联，请调整关键词或继续加载关系。" : emptyState.description}
					kind="empty"
					title={query.trim() ? "未找到关联节点" : emptyState.title}
				/>
			) : (
				<div className="dmx-graph-canvas">
					<LineageGraph
						edges={projection.edges}
						emptyText={emptyState.title}
						height={620}
						layoutDirection="LR"
						minimumReadableZoom={0.65}
						nodes={projection.nodes}
						onNodeClick={openNode}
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
			{reference ? <RelationshipReferenceDialog node={reference} onClose={() => setReference(null)} /> : null}
			{route.view === "models" && planId ? <ModelVersionGraphPanel key={planId} planId={planId} /> : null}
			{route.view === "models" ? (
				<ModelRelationshipGraphAction node={graph?.nodes.find((node) => node.id === filters.focus)} />
			) : null}
		</main>
	);
}
