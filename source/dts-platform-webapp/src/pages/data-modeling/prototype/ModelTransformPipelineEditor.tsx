import { type ReactNode, useEffect, useRef, useState } from "react";
import type { ModelInputFieldSource } from "@/api/modelInputInspectionApi";
import { ModelNodePreviewPanel } from "./ModelNodePreviewPanel";
import { ModelTransformPipelineNodeFields } from "./ModelTransformPipelineNodeFields";
import { Button } from "./PrototypePrimitives";
import {
	compilePipelineOrchestration,
	executePipelineOrchestration,
	inspectPipeline,
	isMultiStageOrchestration,
	movePipelineStep,
	PIPELINE_KINDS,
	type PipelineInspection,
	type PipelineNode,
	type PipelineOrchestrationCompileResult,
	type PipelineOrchestrationExecuteResult,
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
	QUERY: "独立查询",
	SCRIPT: "脚本节点",
	BULK_LOAD: "批量加载",
	TARGET: "输出",
};
const stageKindLabels: Record<string, string> = {
	SQL_MODEL: "SQL 模型阶段",
	SCRIPT_REF: "脚本沙箱阶段",
	BULK_LOAD_REF: "批量加载阶段",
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
	const [orchestration, setOrchestration] = useState<{
		key: string;
		state: "loading" | "success" | "error";
		value?: PipelineOrchestrationCompileResult;
		error?: string;
	} | null>(null);
	const [orchestrateDryRun, setOrchestrateDryRun] = useState(true);
	const [confirmingLiveExec, setConfirmingLiveExec] = useState(false);
	const [orchestrationExec, setOrchestrationExec] = useState<{
		key: string;
		state: "loading" | "success" | "error";
		value?: PipelineOrchestrationExecuteResult;
		error?: string;
	} | null>(null);
	const request = useRef(0);
	const orchRequest = useRef(0);
	const orchExecRequest = useRef(0);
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
			orchRequest.current += 1;
			orchExecRequest.current += 1;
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
		setConfirmingLiveExec(false);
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
		const prefix = kind === "TARGET" ? "target" : "step";
		let index = 1;
		while (pipeline.nodes.some((n) => n.id === `${prefix}_${index}`)) index++;
		const id = `${prefix}_${index}`;
		const parent = node?.kind === "TARGET" ? node.inputs[0] : node?.id;
		const fields = pipelineFields(pipeline, parent || "");
		const other = pipeline.nodes.find((n) => n.id !== parent && n.kind !== "TARGET")?.id || "";
		let inputs = ["SOURCE", "QUERY", "BULK_LOAD"].includes(kind) ? [] : parent ? [parent] : [];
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
			case "QUERY":
				config = { sql: "SELECT 1 AS id" };
				break;
			case "SCRIPT":
				config = {
					scriptId: `script_${index}`,
					versionNo: 1,
					scriptType: "PYTHON",
					timeoutSeconds: 60,
				};
				break;
			case "BULK_LOAD":
				config = {
					ingestionTaskId: "",
					targetSchema: "ods",
					targetTable: `ods_load_${index}`,
					loadMode: "INCREMENTAL",
				};
				break;
			case "TARGET": {
				const safeBase = (draft.physicalName || "model_out").replace(/[^A-Za-z0-9_]/g, "_").replace(/^[^A-Za-z_]/, "t_");
				config = {
					fields: fields.length ? fields.map((f) => f.name) : draft.fields.map((f) => f.name),
					targetSchema: "dwd",
					targetTable: `${safeBase}_${index}`,
				};
				break;
			}
			default:
				return;
		}
		const next: PipelineNode = { id, kind, inputs, config };
		const shouldRewirePrimaryOutput = !["SOURCE", "QUERY", "BULK_LOAD", "TARGET"].includes(kind);
		const nodes = pipeline.nodes.map((n) =>
			n.id === pipeline.output && shouldRewirePrimaryOutput && n.inputs[0] === parent ? { ...n, inputs: [id] } : n,
		);
		const updatedNodes = [...nodes, next];
		const targetIds = updatedNodes.filter((n) => n.kind === "TARGET").map((n) => n.id);
		const updatedPipeline: TransformPipeline =
			targetIds.length > 1 ? { ...pipeline, outputs: targetIds, nodes: updatedNodes } : { ...pipeline, nodes: updatedNodes };
		apply(updatedPipeline);
		setSelected(id);
	};
	const remove = () => {
		if (!node || (node.kind === "TARGET" && node.id === pipeline.output)) return;
		if (pipeline.nodes.some((n) => n.inputs.includes(node.id))) {
			setMessage("此步骤仍被其他步骤引用，请先修改连接后再删除。");
			return;
		}
		const remaining = pipeline.nodes.filter((n) => n.id !== node.id);
		const targetIds = remaining.filter((n) => n.kind === "TARGET").map((n) => n.id);
		const nextPipeline: TransformPipeline = { ...pipeline, nodes: remaining };
		if (targetIds.length > 1) {
			nextPipeline.outputs = targetIds;
		} else {
			delete nextPipeline.outputs;
		}
		apply(nextPipeline);
		setSelected(pipeline.output);
	};
	const compileOrchestration = async () => {
		const owner = draft.base;
		if (!owner) return;
		const sequence = ++orchRequest.current;
		setOrchestration({ key, state: "loading" });
		try {
			const value = await compilePipelineOrchestration(draft);
			if (orchRequest.current === sequence && currentKey.current === key) {
				setOrchestration({ key, state: "success", value });
			}
		} catch (error) {
			if (orchRequest.current === sequence && currentKey.current === key) {
				const response = error as { response?: { data?: { message?: string; data?: { location?: string } } } };
				const serverMessage = response.response?.data?.message;
				const location = response.response?.data?.data?.location;
				setOrchestration({
					key,
					state: "error",
					error: serverMessage
						? `${serverMessage}${location ? `（${location}）` : ""}`
						: error instanceof Error
							? error.message
							: "编排编译预览失败，请检查节点配置后重试",
				});
			}
		}
	};
	const runOrchestration = async (dryRun: boolean) => {
		const owner = draft.base;
		if (!owner) return;
		const sequence = ++orchExecRequest.current;
		setOrchestrationExec({ key, state: "loading" });
		try {
			const value = await executePipelineOrchestration(owner.id, pipeline, {
				dryRun,
				maxPreviewRows: 50,
				modelRevision: owner.revision,
				modelChecksum: owner.checksum,
			});
			if (orchExecRequest.current === sequence && currentKey.current === key) {
				setOrchestrationExec({ key, state: "success", value });
			}
		} catch (error) {
			if (orchExecRequest.current === sequence && currentKey.current === key) {
				const response = error as { response?: { data?: { message?: string; data?: { location?: string } } } };
				const serverMessage = response.response?.data?.message;
				const location = response.response?.data?.data?.location;
				setOrchestrationExec({
					key,
					state: "error",
					error: serverMessage
						? `${serverMessage}${location ? `（${location}）` : ""}`
						: error instanceof Error
							? error.message
							: "编排执行失败，请检查节点配置后重试",
				});
			}
		}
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
	const orchestrationFresh = orchestration?.key === key;
	const execFresh = orchestrationExec?.key === key;
	const multiStage = isMultiStageOrchestration(pipeline);
	const hasBranchSplit = pipeline.nodes.some((n) => n.kind === "SPLIT" && n.config.mode === "BRANCH_SPLIT");
	const canRestore =
		pipeline.version === 1 &&
		pipeline.nodes.length === 2 &&
		pipeline.nodes.some((n) => n.kind === "BASELINE") &&
		pipeline.nodes.find((n) => n.kind === "TARGET")?.inputs[0] ===
			pipeline.nodes.find((n) => n.kind === "BASELINE")?.id;
	const inspected =
		node && fresh && check?.state === "success" ? check.value?.inspection.nodes.find((n) => n.id === node.id) : null;
	const fields = node ? pipelineFields(pipeline, node.id) : [];
	const patchNodeConfig = (patch: Record<string, unknown>) => {
		if (!node) return;
		const nextConfig: Record<string, unknown> = { ...node.config };
		for (const [k, v] of Object.entries(patch)) {
			if (v === undefined) {
				delete nextConfig[k];
			} else {
				nextConfig[k] = v;
			}
		}
		change({ ...node, config: nextConfig });
	};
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
						!editable ||
						multiStage ||
						Boolean(issue) ||
						!schemaSaved ||
						inputCount < 1 ||
						(fresh && check?.state === "loading")
					}
					onClick={() => void inspect()}
				>
					检查步骤与字段
				</Button>
				<Button
					disabled={!editable || !draft.base || (orchestrationFresh && orchestration?.state === "loading")}
					onClick={() => void compileOrchestration()}
				>
					编排编译预览
				</Button>
				<label className="inline-flex items-center gap-1 text-xs">
					<input
						type="checkbox"
						checked={orchestrateDryRun}
						disabled={!editable || !draft.base || (execFresh && orchestrationExec?.state === "loading")}
						onChange={(e) => {
							const nextDryRun = e.target.checked;
							setOrchestrateDryRun(nextDryRun);
							if (nextDryRun) setConfirmingLiveExec(false);
						}}
					/>
					预演模式（Dry-Run）
				</label>
				<Button
					disabled={!editable || !draft.base || (execFresh && orchestrationExec?.state === "loading")}
					onClick={() => {
						if (orchestrateDryRun) {
							setConfirmingLiveExec(false);
							void runOrchestration(true);
						} else {
							setConfirmingLiveExec(true);
						}
					}}
				>
					执行编排
				</Button>
				<Button disabled={!canRestore} onClick={onRestore}>
					返回基础配置
				</Button>
			</header>
			<p>
				步骤连接决定计算顺序，内部步骤生成同一模型中的查询，不逐步创建物理表；包含独立查询、脚本节点、批量加载或多输出目标时可通过“编排编译预览”查看多阶段编排计划。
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
			{orchestration && !orchestrationFresh ? <output>加工步骤已更新，请重新点击“编排编译预览”刷新多阶段计划。</output> : null}
			{orchestrationFresh && orchestration?.state === "loading" ? <output>正在编译多阶段编排计划（仅静态编译，不执行）…</output> : null}
			{orchestrationFresh && orchestration?.state === "error" ? <p role="alert">{orchestration.error}</p> : null}
			{orchestrationFresh && orchestration?.state === "success" && orchestration.value ? (
				<details open className="rounded border border-slate-200 bg-slate-50/70 p-3">
					<summary>
						编排编译预览通过：共 {orchestration.value.plan.stages.length} 个阶段、
						{orchestration.value.plan.targetArtifacts.length} 个输出目标、
						{orchestration.value.plan.sharedStagingCtes.length} 个共享暂存 CTE（尚未执行）
					</summary>
					<ol className="mt-2 space-y-2 text-xs">
						{orchestration.value.plan.stages.map((stage, idx) => (
							<li key={stage.stageId} className="rounded border border-slate-200 bg-white p-2">
								<div className="font-medium">
									#{idx + 1} {stage.stageId} · {stageKindLabels[stage.stageKind] || stage.stageKind}
									{stage.branchKey ? `（分支：${stage.branchKey}）` : ""}
									{stage.upstreamStageIds.length ? ` · 上游：${stage.upstreamStageIds.join("、")}` : ""}
								</div>
								{stage.scriptRef ? (
									<div className="mt-1 text-slate-600">
										脚本引用：{stage.scriptRef.scriptId} (v{stage.scriptRef.versionNo}, {stage.scriptRef.scriptType}
										{stage.scriptRef.timeoutSeconds ? `, 超时 ${stage.scriptRef.timeoutSeconds}s` : ""})
									</div>
								) : null}
								{stage.bulkLoadRef ? (
									<div className="mt-1 text-slate-600">
										批量加载：任务 {stage.bulkLoadRef.ingestionTaskId} → {stage.bulkLoadRef.targetSchema}.
										{stage.bulkLoadRef.targetTable} ({stage.bulkLoadRef.loadMode})
									</div>
								) : null}
								{stage.sql ? (
									<details className="mt-1">
										<summary>查看阶段编译语句</summary>
										<pre className="mt-1 max-h-48 overflow-auto rounded bg-slate-950 p-2 text-xs text-slate-100">
											{stage.sql}
										</pre>
									</details>
								) : null}
							</li>
						))}
					</ol>
					{orchestration.value.plan.targetArtifacts.length > 0 ? (
						<div className="mt-2 space-y-1 text-xs">
							<strong>多目标产出清单</strong>
							<ul>
								{orchestration.value.plan.targetArtifacts.map((target) => (
									<li key={target.targetNodeId}>
										{target.targetNodeId} → {target.targetName}
										{target.branchKey ? ` [${target.branchKey}]` : ""}（{target.fields.join(", ")}）
									</li>
								))}
							</ul>
						</div>
					) : null}
				</details>
			) : null}
			{confirmingLiveExec && !orchestrateDryRun ? (
				<div role="alert" className="rounded border border-amber-300 bg-amber-50 p-3 text-xs">
					<p>执行可能提交有权限的批量加载任务和脚本任务。查询阶段返回预览，依赖未完成结果的阶段保持待执行。</p>
					<div className="mt-2 flex gap-2">
						<Button
							onClick={() => {
								setConfirmingLiveExec(false);
								void runOrchestration(false);
							}}
						>
							确认真实执行
						</Button>
						<Button onClick={() => setConfirmingLiveExec(false)}>取消</Button>
					</div>
				</div>
			) : null}
			{orchestrationExec && !execFresh ? (
				<output>加工步骤已更新，旧编排执行结果已过期，请重新点击“执行编排”。</output>
			) : null}
			{execFresh && orchestrationExec?.state === "loading" ? (
				<output>{orchestrateDryRun ? "正在预演执行多阶段编排（Dry-Run）…" : "正在执行多阶段编排…"}</output>
			) : null}
			{execFresh && orchestrationExec?.state === "error" ? <p role="alert">{orchestrationExec.error}</p> : null}
			{execFresh && orchestrationExec?.state === "success" && orchestrationExec.value ? (
				<details open className="rounded border border-slate-200 bg-slate-50 p-3">
					<summary>
						编排执行结果：{orchestrationExec.value.execution.overallStatus}（
						{orchestrationExec.value.execution.dryRun ? "预演模式 DRY_RUN" : "真实执行"}，共{" "}
						{orchestrationExec.value.execution.stages.length} 个阶段）
					</summary>
					<ol aria-label="编排阶段执行结果" className="mt-2 space-y-2 text-xs">
						{orchestrationExec.value.execution.stages.map((stage, idx) => (
							<li key={stage.stageId} className="rounded border border-slate-200 bg-white p-2">
								<div className="font-medium">
									#{idx + 1} {stage.stageId} · {stageKindLabels[stage.stageKind] || stage.stageKind} ({stage.stageKind}) ·
									状态：{stage.status}
									{stage.branchKey ? `（分支：${stage.branchKey}）` : ""}
									{stage.upstreamStageIds.length ? ` · 上游：${stage.upstreamStageIds.join("、")}` : ""}
								</div>
								{stage.summary ? <div className="mt-1 text-slate-600">{stage.summary}</div> : null}
								{stage.previewRowCount != null ? (
									<div className="mt-1 text-slate-700">返回预览行数（rowsReturned）：{stage.previewRowCount}</div>
								) : null}
								{stage.scriptExecution ? (
									<div className="mt-1 text-slate-700">
										脚本执行：{stage.scriptExecution.scriptId} (v{stage.scriptExecution.versionNo},{" "}
										{stage.scriptExecution.scriptType})
										{stage.scriptExecution.runId ? ` · runId=${stage.scriptExecution.runId}` : ""}
										{stage.scriptExecution.executionId ? ` · executionId=${stage.scriptExecution.executionId}` : ""}
										{stage.scriptExecution.isolationMode ? ` · isolationMode=${stage.scriptExecution.isolationMode}` : ""}
										{stage.scriptExecution.runStatus ? ` · runStatus=${stage.scriptExecution.runStatus}` : ""}
										{stage.scriptExecution.exitCode != null ? ` · exitCode=${stage.scriptExecution.exitCode}` : ""}
									</div>
								) : null}
								{stage.bulkLoadPlan ? (
									<div className="mt-1 text-slate-700">
										批量加载：任务 {stage.bulkLoadPlan.ingestionTaskId} → {stage.bulkLoadPlan.qualifiedTarget} (
										{stage.bulkLoadPlan.loadMode})
										{stage.bulkLoadPlan.runId != null ? ` · 执行编号 ${stage.bulkLoadPlan.runId}` : ""}
										{stage.bulkLoadPlan.runStatus ? ` · ${stage.bulkLoadPlan.runStatus}` : ""}
									</div>
								) : null}
								{stage.errorMessage ? (
									<div role="alert" className="mt-1 text-red-700">
										执行错误：{stage.errorMessage}
									</div>
								) : null}
							</li>
						))}
					</ol>
				</details>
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
							{PIPELINE_KINDS.filter((k) => k !== "BASELINE").map((k) => (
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
										multiStage ||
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
								<Button
									disabled={!editable || (node.kind === "TARGET" && node.id === pipeline.output)}
									onClick={remove}
								>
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
										{(node.kind === "UNION" && node.inputs.length > 2) ||
										["QUERY", "SCRIPT", "BULK_LOAD"].includes(node.kind) ? (
											<Button onClick={() => change({ ...node, inputs: node.inputs.filter((_, i) => i !== index) })}>
												移除此输入
											</Button>
										) : null}
									</label>
								))}
								{node.kind === "UNION" || ["QUERY", "SCRIPT", "BULK_LOAD"].includes(node.kind) ? (
									<Button
										disabled={node.inputs.length >= 8}
										onClick={() => change({ ...node, inputs: [...node.inputs, ""] })}
									>
										{node.kind === "UNION" ? "增加合并输入" : "增加上游依赖"}
									</Button>
								) : null}
								{editable ? (
									node.kind === "QUERY" ? (
										<div className="space-y-2">
											<label>
												只读查询语句（SELECT / WITH，禁止 DDL/DML 与分号）
												<textarea
													rows={5}
													value={typeof node.config.sql === "string" ? node.config.sql : ""}
													placeholder="SELECT id, amount FROM ods.orders WHERE amount > 0"
													onChange={(e) => patchNodeConfig({ sql: e.target.value })}
												/>
											</label>
											<small>服务端编排编译器将通过 JSqlParser 严格校验只读语句，禁止分号与写操作。</small>
										</div>
									) : node.kind === "SCRIPT" ? (
										<div className="space-y-2">
											<label>
												脚本资产标识（scriptId）
												<input
													value={typeof node.config.scriptId === "string" ? node.config.scriptId : ""}
													placeholder="脚本 UUID 或引用标识"
													onChange={(e) => patchNodeConfig({ scriptId: e.target.value.trim() })}
												/>
											</label>
											<label>
												脚本语言（scriptType）
												<select
													value={typeof node.config.scriptType === "string" ? node.config.scriptType : "PYTHON"}
													onChange={(e) => patchNodeConfig({ scriptType: e.target.value })}
												>
													<option value="PYTHON">PYTHON</option>
													<option value="SHELL">SHELL</option>
													<option value="SQL">SQL</option>
													<option value="SPARK">SPARK</option>
												</select>
											</label>
											<label>
												脚本版本号（versionNo）
												<input
													type="number"
													min={1}
													max={100000}
													value={typeof node.config.versionNo === "number" ? node.config.versionNo : 1}
													onChange={(e) => {
														const parsed = Number(e.target.value);
														if (Number.isFinite(parsed) && parsed >= 1) {
															patchNodeConfig({ versionNo: Math.trunc(parsed) });
														}
													}}
												/>
											</label>
											<label>
												超时秒数（timeoutSeconds，可选 1–300）
												<input
													type="number"
													min={1}
													max={300}
													value={typeof node.config.timeoutSeconds === "number" ? node.config.timeoutSeconds : ""}
													placeholder="默认 60"
													onChange={(e) => {
														const raw = e.target.value.trim();
														if (!raw) {
															patchNodeConfig({ timeoutSeconds: undefined });
															return;
														}
														const parsed = Number(raw);
														if (Number.isFinite(parsed) && parsed >= 1) {
															patchNodeConfig({ timeoutSeconds: Math.min(300, Math.trunc(parsed)) });
														}
													}}
												/>
											</label>
											<small>采用 State-Pull 引用方式委托脚本工作室隔离沙箱执行，不在画布配置内嵌业务脚本正文。</small>
										</div>
									) : node.kind === "BULK_LOAD" ? (
										<div className="space-y-2">
											<label>
												已准入的接入任务编号
												<input
													value={
														typeof node.config.ingestionTaskId === "string" ||
														typeof node.config.ingestionTaskId === "number"
															? String(node.config.ingestionTaskId)
															: ""
													}
													inputMode="numeric"
													placeholder="例如 17"
													onChange={(e) => patchNodeConfig({ ingestionTaskId: e.target.value.trim() })}
												/>
											</label>
											<label>
												目标 Schema（targetSchema）
												<input
													value={typeof node.config.targetSchema === "string" ? node.config.targetSchema : ""}
													placeholder="例如 ods"
													onChange={(e) => patchNodeConfig({ targetSchema: e.target.value.trim() })}
												/>
											</label>
											<label>
												目标表名（targetTable）
												<input
													value={typeof node.config.targetTable === "string" ? node.config.targetTable : ""}
													placeholder="例如 ods_orders_raw"
													onChange={(e) => patchNodeConfig({ targetTable: e.target.value.trim() })}
												/>
											</label>
											<label>
												加载模式（loadMode）
												<select
													value={typeof node.config.loadMode === "string" ? node.config.loadMode : "INCREMENTAL"}
													onChange={(e) => patchNodeConfig({ loadMode: e.target.value })}
												>
													<option value="INCREMENTAL">INCREMENTAL（增量）</option>
													<option value="FULL">FULL（全量）</option>
													<option value="APPEND" disabled>APPEND（追加，暂不可执行）</option>
													<option value="OVERWRITE" disabled>OVERWRITE（覆盖，暂不可执行）</option>
													<option value="UPSERT" disabled>UPSERT（更新插入，暂不可执行）</option>
												</select>
											</label>
											<small>目标表和加载模式须与已准入任务一致。提交后可在接入任务执行记录中查看结果。</small>
										</div>
									) : (
										<>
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
											{node.kind === "TARGET" && (multiStage || hasBranchSplit) ? (
												<div className="mt-2 space-y-2 rounded border border-slate-200 p-2">
													<strong>多目标编排产出配置（可选）</strong>
													<label>
														目标 Schema（targetSchema）
														<input
															value={typeof node.config.targetSchema === "string" ? node.config.targetSchema : ""}
															placeholder="例如 dwd"
															onChange={(e) => {
																const v = e.target.value.trim();
																patchNodeConfig({ targetSchema: v || undefined });
															}}
														/>
													</label>
													<label>
														目标表名（targetTable）
														<input
															value={typeof node.config.targetTable === "string" ? node.config.targetTable : ""}
															placeholder="例如 dwd_target_branch"
															onChange={(e) => {
																const v = e.target.value.trim();
																patchNodeConfig({ targetTable: v || undefined });
															}}
														/>
													</label>
													<label>
														条件分支标识（branchKey，留空按连接顺序匹配）
														<input
															value={typeof node.config.branchKey === "string" ? node.config.branchKey : ""}
															placeholder="例如 high_value 或 ELSE"
															onChange={(e) => {
																const v = e.target.value.trim();
																patchNodeConfig({ branchKey: v || undefined });
															}}
														/>
													</label>
												</div>
											) : null}
										</>
									)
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
