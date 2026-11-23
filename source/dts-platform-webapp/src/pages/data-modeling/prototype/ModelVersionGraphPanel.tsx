import { useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import {
	getModelVersionGraph,
	getModelVersionGraphOptions,
	type ModelVersionGraph,
	type ModelVersionGraphOptions,
	type ModelVersionGraphNode,
} from "@/api/modelVersionGraphApi";
import { LineageGraph } from "@/components/lineage";
import { CompactTable } from "@/components/table";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

export function ModelVersionGraphPanel({ planId }: { planId: string }) {
	const [opened, setOpened] = useState(false);
	const [options, setOptions] = useState<ModelVersionGraphOptions | null>(null);
	const [binding, setBinding] = useState("");
	const [scope, setScope] = useState<"DEPLOYMENT" | "RUN">("DEPLOYMENT");
	const [run, setRun] = useState("");
	const [graph, setGraph] = useState<ModelVersionGraph | null>(null);
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const [query, setQuery] = useState("");
	const epoch = useRef(0);
	const navigate = useNavigate();
	const loadOptions = async (selected?: string) => {
		const request = ++epoch.current;
		setBusy(true);
		setOptions(null);
		setFailure("");
		setGraph(null);
		setRun("");
		setBinding(selected ?? "");
		try {
			const value = await getModelVersionGraphOptions(planId, selected);
			if (request === epoch.current) setOptions(value);
		} catch (error) {
			if (request === epoch.current)
				setFailure(normalizeModelingRequestFailure(error, "任务和运行范围读取失败。").message);
		} finally {
			if (request === epoch.current) setBusy(false);
		}
	};
	useEffect(() => {
		setOptions(null);
		setBinding("");
		setRun("");
		setGraph(null);
		setQuery("");
		if (opened) void loadOptions();
		return () => {
			epoch.current++;
		};
	}, [planId, opened]);
	const read = async () => {
		const request = ++epoch.current;
		setBusy(true);
		setFailure("");
		setGraph(null);
		try {
			const value = await getModelVersionGraph(planId, binding, scope === "RUN" ? run : undefined);
			if (request === epoch.current) setGraph(value);
		} catch (error) {
			if (request === epoch.current) setFailure(normalizeModelingRequestFailure(error, "版本图谱读取失败。").message);
		} finally {
			if (request === epoch.current) setBusy(false);
		}
	};
	const selected =
		graph?.nodes.filter(
			(node) =>
				!query.trim() ||
				`${node.name} ${node.targetIdentifier ?? ""}`.toLowerCase().includes(query.trim().toLowerCase()),
		) ?? [];
	const visible = selected.slice(0, 80);
	const ids = new Set(visible.map((node) => node.id));
	const open = (node: ModelVersionGraphNode) =>
		navigate(
			`/data-modeling/dimensions/workbench?${new URLSearchParams({ modelSpecId: node.modelSpecId, revision: String(node.modelRevision) })}`,
		);
	return (
		<details className="dmx-version-graph" onToggle={(event) => setOpened(event.currentTarget.open)}>
			<summary className="dmx-version-graph__summary">
				<span className="dmx-version-graph__title">部署与运行版本图谱</span>
				<span className="dmx-version-graph__subtitle">按加工任务或运行记录核对固定版本加工引用</span>
			</summary>
			{opened ? (
				<div className="dmx-version-graph__body">
					<p className="dmx-version-graph__intro">
						上方关系图来自设计声明。这里按所选任务或运行记录查看固定加工引用，不自动修改模型或重算下游。
					</p>
					<div className="dmx-version-graph__controls">
						<label>
							<span>图谱范围</span>
							<select
								aria-label="版本图谱范围"
								value={scope}
								disabled={busy}
								onChange={(event) => {
									setScope(event.target.value as typeof scope);
									setGraph(null);
								}}
							>
								<option value="DEPLOYMENT">任务部署版本</option>
								<option value="RUN">所选运行版本</option>
							</select>
						</label>
						<label>
							<span>加工任务</span>
							<select
								aria-label="版本图谱任务"
								value={binding}
								disabled={busy}
								onChange={(event) => void loadOptions(event.target.value || undefined)}
							>
								<option value="">请选择任务</option>
								{options?.bindings.map((item) => (
									<option key={item.id} value={item.id}>
										{item.environment} · {item.targetKey} · 作业 r{item.jobRevision} · {item.id.slice(0, 8)}
									</option>
								))}
							</select>
						</label>
						{scope === "RUN" ? (
							<label>
								<span>运行记录</span>
								<select
									aria-label="版本图谱运行记录"
									value={run}
									disabled={busy || !binding}
									onChange={(event) => {
										setRun(event.target.value);
										setGraph(null);
									}}
								>
									<option value="">请选择运行</option>
									{options?.recentRuns.map((item) => (
										<option key={item.id} value={item.id}>
											{new Date(item.observedAt).toLocaleString("zh-CN")} · {statusLabel(item.status)} · 绑定 v
											{item.bindingVersion}
										</option>
									))}
								</select>
							</label>
						) : null}
						<div className="dmx-version-graph__actions">
							<Button primary disabled={busy || !binding || (scope === "RUN" && !run)} onClick={() => void read()}>
								{busy ? "正在读取…" : "查看固定版本图谱"}
							</Button>
							<Button disabled={busy} onClick={() => void loadOptions(binding || undefined)}>
								重新读取任务范围
							</Button>
						</div>
					</div>
					{options?.moreBindings ? (
						<p className="dmx-version-graph__note">当前为前100个任务；可在任务页按具体任务定位，当前数量不代表所有任务。</p>
					) : null}
					{failure ? (
						<p className="dmx-inline-error" role="alert">
							{failure}
						</p>
					) : null}
					{graph ? (
						<div className="dmx-version-graph__result">
							<div className="dmx-version-graph__meta">
								<p>
									{graph.scope === "RUN"
										? `运行 ${graph.runGroupId}`
										: graph.deploymentMatchesDesired
											? "所选任务已部署的固定版本"
											: "所选任务配置；实际部署与该配置尚未对应"}{" "}
									· 绑定 v{graph.selectedBindingVersion} · {graph.environment ?? "历史环境未知"} ·{" "}
									{graph.executionTargetKey ?? "历史执行目标未知"} · {new Date(graph.observedAt).toLocaleString("zh-CN")}
								</p>
								{graph.scope === "RUN" ? (
									<p>
										运行方式：
										{graph.runMode
											? { TRIAL: "只读试算", INITIALIZE: "首次装载", INCREMENTAL: "逐键增量", BACKFILL: "范围补数" }[
													graph.runMode
												]
											: "历史方式未知"}
										。 运行输出范围：
										{graph.outputRange
											? `${graph.outputRange.field} ${graph.outputRange.fromInclusive} 至 ${graph.outputRange.toExclusive}（不含）`
											: "未记录日期范围"}
										。业务数据完整覆盖尚未确认。
									</p>
								) : null}
								{graph.incompleteReferences ? (
									<p className="dmx-version-graph__warning" role="status">
										存在未确认、不可见或范围外的引用；图中未用当前设计代替历史身份。
									</p>
								) : null}
								<p className="dmx-version-graph__note">字段血缘尚未确认；模型内部步骤未采集独立耗时、行数或质量结果。</p>
							</div>
							<div className="dmx-version-graph__locate">
								<label>
									<span>定位图中模型</span>
									<input
										aria-label="定位版本图谱模型"
										placeholder="输入模型名称或目标表名"
										value={query}
										onChange={(event) => setQuery(event.target.value)}
									/>
								</label>
								{selected.length > 80 ? (
									<span className="dmx-version-graph__note">图中显示前80个命中模型，其余见下表，可输入名称定位。</span>
								) : null}
							</div>
							<div className="dmx-version-graph__canvas">
								<LineageGraph
									height={460}
									layoutDirection="LR"
									minimumReadableZoom={0.65}
									showMiniMap={false}
									nodes={visible.map((node) => ({
										id: node.id,
										name: node.name,
										kind: "model",
										type: `设计 V${node.modelRevision} · 加工 ${node.implementationRevision == null ? "未知" : `V${node.implementationRevision}`}`,
										status: graph.scope === "RUN" && node.artifactMetadataVerified ? node.status : undefined,
									}))}
									edges={graph.edges
										.filter((edge) => ids.has(edge.source) && ids.has(edge.target))
										.map((edge) => ({ fromId: edge.source, toId: edge.target, relationType: "固定加工引用" }))}
									onNodeClick={(item) => {
										const node = visible.find((value) => value.id === item.id);
										if (node) open(node);
									}}
								/>
							</div>
							<CompactTable
								rowKey="id"
								dataSource={selected}
								pagination={{ defaultPageSize: 10 }}
								columns={[
									{ title: "模型", dataIndex: "name" },
									{ title: "设计修订", dataIndex: "modelRevision", render: (value: number) => `V${value}` },
									{
										title: "加工修订",
										dataIndex: "implementationRevision",
										render: (value: number | null) => (value == null ? "未知" : `V${value}`),
									},
									{
										title: graph.scope === "RUN" ? "运行状态" : "部署状态",
										dataIndex: "status",
										render: (value: string) => statusLabel(value),
									},
									{
										title: "固定身份",
										dataIndex: "referenceStatus",
										render: (value: string) => (value === "KNOWN" ? "已确认版本" : "历史身份未知"),
									},
									{
										title: "产物与结构核验",
										dataIndex: "artifactMetadataVerified",
										render: (value: boolean) =>
											graph.scope === "RUN" ? (value ? "已核验" : "未取得核验记录") : "由运行记录提供",
									},
									{
										title: "操作",
										render: (_: unknown, row: ModelVersionGraphNode) => (
											<Button onClick={() => open(row)}>查看设计快照</Button>
										),
									},
								]}
							/>
						</div>
					) : null}
				</div>
			) : null}
		</details>
	);
}
