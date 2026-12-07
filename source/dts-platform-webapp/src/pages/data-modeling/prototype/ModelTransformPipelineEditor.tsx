import { type ReactNode, useEffect, useRef, useState } from "react";
import { type IngestionTaskDTO, ingestionTaskAPI } from "@/api/ingestion";
import type { ModelInputFieldSource } from "@/api/modelInputInspectionApi";
import { listScripts, listScriptVersions, type ScriptAsset, type ScriptVersion } from "@/api/script-studio";
import { ModelNodePreviewPanel } from "./ModelNodePreviewPanel";
import { ModelTransformPipelineNodeFields } from "./ModelTransformPipelineNodeFields";
import { ModelTransformOrchestrationPlan, ModelTransformOrchestrationRunResult } from "./ModelTransformOrchestrationResults";
import { Button } from "./PrototypePrimitives";
import {
	compilePipelineOrchestration,
	extractBulkLoadTaskDefaults,
	inspectPipeline,
	isAdmittedBulkLoadTask,
	isMultiStageOrchestration,
	movePipelineStep,
	PIPELINE_KINDS,
	type PipelineInspection,
	type PipelineNode,
	type PipelineOrchestrationCompileResult,
	pipelineFields,
	pipelineIssue,
	type TransformPipeline,
} from "./services/modelTransformPipeline";
import type { ModelSpecDraft, ModelWorkbenchContext } from "./services/modelWorkbenchService";
import { useModelTransformOrchestrationRun } from "./useModelTransformOrchestrationRun";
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
	const [confirmingExit, setConfirmingExit] = useState(false);
	const [scriptCatalog, setScriptCatalog] = useState<{
		state: "idle" | "loading" | "loaded" | "error";
		items: ScriptAsset[];
		error?: string;
	}>({ state: "idle", items: [] });
	const [scriptVersionsById, setScriptVersionsById] = useState<Record<string, ScriptVersion[]>>({});
	const [bulkTaskCatalog, setBulkTaskCatalog] = useState<{
		state: "idle" | "loading" | "loaded" | "error";
		items: IngestionTaskDTO[];
		error?: string;
	}>({ state: "idle", items: [] });
	const { run, start: startRun, resume, busy: orchestrationBusy } = useModelTransformOrchestrationRun(draft.base?.id);
	const request = useRef(0);
	const orchRequest = useRef(0);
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
	const activeNodeKind = node?.kind;
	const activeScriptId =
		node?.kind === "SCRIPT" && typeof node.config.scriptId === "string" ? node.config.scriptId.trim() : "";

	const loadScriptCatalog = async () => {
		setScriptCatalog((prev) => ({ ...prev, state: "loading", error: undefined }));
		try {
			const items = await listScripts();
			setScriptCatalog({ state: "loaded", items: Array.isArray(items) ? items : [] });
		} catch (error) {
			setScriptCatalog((prev) => ({
				state: "error",
				items: prev.items,
				error: error instanceof Error ? error.message : "暂无法读取脚本资产列表，可手动填写脚本 UUID",
			}));
		}
	};

	const loadScriptVersionsFor = async (scriptId: string) => {
		try {
			const versions = await listScriptVersions(scriptId);
			if (Array.isArray(versions)) {
				setScriptVersionsById((prev) => ({ ...prev, [scriptId]: versions }));
			}
		} catch {
			// Fallback to manual version input when script versions cannot be listed.
		}
	};

	const loadBulkTaskCatalog = async () => {
		setBulkTaskCatalog((prev) => ({ ...prev, state: "loading", error: undefined }));
		try {
			const page = await ingestionTaskAPI.getTasks({ status: "active", page: 0, size: 200 });
			setBulkTaskCatalog({ state: "loaded", items: Array.isArray(page?.content) ? page.content : [] });
		} catch (error) {
			setBulkTaskCatalog((prev) => ({
				state: "error",
				items: prev.items,
				error: error instanceof Error ? error.message : "暂无法读取已准入接入任务，可手动填写任务编号",
			}));
		}
	};

	useEffect(() => {
		if (!editable || activeNodeKind !== "SCRIPT") return;
		if (scriptCatalog.state === "idle") {
			void loadScriptCatalog();
		}
	}, [editable, activeNodeKind, scriptCatalog.state]);

	useEffect(() => {
		if (!editable || activeNodeKind !== "SCRIPT") return;
		if (
			/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(activeScriptId) &&
			!scriptVersionsById[activeScriptId]
		) {
			void loadScriptVersionsFor(activeScriptId);
		}
	}, [editable, activeNodeKind, activeScriptId, scriptVersionsById]);

	useEffect(() => {
		if (!editable || activeNodeKind !== "BULK_LOAD") return;
		if (bulkTaskCatalog.state === "idle") {
			void loadBulkTaskCatalog();
		}
	}, [editable, activeNodeKind, bulkTaskCatalog.state]);

	const selectableScripts = scriptCatalog.items.filter(
		(s) => s.enabled !== false && s.status !== "DISABLED" && s.scriptType !== "SPARK",
	);
	const admittedBulkTasks = bulkTaskCatalog.items.filter(isAdmittedBulkLoadTask);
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
			case "SCRIPT": {
				const defaultScript = selectableScripts[0];
				config = {
					scriptId: defaultScript?.id || "",
					versionNo: defaultScript?.latestVersionNo || 1,
					scriptType: defaultScript?.scriptType || "PYTHON",
					timeoutSeconds: 60,
				};
				break;
			}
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
		const shouldRewirePrimaryOutput = !["SOURCE", "QUERY", "BULK_LOAD", "SCRIPT", "TARGET"].includes(kind);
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
	const runOrchestration = (dryRun: boolean) => {
		if (draft.base && !orchestrationBusy) void startRun(draft.base, pipeline, key, dryRun);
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
	const execFresh =
		run?.key === key ||
		(run?.phase === "result" && !run.value.execution.dryRun) ||
		(run?.phase === "submitting" && !run.dryRun);
	const multiStage = isMultiStageOrchestration(pipeline);
	const sourceFreeOrchestration =
		draft.implementationInputMode === "GENERATED" && draft.generationStrategyType === "PIPELINE_ORCHESTRATION";
	const hasBranchSplit = pipeline.nodes.some((n) => n.kind === "SPLIT" && n.config.mode === "BRANCH_SPLIT");
	const canRestore =
		!sourceFreeOrchestration &&
		pipeline.version === 1 &&
		pipeline.nodes.length === 2 &&
		pipeline.nodes.some((n) => n.kind === "BASELINE") &&
		pipeline.nodes.find((n) => n.kind === "TARGET")?.inputs[0] ===
			pipeline.nodes.find((n) => n.kind === "BASELINE")?.id;
	const availableStepKinds = PIPELINE_KINDS.filter(
		(k) => k !== "BASELINE" && (k !== "SOURCE" || (!sourceFreeOrchestration && inputCount > 0)),
	);
	const inspectDisabledReason = !editable
		? "当前版本或执行目标不支持编辑步骤"
		: multiStage
			? "包含独立查询、脚本节点、批量加载或多目标时，请使用「编排编译预览」检查"
			: inputCount < 1
				? "无固定输入源时，请使用「编排编译预览」检查"
				: !schemaSaved
					? "请先保存模型字段设计后再使用服务端步骤检查"
					: issue || undefined;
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
		<section className="dmx-pipeline dmx-workbench-editor__wide-field" data-processing-section="pipeline">
			<header className="dmx-pipeline__toolbar">
				<div className="dmx-pipeline__title">
					<strong>多步骤加工</strong>
					<span className="dmx-pipeline__badge">
						{sourceFreeOrchestration ? "无绑定源独立编排" : multiStage ? "多阶段编排" : "单模型多步骤"}
					</span>
				</div>
				<div className="dmx-pipeline__actions">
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
						title={inspectDisabledReason}
						onClick={() => void inspect()}
					>
						检查步骤与字段
					</Button>
					<Button
						disabled={!editable || !draft.base || (orchestrationFresh && orchestration?.state === "loading")}
						title={!draft.base ? "请先保存模型草稿后再使用编排编译预览" : undefined}
						onClick={() => void compileOrchestration()}
					>
						编排编译预览
					</Button>
					<label className="dmx-pipeline__dry-run">
						<input
							type="checkbox"
							checked={orchestrateDryRun}
							disabled={!editable || !draft.base || orchestrationBusy}
							onChange={(e) => {
								const nextDryRun = e.target.checked;
								setOrchestrateDryRun(nextDryRun);
								if (nextDryRun) setConfirmingLiveExec(false);
							}}
						/>
						<span>预演模式（Dry-Run）</span>
					</label>
					<Button
						disabled={!editable || !draft.base || orchestrationBusy}
						title={!draft.base ? "请先保存模型草稿后再执行编排" : undefined}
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
					<Button
						disabled={!editable && !canRestore}
						onClick={() => {
							if (canRestore) {
								setConfirmingExit(false);
								onRestore();
							} else {
								setConfirmingExit(true);
							}
						}}
					>
						{sourceFreeOrchestration ? "退出多步骤编排" : "返回基础配置"}
					</Button>
				</div>
			</header>
			<p className="dmx-pipeline__intro">
				{sourceFreeOrchestration
					? "当前以「按模型生成 · 多步骤独立编排」模式运行，无需预绑定输入源表；可通过独立查询（QUERY）、批量加载（BULK_LOAD）或脚本节点（SCRIPT）作为起始步骤，完成后点击右上角「提交加工配置」或使用「编排编译预览」验证阶段计划。"
					: "步骤连接决定计算顺序，内部步骤生成同一模型中的查询，不逐步创建物理表；包含独立查询、脚本节点、批量加载或多输出目标时可通过“编排编译预览”查看多阶段编排计划。"}
			</p>
			<small className="dmx-pipeline__hint">
				此处编辑加工草稿；保存设计不代表加工检查、部署或数据计算完成。可执行版本会沿字段及过滤、关联、排序等依赖核对输出密级。
			</small>
			{sourceLoading ? <output className="dmx-pipeline__notice">正在读取固定来源的字段元数据…</output> : null}
			{sourceError ? (
				<div role="alert" className="dmx-pipeline__error">
					<span>{sourceError}</span>
					<Button onClick={onRefreshSources}>重试读取来源字段</Button>
				</div>
			) : null}
			{!editable ? (
				<p role="alert" className="dmx-pipeline__error">
					当前版本或执行目标尚不支持编辑这些步骤，原配置已保留。
				</p>
			) : null}
			{issue ? (
				<p role="alert" className="dmx-pipeline__error">
					{issue}
				</p>
			) : null}
			{message ? (
				<p role="alert" className="dmx-pipeline__error">
					{message}
				</p>
			) : null}
			{check && !fresh ? (
				<output className="dmx-pipeline__notice">配置、选中步骤或模型版本已变化，需重新检查；旧检查不代表当前配置有效。</output>
			) : null}
			{fresh && check?.state === "loading" ? (
				<output className="dmx-pipeline__notice">正在检查配置，不读取业务数据…</output>
			) : null}
			{fresh && check?.state === "error" ? (
				<p role="alert" className="dmx-pipeline__error">
					{check.error}
				</p>
			) : null}
			{fresh && check?.state === "success" ? (
				<output className="dmx-pipeline__notice">
					{check.selectedStepId ? `步骤 ${check.selectedStepId} 及必要上游的声明检查通过` : "步骤及声明字段检查通过"}
					；尚未连接数据源、生成运行结果或执行质量检测。
				</output>
			) : null}
			{orchestration && !orchestrationFresh ? (
				<output className="dmx-pipeline__notice">加工步骤已更新，请重新点击“编排编译预览”刷新多阶段计划。</output>
			) : null}
			{orchestrationFresh && orchestration?.state === "loading" ? (
				<output className="dmx-pipeline__notice">正在编译多阶段编排计划（仅静态编译，不执行）…</output>
			) : null}
			{orchestrationFresh && orchestration?.state === "error" ? (
				<p role="alert" className="dmx-pipeline__error">
					{orchestration.error}
				</p>
			) : null}
			{orchestrationFresh && orchestration?.state === "success" && orchestration.value ? (
				<ModelTransformOrchestrationPlan plan={orchestration.value.plan} />
			) : null}
			{confirmingExit ? (
				<div role="alert" className="dmx-pipeline__confirm">
					<p>
						{sourceFreeOrchestration
							? "退出多步骤独立编排将清空当前画布步骤并切回「仅创建表结构（空表）」策略。确认继续？"
							: "将清空当前多步骤加工配置并返回基础可视化配置。确认继续？"}
					</p>
					<div className="dmx-pipeline__confirm-actions">
						<Button
							danger
							onClick={() => {
								setConfirmingExit(false);
								onRestore();
							}}
						>
							确认返回基础配置
						</Button>
						<Button onClick={() => setConfirmingExit(false)}>取消</Button>
					</div>
				</div>
			) : null}
			{confirmingLiveExec && !orchestrateDryRun ? (
				<div role="alert" className="dmx-pipeline__confirm">
					<p>执行将按编排提交相关任务。上游任务完成后，系统继续处理依赖阶段。</p>
					<div className="dmx-pipeline__confirm-actions">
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
			{run && !execFresh ? (
				<output className="dmx-pipeline__notice">加工步骤已更新，请重新执行预演以检查当前配置。</output>
			) : null}
			{execFresh && run?.phase === "submitting" ? (
				<output className="dmx-pipeline__notice">
					{run.dryRun ? "正在预演执行多阶段编排…" : "正在提交多阶段编排…"}
				</output>
			) : null}
			{execFresh && run?.phase === "failed" ? (
				<p role="alert" className="dmx-pipeline__error">
					{run.message}
				</p>
			) : null}
			{execFresh && run?.phase === "result" ? (
				<ModelTransformOrchestrationRunResult
					value={run.value}
					draftChanged={run.key !== key}
					pollingError={run.pollingError}
					onResume={resume}
				/>
			) : null}
			{!schemaSaved ? (
				<small className="dmx-pipeline__hint">可以先编辑步骤；保存当前模型字段设计后再使用服务端步骤检查或编排预览。</small>
			) : null}
			{node ? (
				sourceFreeOrchestration ? (
					<div className="dmx-pipeline__inline-note">
						无绑定源独立编排不支持按源表批次取样；请点击上方「编排编译预览」检查多阶段 SQL / 脚本 / 加载计划，或勾选「预演模式（Dry-Run）」后点击「执行编排」。
					</div>
				) : (
					<ModelNodePreviewPanel draft={draft} selectedStepId={node.id} schemaSaved={schemaSaved} />
				)
			) : null}
			<div className="dmx-pipeline__layout">
				<aside className="dmx-pipeline__sidebar">
					<ol aria-label="加工步骤">
						{pipeline.nodes.map((item) => (
							<li key={item.id}>
								<button type="button" aria-pressed={node?.id === item.id} onClick={() => setSelected(item.id)}>
									<span>
										{labels[item.kind] || item.kind} · {item.id}
									</span>
									<small>{item.inputs.length ? `输入：${item.inputs.join("、")}` : "起始步骤"}</small>
								</button>
							</li>
						))}
					</ol>
					<div className="dmx-pipeline__add-box">
						<label className="dmx-pipeline__field">
							<span>添加步骤类型</span>
							<select
								value={availableStepKinds.includes(kind as (typeof availableStepKinds)[number]) ? kind : "FILTER"}
								disabled={!editable}
								onChange={(e) => setKind(e.target.value)}
							>
								{availableStepKinds.map((k) => (
									<option key={k} value={k}>
										{labels[k]}
									</option>
								))}
							</select>
						</label>
						<Button disabled={!editable || pipeline.nodes.length >= 64} onClick={add}>
							添加步骤
						</Button>
					</div>
				</aside>
				<div className="dmx-pipeline__detail">
					{node ? (
						<>
							<header className="dmx-pipeline__detail-header">
								<strong>
									{labels[node.kind] || node.kind} · {node.id}
								</strong>
								<div className="dmx-pipeline__actions">
									<Button
										disabled={
											!schemaSaved ||
											multiStage ||
											inputCount < 1 ||
											pipeline.version !== 1 ||
											!context.implementationCapabilities.settingKeys.includes("pipeline") ||
											(fresh && check?.state === "loading")
										}
										title={inspectDisabledReason}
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
										danger
										disabled={!editable || (node.kind === "TARGET" && node.id === pipeline.output)}
										onClick={remove}
									>
										删除步骤
									</Button>
								</div>
							</header>
							<fieldset className="dmx-pipeline__form" disabled={!editable}>
								{node.inputs.map((input, index) => (
									// biome-ignore lint/suspicious/noArrayIndexKey: JOIN sides and ordered UNION input slots use positional identity; values are controlled.
									<label className="dmx-pipeline__field" key={index}>
										<span>输入 {index + 1}</span>
										<div className="dmx-pipeline__field-row">
											<select
												aria-label={`输入${index + 1}`}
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
												<Button
													danger
													onClick={() => change({ ...node, inputs: node.inputs.filter((_, i) => i !== index) })}
												>
													移除此输入
												</Button>
											) : null}
										</div>
									</label>
								))}
								{node.kind === "UNION" || ["QUERY", "SCRIPT", "BULK_LOAD"].includes(node.kind) ? (
									<div className="dmx-pipeline__rows-footer">
										<Button
											disabled={node.inputs.length >= 8}
											onClick={() => change({ ...node, inputs: [...node.inputs, ""] })}
										>
											{node.kind === "UNION" ? "增加合并输入" : "增加上游依赖"}
										</Button>
									</div>
								) : null}
								{editable ? (
									node.kind === "QUERY" ? (
										(() => {
											const declaredFields = Array.isArray(node.config.fields)
												? (node.config.fields as Array<{ name?: string; dataType?: string }>)
												: [];
											const updateQueryFields = (nextRows: Array<{ name: string; dataType: string }>) =>
												patchNodeConfig({ fields: nextRows.length ? nextRows : undefined });
											return (
												<div className="dmx-pipeline__section">
													<label className="dmx-pipeline__field">
														<span>只读查询语句（SELECT / WITH，禁止 DDL/DML 与分号）</span>
														<textarea
															rows={5}
															value={typeof node.config.sql === "string" ? node.config.sql : ""}
															placeholder="SELECT id, amount FROM ods.orders WHERE amount > 0"
															onChange={(e) => patchNodeConfig({ sql: e.target.value })}
														/>
													</label>
													<div className="dmx-pipeline__section-card">
														<div className="dmx-pipeline__rows-header">
															<strong>查询输出字段声明（可选）</strong>
															<div className="dmx-pipeline__actions">
																<Button
																	disabled={!draft.fields.some((f) => f.name.trim())}
																	onClick={() =>
																		updateQueryFields(
																			draft.fields
																				.filter((f) => f.name.trim())
																				.map((f) => ({
																					name: f.name.trim(),
																					dataType: f.dataType.trim() || "STRING",
																				})),
																		)
																	}
																>
																	按模型字段填充
																</Button>
																<Button
																	disabled={declaredFields.length >= 200}
																	onClick={() =>
																		updateQueryFields([
																			...declaredFields.map((r) => ({
																				name: String(r.name || ""),
																				dataType: String(r.dataType || "STRING"),
																			})),
																			{ name: "", dataType: "STRING" },
																		])
																	}
																>
																	添加输出字段
																</Button>
															</div>
														</div>
														{declaredFields.length > 0 ? (
															<div className="dmx-visual-transform__table-wrap">
																<table className="dmx-visual-transform__table">
																	<thead>
																		<tr>
																			<th>字段名</th>
																			<th>声明类型</th>
																			<th>操作</th>
																		</tr>
																	</thead>
																	<tbody>
																		{declaredFields.map((row, idx) => (
																			// biome-ignore lint/suspicious/noArrayIndexKey: declared query output column order is positional.
																			<tr key={idx}>
																				<td>
																					<input
																						aria-label={`查询输出字段 ${idx + 1} 名称`}
																						value={typeof row.name === "string" ? row.name : ""}
																						placeholder="如 id"
																						onChange={(e) =>
																							updateQueryFields(
																								declaredFields.map((item, i) => ({
																									name: i === idx ? e.target.value : String(item.name || ""),
																									dataType: String(item.dataType || "STRING"),
																								})),
																							)
																						}
																					/>
																				</td>
																				<td>
																					<input
																						aria-label={`查询输出字段 ${idx + 1} 类型`}
																						value={typeof row.dataType === "string" ? row.dataType : "STRING"}
																						placeholder="STRING"
																						onChange={(e) =>
																							updateQueryFields(
																								declaredFields.map((item, i) => ({
																									name: String(item.name || ""),
																									dataType:
																										i === idx ? e.target.value : String(item.dataType || "STRING"),
																								})),
																							)
																						}
																					/>
																				</td>
																				<td>
																					<Button
																						danger
																						onClick={() =>
																							updateQueryFields(
																								declaredFields
																									.filter((_, i) => i !== idx)
																									.map((item) => ({
																										name: String(item.name || ""),
																										dataType: String(item.dataType || "STRING"),
																									})),
																							)
																						}
																					>
																						删除行
																					</Button>
																				</td>
																			</tr>
																		))}
																	</tbody>
																</table>
															</div>
														) : (
															<small>
																未声明输出字段时将直接透传查询结果列；声明后可供下游过滤、映射、去重与输出节点快速勾选字段。
															</small>
														)}
													</div>
													<small>服务端编排编译器将通过 JSqlParser 严格校验只读语句，禁止分号与写操作。</small>
												</div>
											);
										})()
									) : node.kind === "SCRIPT" ? (
										(() => {
											const currentScriptType =
												typeof node.config.scriptType === "string" ? node.config.scriptType : "PYTHON";
											const selectedAsset = scriptCatalog.items.find((s) => s.id === activeScriptId);
											const hasSparkReference =
												currentScriptType === "SPARK" || selectedAsset?.scriptType === "SPARK";
											const versions = scriptVersionsById[activeScriptId] || [];
											return (
												<div className="dmx-pipeline__section">
													<div className="dmx-pipeline__rows-header">
														<strong>脚本资产引用（State-Pull）</strong>
														<Button
															disabled={scriptCatalog.state === "loading"}
															onClick={() => void loadScriptCatalog()}
														>
															{scriptCatalog.state === "loading" ? "刷新脚本中…" : "刷新脚本列表"}
														</Button>
													</div>
													{scriptCatalog.error ? (
														<p role="alert" className="dmx-pipeline__error">
															{scriptCatalog.error}
														</p>
													) : null}
													{hasSparkReference ? (
														<p role="alert" className="dmx-pipeline__error">
															当前节点引用了不可用的 SPARK 引擎，请切换为 SQL / PYTHON / SHELL 脚本。
														</p>
													) : null}
													<label className="dmx-pipeline__field">
														<span>选择脚本资产（State-Pull）</span>
														<select
															aria-label="选择脚本资产"
															value={activeScriptId}
															onChange={(e) => {
																const nextId = e.target.value;
																const matched = selectableScripts.find((s) => s.id === nextId);
																if (matched) {
																	patchNodeConfig({
																		scriptId: matched.id,
																		scriptType: matched.scriptType,
																		versionNo: matched.latestVersionNo || 1,
																	});
																} else {
																	patchNodeConfig({ scriptId: nextId });
																}
															}}
														>
															<option value="">请选择脚本资产</option>
															{activeScriptId && !selectableScripts.some((s) => s.id === activeScriptId) ? (
																<option value={activeScriptId}>{activeScriptId}（当前引用）</option>
															) : null}
															{selectableScripts.map((s) => (
																<option key={s.id} value={s.id}>
																	{s.name} ({s.scriptType} · v{s.latestVersionNo || 1})
																</option>
															))}
														</select>
													</label>
													<label className="dmx-pipeline__field">
														<span>脚本资产标识（scriptId）</span>
														<input
															value={typeof node.config.scriptId === "string" ? node.config.scriptId : ""}
															placeholder="请输入或从上方选择脚本 UUID"
															onChange={(e) => patchNodeConfig({ scriptId: e.target.value.trim() })}
														/>
													</label>
													<label className="dmx-pipeline__field">
														<span>脚本语言（scriptType）</span>
														<select
															aria-label="脚本语言"
															value={currentScriptType === "SPARK" ? "" : currentScriptType}
															onChange={(e) => patchNodeConfig({ scriptType: e.target.value })}
														>
															{currentScriptType === "SPARK" ? (
																<option value="" disabled>
																	SPARK（已停用，请重新选择）
																</option>
															) : null}
															<option value="PYTHON">PYTHON</option>
															<option value="SHELL">SHELL</option>
															<option value="SQL">SQL</option>
														</select>
													</label>
													{versions.length > 0 ? (
														<label className="dmx-pipeline__field">
															<span>选择脚本版本</span>
															<select
																aria-label="选择脚本版本"
																value={typeof node.config.versionNo === "number" ? node.config.versionNo : 1}
																onChange={(e) => {
																	const parsed = Number(e.target.value);
																	if (Number.isFinite(parsed) && parsed >= 1) {
																		patchNodeConfig({ versionNo: Math.trunc(parsed) });
																	}
																}}
															>
																{versions.map((v) => (
																	<option key={v.id} value={v.versionNo}>
																		v{v.versionNo}（{v.status}）
																	</option>
																))}
															</select>
														</label>
													) : null}
													<label className="dmx-pipeline__field">
														<span>脚本版本号（versionNo）</span>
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
													<label className="dmx-pipeline__field">
														<span>超时秒数（timeoutSeconds，可选 1–300）</span>
														<input
															type="number"
															min={1}
															max={300}
															value={
																typeof node.config.timeoutSeconds === "number"
																	? node.config.timeoutSeconds
																	: ""
															}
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
													<small>
														采用 State-Pull 引用方式委托脚本工作室隔离沙箱执行，不在画布配置内嵌业务脚本正文；支持声明上游依赖并在前置阶段完成后顺序执行，通过数仓物理表与上下游交接，下游请通过独立查询（QUERY）节点读取目标表。
													</small>
												</div>
											);
										})()
									) : node.kind === "BULK_LOAD" ? (
										(() => {
											const currentTaskId =
												typeof node.config.ingestionTaskId === "string" ||
												typeof node.config.ingestionTaskId === "number"
													? String(node.config.ingestionTaskId).trim()
													: "";
											const selectedTask = admittedBulkTasks.find((t) => String(t.id) === currentTaskId);
											const selectedDefaults = selectedTask ? extractBulkLoadTaskDefaults(selectedTask) : null;
											return (
												<div className="dmx-pipeline__section">
													<div className="dmx-pipeline__rows-header">
														<strong>已准入接入任务引用（State-Pull）</strong>
														<Button
															disabled={bulkTaskCatalog.state === "loading"}
															onClick={() => void loadBulkTaskCatalog()}
														>
															{bulkTaskCatalog.state === "loading" ? "刷新任务中…" : "刷新接入任务"}
														</Button>
													</div>
													{bulkTaskCatalog.error ? (
														<p role="alert" className="dmx-pipeline__error">
															{bulkTaskCatalog.error}
														</p>
													) : null}
													<label className="dmx-pipeline__field">
														<span>选择已准入接入任务（State-Pull）</span>
														<select
															aria-label="选择已准入接入任务"
															value={currentTaskId}
															onChange={(e) => {
																const nextId = e.target.value;
																const matched = admittedBulkTasks.find((t) => String(t.id) === nextId);
																if (matched) {
																	const defaults = extractBulkLoadTaskDefaults(matched);
																	patchNodeConfig({
																		ingestionTaskId: String(matched.id),
																		...(defaults.targetSchema
																			? { targetSchema: defaults.targetSchema }
																			: {}),
																		...(defaults.targetTable
																			? { targetTable: defaults.targetTable }
																			: {}),
																		...(defaults.loadMode ? { loadMode: defaults.loadMode } : {}),
																	});
																} else {
																	patchNodeConfig({ ingestionTaskId: nextId });
																}
															}}
														>
															<option value="">请选择已准入的接入任务</option>
															{currentTaskId && !admittedBulkTasks.some((t) => String(t.id) === currentTaskId) ? (
																<option value={currentTaskId}>任务 #{currentTaskId}（当前引用）</option>
															) : null}
															{admittedBulkTasks.map((t) => {
																const defaults = extractBulkLoadTaskDefaults(t);
																return (
																	<option key={String(t.id)} value={String(t.id)}>
																		{t.name} (#{t.id} · {defaults.sourceBadge}
																		{defaults.targetTable
																			? ` → ${defaults.targetSchema}.${defaults.targetTable}`
																			: ""}
																		)
																	</option>
																);
															})}
														</select>
													</label>
													{selectedDefaults ? (
														<div className="dmx-pipeline__inline-note">
															来源库标识：<span>{selectedDefaults.sourceBadge}</span>
														</div>
													) : null}
													<label className="dmx-pipeline__field">
														<span>已准入的接入任务编号</span>
														<input
															value={currentTaskId}
															inputMode="numeric"
															placeholder="例如 17"
															onChange={(e) => patchNodeConfig({ ingestionTaskId: e.target.value.trim() })}
														/>
													</label>
													<label className="dmx-pipeline__field">
														<span>目标 Schema（targetSchema）</span>
														<input
															value={typeof node.config.targetSchema === "string" ? node.config.targetSchema : ""}
															placeholder="例如 ods"
															onChange={(e) => patchNodeConfig({ targetSchema: e.target.value.trim() })}
														/>
													</label>
													<label className="dmx-pipeline__field">
														<span>目标表名（targetTable）</span>
														<input
															value={typeof node.config.targetTable === "string" ? node.config.targetTable : ""}
															placeholder="例如 ods_orders_raw"
															onChange={(e) => patchNodeConfig({ targetTable: e.target.value.trim() })}
														/>
													</label>
													<label className="dmx-pipeline__field">
														<span>加载模式（loadMode）</span>
														<select
															value={
																typeof node.config.loadMode === "string" ? node.config.loadMode : "INCREMENTAL"
															}
															onChange={(e) => patchNodeConfig({ loadMode: e.target.value })}
														>
															<option value="INCREMENTAL">INCREMENTAL（增量）</option>
															<option value="FULL">FULL（全量）</option>
															<option value="APPEND" disabled>
																APPEND（追加，暂不可执行）
															</option>
															<option value="OVERWRITE" disabled>
																OVERWRITE（覆盖，暂不可执行）
															</option>
															<option value="UPSERT" disabled>
																UPSERT（更新插入，暂不可执行）
															</option>
														</select>
													</label>
													<small>
														按 ELT 口径先通过已准入接入任务将数据汇入受管数仓 ODS，再通过独立查询或 SQL 节点跨库融合。提交后可在接入任务执行记录中查看结果。
													</small>
												</div>
											);
										})()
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
												<div className="dmx-pipeline__section-card">
													<strong>多目标编排产出配置（可选）</strong>
													<label className="dmx-pipeline__field">
														<span>目标 Schema（targetSchema）</span>
														<input
															value={typeof node.config.targetSchema === "string" ? node.config.targetSchema : ""}
															placeholder="例如 dwd"
															onChange={(e) => {
																const v = e.target.value.trim();
																patchNodeConfig({ targetSchema: v || undefined });
															}}
														/>
													</label>
													<label className="dmx-pipeline__field">
														<span>目标表名（targetTable）</span>
														<input
															value={typeof node.config.targetTable === "string" ? node.config.targetTable : ""}
															placeholder="例如 dwd_target_branch"
															onChange={(e) => {
																const v = e.target.value.trim();
																patchNodeConfig({ targetTable: v || undefined });
															}}
														/>
													</label>
													<label className="dmx-pipeline__field">
														<span>条件分支标识（branchKey，留空按连接顺序匹配）</span>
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
							<details open className="dmx-pipeline__schema">
								<summary>本步骤字段（{inspected ? "服务端声明检查" : "配置声明，待检查"}）</summary>
								{(inspected?.fields || fields).length > 0 ? (
									<ul className="dmx-pipeline__field-list">
										{(inspected?.fields || fields).map((f, i) => (
											<li key={`${f.name}:${i}`}>
												{f.name || "未命名"} · {f.dataType}
											</li>
										))}
									</ul>
								) : (
									<small>当前步骤尚未声明输出字段。</small>
								)}
								<small>这不是数据样本或实际扫描结果。</small>
							</details>
						</>
					) : (
						<p className="dmx-pipeline__inline-note">尚未选择加工步骤。</p>
					)}
				</div>
			</div>
		</section>
	);
}
