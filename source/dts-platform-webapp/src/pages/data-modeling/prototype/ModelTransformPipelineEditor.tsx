import { type ReactNode, useEffect, useRef, useState } from "react";
import type { ModelInputFieldSource } from "@/api/modelInputInspectionApi";
import { ModelNodePreviewPanel } from "./ModelNodePreviewPanel";
import { ModelTransformPipelineNodeFields } from "./ModelTransformPipelineNodeFields";
import { Button } from "./PrototypePrimitives";
import {
	inspectPipeline,
	movePipelineStep,
	PIPELINE_KINDS,
	type PipelineInspection,
	type PipelineNode,
	pipelineFields,
	pipelineIssue,
	type TransformPipeline,
} from "./services/modelTransformPipeline";
import type { ModelSpecDraft, ModelWorkbenchContext } from "./services/modelWorkbenchService";
import "./model-transform-pipeline.css";

const labels: Record<string, string> = {
	SOURCE: "来源",
	BASELINE: "原加工配置",
	MAP: "字段映射与清洗",
	FILTER: "过滤",
	DEDUP: "去重",
	JOIN: "关联",
	AGGREGATE: "分组聚合",
	UNION: "合并",
	WINDOW: "窗口计算",
	SORT: "排序",
	SPLIT: "拆分",
	TARGET: "输出",
};
type Props = {
	draft: ModelSpecDraft;
	context: ModelWorkbenchContext;
	sources: ModelInputFieldSource[];
	inputCount: number;
	sourceLoading: boolean;
	sourceError: string;
	onRefreshSources: () => void;
	onChange: (draft: ModelSpecDraft) => void;
	onRestore: () => void;
	renderBaseline: (node: PipelineNode, onChange: (node: PipelineNode) => void) => ReactNode;
};
export function ModelTransformPipelineEditor({
	draft,
	context,
	sources,
	inputCount,
	sourceLoading,
	sourceError,
	onRefreshSources,
	onChange,
	onRestore,
	renderBaseline,
}: Props) {
	const pipeline = draft.pipeline as TransformPipeline;
	const [selected, setSelected] = useState(pipeline.output);
	const [kind, setKind] = useState("FILTER");
	const [message, setMessage] = useState("");
	const [past, setPast] = useState<TransformPipeline[]>([]),
		[future, setFuture] = useState<TransformPipeline[]>([]);
	const [check, setCheck] = useState<{
		key: string;
		selectedStepId?: string;
		state: "loading" | "success" | "error";
		value?: PipelineInspection;
		error?: string;
	} | null>(null);
	const request = useRef(0);
	const currentSelection = useRef(selected);

	const schemaSaved = Boolean(draft.base) && JSON.stringify(draft.fields) === JSON.stringify(draft.base?.fields);
	const key = JSON.stringify([
		draft.base?.id,
		draft.base?.revision,
		draft.base?.checksum,
		draft.fields,
		inputCount,
		pipeline,
	]);
	const currentKey = useRef(key);
	currentKey.current = key;
	useEffect(
		() => () => {
			request.current += 1;
		},
		[],
	);
	const editable =
		pipeline.version === 1 &&
		pipeline.nodes.every((node) => PIPELINE_KINDS.includes(node.kind as (typeof PIPELINE_KINDS)[number])) &&
		context.implementationCapabilities.settingKeys.includes("pipeline");
	const node =
		pipeline.nodes.find((n) => n.id === selected) ||
		pipeline.nodes.find((n) => n.id === pipeline.output) ||
		pipeline.nodes[0];
	currentSelection.current = node?.id || "";
	const issue = pipelineIssue(draft);
	const apply = (next: TransformPipeline) => {
		setPast((value) => [...value, pipeline].slice(-10));
		setFuture([]);
		setMessage("");
		onChange({ ...draft, pipeline: next });
	};
	const change = (next: PipelineNode) =>
		apply({ ...pipeline, nodes: pipeline.nodes.map((n) => (n.id === next.id ? next : n)) });
	const undo = () => {
		const next = past[past.length - 1];
		if (!next) return;
		setPast(past.slice(0, -1));
		setFuture([pipeline, ...future].slice(0, 10));
		onChange({ ...draft, pipeline: next });
	};
	const redo = () => {
		const next = future[0];
		if (!next) return;
		setPast([...past, pipeline].slice(-10));
		setFuture(future.slice(1));
		onChange({ ...draft, pipeline: next });
	};
	const add = () => {
		let index = 1;
		while (pipeline.nodes.some((n) => n.id === `step_${index}`)) index++;
		const id = `step_${index}`;
		const parent = node?.kind === "TARGET" ? node.inputs[0] : node?.id;
		const fields = pipelineFields(pipeline, parent || "");
		const other = pipeline.nodes.find((n) => n.id !== parent && n.kind !== "TARGET")?.id || "";
		let inputs = kind === "SOURCE" ? [] : [parent || ""];
		let config: Record<string, unknown>;
		switch (kind) {
			case "SOURCE":
				config = { inputIndex: sources[0]?.index || 0, fields: [] };
				break;
			case "MAP":
				config = { fields: fields.map((f) => ({ ...f, sourceField: f.name, expression: { kind: "INPUT" } })) };
				break;
			case "FILTER":
				config = { filters: [{ field: "", operator: "EQ", valueType: "STRING", value: "" }] };
				break;
			case "DEDUP":
				config = { partitionBy: [], orderBy: [], tieBreakers: [] };
				break;
			case "JOIN":
				inputs = [parent || "", other];
				config = {
					type: "LEFT",
					conditions: [{ leftField: "", rightField: "" }],
					fields: fields.map((f) => ({ name: f.name, side: "LEFT", field: f.name })),
				};
				break;
			case "UNION":
				inputs = [parent || "", other];
				config = { all: true, missingFields: "REJECT" };
				break;
			case "AGGREGATE":
				config = { groupBy: [], aggregations: [{ name: "row_count", function: "COUNT", sourceField: "*" }] };
				break;
			case "WINDOW":
				config = {
					partitionBy: [],
					orderBy: [],
					tieBreakers: [],
					frame: "RUNNING_ROWS",
					columns: [{ name: "row_number", function: "ROW_NUMBER", sourceField: "" }],
				};
				break;
			case "SORT":
				config = {
					orderBy: [{ field: fields[0]?.name || "", direction: "ASC", nulls: "LAST" }],
				};
				break;
			case "SPLIT":
				config = {
					mode: "COLUMN_SPLIT",
					sourceField: fields[0]?.name || "",
					delimiter: ",",
					targets: ["part_1", "part_2"],
					keepSource: true,
				};
				break;
			default:
				return;
		}
		const next: PipelineNode = { id, kind, inputs, config };
		const nodes = pipeline.nodes.map((n) =>
			n.id === pipeline.output && kind !== "SOURCE" && n.inputs[0] === parent ? { ...n, inputs: [id] } : n,
		);
		apply({ ...pipeline, nodes: [...nodes, next] });
		setSelected(id);
	};
	const remove = () => {
		if (!node || node.kind === "TARGET") return;
		if (pipeline.nodes.some((n) => n.inputs.includes(node.id))) {
			setMessage("此步骤仍被其他步骤引用，请先修改连接后再删除。");
			return;
		}
		apply({ ...pipeline, nodes: pipeline.nodes.filter((n) => n.id !== node.id) });
		setSelected(pipeline.output);
	};
	const inspect = async (selectedStepId?: string) => {
		const owner = draft.base;
		if (!owner) return;
		const sequence = ++request.current;
		setCheck({ key, selectedStepId, state: "loading" });
		try {
			const value = await inspectPipeline(draft, inputCount, selectedStepId);
			if (
				value.modelSpecId !== owner.id ||
				value.modelRevision !== owner.revision ||
				value.modelChecksum !== owner.checksum ||
				value.executionStatus !== "NOT_EXECUTED" ||
				value.inspection.schemaOrigin !== "DECLARED" ||
				value.inspectedStepId !== selectedStepId
			) {
				throw new Error("步骤检查结果与请求版本不一致，请重新检查");
			}
			if (
				request.current === sequence &&
				currentKey.current === key &&
				(!selectedStepId || currentSelection.current === selectedStepId)
			) {
				setCheck({ key, selectedStepId, state: "success", value });
			}
		} catch (error) {
			if (
				request.current === sequence &&
				currentKey.current === key &&
				(!selectedStepId || currentSelection.current === selectedStepId)
			) {
				const response = error as { response?: { data?: { message?: string; data?: { location?: string } } } };
				const serverMessage = response.response?.data?.message;
				const location = response.response?.data?.data?.location;
				setCheck({
					key,
					selectedStepId,
					state: "error",
					error: serverMessage
						? `${serverMessage}${location ? `（${location}）` : ""}`
						: error instanceof Error
							? error.message
							: "步骤检查失败，配置已保留，请重试",
				});
			}
		}
	};
	const fresh = check?.key === key && (!check?.selectedStepId || check.selectedStepId === node?.id);
	const canRestore =
		pipeline.version === 1 &&
		pipeline.nodes.length === 2 &&
		pipeline.nodes.some((n) => n.kind === "BASELINE") &&
		pipeline.nodes.find((n) => n.kind === "TARGET")?.inputs[0] ===
			pipeline.nodes.find((n) => n.kind === "BASELINE")?.id;
	const inspected =
		node && fresh && check?.state === "success" ? check.value?.inspection.nodes.find((n) => n.id === node.id) : null;
	const fields = node ? pipelineFields(pipeline, node.id) : [];
	return (
		<section className="dmx-pipeline dmx-workbench-editor__wide-field">
			<header className="dmx-pipeline__toolbar">
				<strong>多步骤加工</strong>
				<Button disabled={!editable || !past.length} onClick={undo}>
					撤销
				</Button>
				<Button disabled={!editable || !future.length} onClick={redo}>
					重做
				</Button>
				<Button
					disabled={
						!editable || Boolean(issue) || !schemaSaved || inputCount < 1 || (fresh && check?.state === "loading")
					}
					onClick={() => void inspect()}
				>
					检查步骤与字段
				</Button>
				<Button disabled={!canRestore} onClick={onRestore}>
					返回基础配置
				</Button>
			</header>
			<p>
				步骤连接决定计算顺序，内部步骤生成同一模型中的查询，不逐步创建物理表。保存、结构部署和数据计算仍为独立动作。
			</p>
			<small>
				此处编辑加工草稿；保存设计不代表加工检查、部署或数据计算完成。可执行版本会沿字段及过滤、关联、排序等依赖核对输出密级。
			</small>
			{sourceLoading ? <output>正在读取固定来源的字段元数据…</output> : null}
			{sourceError ? (
				<div role="alert">
					{sourceError}
					<Button onClick={onRefreshSources}>重试读取来源字段</Button>
				</div>
			) : null}
			{!editable ? <p role="alert">当前版本或执行目标尚不支持编辑这些步骤，原配置已保留。</p> : null}
			{issue ? <p role="alert">{issue}</p> : null}
			{message ? <p role="alert">{message}</p> : null}
			{check && !fresh ? <output>配置、选中步骤或模型版本已变化，需重新检查；旧检查不代表当前配置有效。</output> : null}
			{fresh && check?.state === "loading" ? <output>正在检查配置，不读取业务数据…</output> : null}
			{fresh && check?.state === "error" ? <p role="alert">{check.error}</p> : null}
			{fresh && check?.state === "success" ? (
				<output>
					{check.selectedStepId ? `步骤 ${check.selectedStepId} 及必要上游的声明检查通过` : "步骤及声明字段检查通过"}
					；尚未连接数据源、生成运行结果或执行质量检测。
				</output>
			) : null}
			{!schemaSaved ? <small>可以先编辑步骤；保存当前模型字段设计后再使用服务端步骤检查。</small> : null}
			{node ? <ModelNodePreviewPanel draft={draft} selectedStepId={node.id} schemaSaved={schemaSaved} /> : null}
			<div className="dmx-pipeline__layout">
				<aside>
					<ol aria-label="加工步骤">
						{pipeline.nodes.map((item) => (
							<li key={item.id}>
								<button type="button" aria-pressed={node?.id === item.id} onClick={() => setSelected(item.id)}>
									{labels[item.kind] || item.kind} · {item.id}
									<small>{item.inputs.length ? `输入：${item.inputs.join("、")}` : "起始步骤"}</small>
								</button>
							</li>
						))}
					</ol>
					<label>
						添加步骤类型
						<select value={kind} disabled={!editable} onChange={(e) => setKind(e.target.value)}>
							{PIPELINE_KINDS.filter((k) => !["BASELINE", "TARGET"].includes(k)).map((k) => (
								<option key={k} value={k}>
									{labels[k]}
								</option>
							))}
						</select>
					</label>
					<Button disabled={!editable || pipeline.nodes.length >= 64} onClick={add}>
						添加步骤
					</Button>
				</aside>
				<div className="dmx-pipeline__detail">
					{node ? (
						<>
							<header className="dmx-pipeline__toolbar">
								<strong>
									{labels[node.kind] || node.kind} · {node.id}
								</strong>
								<Button
									disabled={
										!schemaSaved ||
										inputCount < 1 ||
										pipeline.version !== 1 ||
										!context.implementationCapabilities.settingKeys.includes("pipeline") ||
										(fresh && check?.state === "loading")
									}
									onClick={() => void inspect(node.id)}
								>
									检查此步骤
								</Button>
								<Button
									disabled={!editable || !movePipelineStep(pipeline, node.id)}
									onClick={() => {
										const next = movePipelineStep(pipeline, node.id);
										if (next) apply(next);
									}}
								>
									前移加工步骤
								</Button>
								<Button disabled={!editable || node.kind === "TARGET"} onClick={remove}>
									删除步骤
								</Button>
							</header>
							<fieldset disabled={!editable}>
								{node.inputs.map((input, index) => (
									// biome-ignore lint/suspicious/noArrayIndexKey: JOIN sides and ordered UNION input slots use positional identity; values are controlled.
									<label key={index}>
										输入{index + 1}
										<select
											value={input}
											onChange={(e) =>
												change({ ...node, inputs: node.inputs.map((v, i) => (i === index ? e.target.value : v)) })
											}
										>
											<option value="">请选择步骤</option>
											{input && !pipeline.nodes.some((n) => n.id === input) ? (
												<option value={input}>{input}（已移除）</option>
											) : null}
											{pipeline.nodes
												.filter((n) => n.id !== node.id && n.kind !== "TARGET")
												.map((n) => (
													<option key={n.id} value={n.id}>
														{labels[n.kind] || n.kind} · {n.id}
													</option>
												))}
										</select>
										{node.kind === "UNION" && node.inputs.length > 2 ? (
											<Button onClick={() => change({ ...node, inputs: node.inputs.filter((_, i) => i !== index) })}>
												移除此输入
											</Button>
										) : null}
									</label>
								))}
								{node.kind === "UNION" ? (
									<Button
										disabled={node.inputs.length >= 8}
										onClick={() => change({ ...node, inputs: [...node.inputs, ""] })}
									>
										增加合并输入
									</Button>
								) : null}
								{editable ? (
									<ModelTransformPipelineNodeFields
										key={node.id}
										node={node}
										pipeline={pipeline}
										draft={draft}
										context={context}
										sources={sources}
										onChange={change}
										renderBaseline={renderBaseline}
									/>
								) : (
									<pre>{JSON.stringify(node.config, null, 2)}</pre>
								)}
							</fieldset>
							<details open>
								<summary>本步骤字段（{inspected ? "服务端声明检查" : "配置声明，待检查"}）</summary>
								<ul>
									{(inspected?.fields || fields).map((f, i) => (
										<li key={`${f.name}:${i}`}>
											{f.name || "未命名"} · {f.dataType}
										</li>
									))}
								</ul>
								<small>这不是数据样本或实际扫描结果。</small>
							</details>
						</>
					) : (
						<p>尚未选择加工步骤。</p>
					)}
				</div>
			</div>
		</section>
	);
}
