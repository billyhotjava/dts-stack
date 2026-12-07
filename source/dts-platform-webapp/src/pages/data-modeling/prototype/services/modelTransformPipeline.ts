import api from "@/api/apiClient";
import type { IngestionTaskDTO } from "@/api/ingestion";
import {
	deduplicationFromSettings,
	draftProcessingSettings,
	modelTransformationSettings,
} from "./modelTransformationSettings";
import type { ModelSpecDraft } from "./modelWorkbenchService";

export const PIPELINE_KINDS = [
	"SOURCE",
	"BASELINE",
	"MAP",
	"FILTER",
	"DEDUP",
	"JOIN",
	"AGGREGATE",
	"UNION",
	"WINDOW",
	"SORT",
	"SPLIT",
	"QUERY",
	"SCRIPT",
	"BULK_LOAD",
	"TARGET",
] as const;
export type PipelineNode = { id: string; kind: string; inputs: string[]; config: Record<string, unknown> };
export type TransformPipeline = { version: number; output: string; outputs?: string[]; nodes: PipelineNode[] };
export type PipelineRow = Record<string, unknown>;
export type PipelineField = { name: string; dataType: string };
export type OrchestrationScriptRef = {
	scriptId: string;
	versionNo: number;
	scriptType: string;
	upstreamNodeIds: string[];
	timeoutSeconds?: number | null;
};
export type OrchestrationBulkLoadRef = {
	ingestionTaskId: string;
	targetSchema: string;
	targetTable: string;
	loadMode: string;
};
export type OrchestrationTargetArtifact = {
	targetNodeId: string;
	targetName: string;
	branchKey?: string | null;
	fields: string[];
	sql: string;
};
export type OrchestrationStage = {
	stageId: string;
	stageKind: "SQL_MODEL" | "SCRIPT_REF" | "BULK_LOAD_REF";
	upstreamStageIds: string[];
	sql?: string | null;
	outputFields: string[];
	scriptRef?: OrchestrationScriptRef | null;
	bulkLoadRef?: OrchestrationBulkLoadRef | null;
	branchKey?: string | null;
};
export type OrchestrationPlan = {
	schemaVersion: number;
	sharedStagingCtes: string[];
	targetArtifacts: OrchestrationTargetArtifact[];
	stages: OrchestrationStage[];
};
export type PipelineOrchestrationCompileResult = {
	modelSpecId: string;
	modelRevision: number;
	modelChecksum: string;
	plan: OrchestrationPlan;
	executionStatus: "NOT_EXECUTED";
};
export type OrchestrationScriptStageExecution = {
	scriptId: string;
	versionNo: number;
	scriptType: string;
	timeoutSeconds?: number | null;
	runId?: string | null;
	executionId?: string | null;
	runStatus?: string | null;
	isolationMode?: string | null;
	exitCode?: number | null;
};
export type OrchestrationBulkLoadStagePlan = {
	ingestionTaskId: string;
	targetSchema: string;
	targetTable: string;
	loadMode: string;
	qualifiedTarget: string;
	targetValid: boolean;
	runId?: number | null;
	runStatus?: string | null;
};
export type OrchestrationTargetWrite = {
	datasetId: string;
	rowsWritten: number;
};
export type OrchestrationStageExecutionResult = {
	stageId: string;
	stageKind: "SQL_MODEL" | "SCRIPT_REF" | "BULK_LOAD_REF";
	upstreamStageIds: string[];
	status: string;
	summary?: string | null;
	sql?: string | null;
	outputFields: string[];
	branchKey?: string | null;
	previewRowCount?: number | null;
	previewRows?: Array<Record<string, unknown>>;
	scriptExecution?: OrchestrationScriptStageExecution | null;
	bulkLoadPlan?: OrchestrationBulkLoadStagePlan | null;
	errorMessage?: string | null;
	targetWrites?: OrchestrationTargetWrite[];
};
export type OrchestrationExecutionResult = {
	schemaVersion: number;
	dryRun: boolean;
	runId?: string | null;
	overallStatus: string;
	plan: OrchestrationPlan;
	stages: OrchestrationStageExecutionResult[];
};
export type PipelineOrchestrationExecuteResult = {
	modelSpecId: string;
	modelRevision: number;
	modelChecksum: string;
	execution: OrchestrationExecutionResult;
};
export type ExecutePipelineOrchestrationOptions = {
	dryRun?: boolean;
	maxPreviewRows?: number;
	modelRevision?: number;
	modelChecksum?: string;
};
export type PipelineInspection = {
	modelSpecId: string;
	modelRevision: number;
	modelChecksum: string;
	executionStatus: "NOT_EXECUTED";
	inspectedStepId?: string;
	inspection: {
		schemaVersion: number;
		output: string;
		schemaOrigin: "DECLARED";
		maxNodes: number;
		maxFields: number;
		nodes: Array<{ id: string; kind: string; inputs: string[]; fields: PipelineField[] }>;
	};
};
const object = (value: unknown): value is Record<string, unknown> =>
	Boolean(value) && typeof value === "object" && !Array.isArray(value);
export const pipelineRows = (node: PipelineNode, key: string): PipelineRow[] =>
	Array.isArray(node.config[key]) ? (node.config[key] as PipelineRow[]) : [];
export const pipelineStrings = (node: PipelineNode, key: string): string[] =>
	Array.isArray(node.config[key]) ? (node.config[key] as string[]) : [];
export function pipelineFromSettings(settings?: Record<string, unknown>): TransformPipeline | null {
	const raw = settings?.pipeline;
	if (raw == null) return null;
	if (
		!object(raw) ||
		typeof raw.version !== "number" ||
		typeof raw.output !== "string" ||
		(raw.outputs !== undefined && (!Array.isArray(raw.outputs) || raw.outputs.some((v) => typeof v !== "string"))) ||
		!Array.isArray(raw.nodes) ||
		raw.nodes.length > 64 ||
		raw.nodes.some(
			(n) =>
				!object(n) ||
				typeof n.id !== "string" ||
				typeof n.kind !== "string" ||
				!Array.isArray(n.inputs) ||
				n.inputs.some((v) => typeof v !== "string") ||
				!object(n.config),
		)
	)
		throw new Error("已保存的加工步骤格式无效，请保留原配置并核对版本");
	return JSON.parse(JSON.stringify(raw)) as TransformPipeline;
}
const legacyKeys = new Set([
	"casts",
	"fieldExpressions",
	"filters",
	"joins",
	"groupBy",
	"aggregations",
	"deduplication",
	"deduplicateBy",
	"dedupBy",
]);
const flatSettings = (draft: ModelSpecDraft) =>
	Object.fromEntries(
		Object.entries(modelTransformationSettings({ ...draft, pipeline: null }, {})).filter(([key]) =>
			legacyKeys.has(key),
		),
	);
export function legacyPipeline(draft: ModelSpecDraft): TransformPipeline {
	if (!draft.fields.length || draft.fields.length > 200) throw new Error("多步骤加工需要1至200个输出字段");
	return {
		version: 1,
		output: "target",
		nodes: [
			{
				id: "baseline",
				kind: "BASELINE",
				inputs: [],
				config: {
					settings: flatSettings(draft),
					fieldMappings: draft.fieldMappings.map((row) => ({ ...row })),
					fields: draft.fields.map((field) => ({ name: field.name, dataType: field.dataType })),
				},
			},
			{
				id: "target",
				kind: "TARGET",
				inputs: ["baseline"],
				config: { fields: draft.fields.map((field) => field.name) },
			},
		],
	};
}
export function baselineDraft(draft: ModelSpecDraft, node: PipelineNode): ModelSpecDraft {
	const settings = node.config.settings as Record<string, unknown>;
	const fields = pipelineRows(node, "fields").map((row) => ({
		...(draft.fields.find((field) => field.name === row.name) || {
			name: "",
			dataType: "STRING",
			nullable: true,
			role: "ATTRIBUTE" as const,
		}),
		name: String(row.name),
		dataType: String(row.dataType),
	}));
	return {
		...draft,
		pipeline: null,
		fields,
		fieldMappings: node.config.fieldMappings as ModelSpecDraft["fieldMappings"],
		casts: (settings.casts || {}) as ModelSpecDraft["casts"],
		fieldExpressions: (settings.fieldExpressions || null) as ModelSpecDraft["fieldExpressions"],
		filters: (settings.filters || []) as ModelSpecDraft["filters"],
		deduplicateBy: (settings.deduplicateBy || settings.dedupBy || []) as string[],
		deduplication: deduplicationFromSettings(settings),
		joins: (settings.joins || []) as ModelSpecDraft["joins"],
		groupBy: (settings.groupBy || []) as string[],
		aggregations: (settings.aggregations || []) as ModelSpecDraft["aggregations"],
	};
}
export function baselineNode(node: PipelineNode, draft: ModelSpecDraft): PipelineNode {
	return {
		...node,
		config: {
			settings: draftProcessingSettings({ ...draft, pipeline: null }),
			fieldMappings: draft.fieldMappings,
			fields: draft.fields.map((field) => ({ name: field.name, dataType: field.dataType })),
		},
	};
}
export function pipelineUsesBoundInputs(pipeline: TransformPipeline): boolean {
	return pipeline.nodes.some(
		(node) =>
			node.kind === "BASELINE" ||
			(node.kind === "SOURCE" &&
				!(typeof node.config.sourceRef === "string" && node.config.sourceRef.trim().length > 0)),
	);
}

export function orchestrationStarterPipeline(draft: ModelSpecDraft): TransformPipeline {
	const validFields = draft.fields
		.map((field) => ({
			name: field.name.trim(),
			dataType: field.dataType.trim() || "STRING",
		}))
		.filter((field) => /^[A-Za-z_][A-Za-z0-9_]*$/.test(field.name));
	if (!validFields.length || validFields.length > 200) {
		throw new Error("多步骤编排需要 1 至 200 个有效输出字段，请先在「业务字段」中补充字段");
	}
	const selectLines = validFields.map((field) => `  NULL AS ${field.name}`).join(",\n");
	return {
		version: 1,
		output: "target",
		nodes: [
			{
				id: "query_1",
				kind: "QUERY",
				inputs: [],
				config: {
					sql: `SELECT\n${selectLines}`,
					fields: validFields.map((field) => ({ name: field.name, dataType: field.dataType })),
				},
			},
			{
				id: "target",
				kind: "TARGET",
				inputs: ["query_1"],
				config: {
					fields: validFields.map((field) => field.name),
				},
			},
		],
	};
}

export function activatePipeline(draft: ModelSpecDraft, pipeline: TransformPipeline): ModelSpecDraft {
	return {
		...draft,
		pipeline,
		fieldMappings: [],
		casts: {},
		fieldExpressions: null,
		filters: [],
		deduplicateBy: [],
		deduplication: null,
		joins: [],
		groupBy: [],
		aggregations: [],
	};
}
const ORCHESTRATION_TARGET_CONFIG_KEYS = ["targetSchema", "targetTable", "branchKey", "branch", "targetName"] as const;

export function isMultiStageOrchestration(pipeline: TransformPipeline): boolean {
	const targets = pipeline.nodes.filter((n) => n.kind === "TARGET");
	return (
		targets.length > 1 ||
		(Object.prototype.hasOwnProperty.call(pipeline, "outputs") && pipeline.outputs !== undefined) ||
		pipeline.nodes.some((n) => n.kind === "SCRIPT" || n.kind === "BULK_LOAD" || n.kind === "QUERY") ||
		targets.some((n) =>
			ORCHESTRATION_TARGET_CONFIG_KEYS.some(
				(key) => Object.prototype.hasOwnProperty.call(n.config, key) && n.config[key] !== undefined,
			),
		)
	);
}

const firstText = (...values: unknown[]): string => {
	for (const value of values) {
		if (typeof value === "string" && value.trim()) {
			return value.trim();
		}
	}
	return "";
};

const splitSchemaAndTable = (rawTable: string, fallbackSchema: string) => {
	const trimmed = rawTable.trim();
	const dot = trimmed.lastIndexOf(".");
	if (dot > 0 && dot < trimmed.length - 1) {
		return {
			targetSchema: trimmed.slice(0, dot).trim() || fallbackSchema,
			targetTable: trimmed.slice(dot + 1).trim(),
		};
	}
	return {
		targetSchema: fallbackSchema,
		targetTable: trimmed,
	};
};

export function isAdmittedBulkLoadTask(task: IngestionTaskDTO): boolean {
	return (
		task.id != null &&
		String(task.status || "").toLowerCase() !== "deleted" &&
		(task.revisionState === "ACTIVE" || Boolean(task.effectiveConfigChecksum))
	);
}

export type BulkLoadTaskDefaults = {
	targetSchema: string;
	targetTable: string;
	sourceBadge: string;
	loadMode?: "FULL" | "INCREMENTAL";
};

/** Aligns target ODS schema/table extraction with backend IngestionStorageApprovalService.extractTargetTables. */
export function extractBulkLoadTaskDefaults(task: IngestionTaskDTO): BulkLoadTaskDefaults {
	const sourceConfig = object(task.sourceConfig) ? task.sourceConfig : {};
	const destinationConfig = object(task.destinationConfig) ? task.destinationConfig : {};
	const syncConfig = object(task.syncConfig) ? task.syncConfig : {};
	const defaultSchema =
		firstText(
			destinationConfig.schemaName,
			destinationConfig.schema,
			destinationConfig.database,
			syncConfig.targetSchema,
		) || "ods";

	const modelTarget = object(destinationConfig.modelTarget) ? destinationConfig.modelTarget : {};
	const modelTable = firstText(modelTarget.tableName, modelTarget.table);
	const modelSchema = firstText(modelTarget.schemaName, modelTarget.schema, defaultSchema) || "ods";

	const rawMappings = Array.isArray(task.tableMapping)
		? task.tableMapping
		: Array.isArray(syncConfig.tableMapping)
			? (syncConfig.tableMapping as Array<Record<string, unknown>>)
			: [];
	const firstMapping = rawMappings.find((item) => object(item)) as Record<string, unknown> | undefined;
	const mappingTarget = firstMapping ? firstText(firstMapping.target, firstMapping.targetTable) : "";
	const mappingSchema = firstMapping
		? firstText(firstMapping.targetSchema, firstMapping.schema, defaultSchema) || "ods"
		: defaultSchema;

	const fileLanding = object(sourceConfig._fileLanding) ? sourceConfig._fileLanding : {};
	const fileTarget = firstText(fileLanding.targetTable, fileLanding.tableName);
	const fileSchema = firstText(fileLanding.targetSchema, fileLanding.schemaName, defaultSchema) || "ods";

	const resource = object(sourceConfig.resource) ? sourceConfig.resource : {};
	const resourceLanding = object(resource.landing) ? resource.landing : {};
	const fallbackTarget = firstText(
		resourceLanding.targetTable,
		destinationConfig.targetTable,
		destinationConfig.destinationTable,
		destinationConfig.table,
		syncConfig.targetTable,
	);

	let resolved = { targetSchema: defaultSchema, targetTable: "" };
	if (modelTable) {
		resolved = splitSchemaAndTable(modelTable, modelSchema);
	} else if (mappingTarget) {
		resolved = splitSchemaAndTable(mappingTarget, mappingSchema);
	} else if (fileTarget) {
		resolved = splitSchemaAndTable(fileTarget, fileSchema);
	} else if (fallbackTarget) {
		resolved = splitSchemaAndTable(fallbackTarget, defaultSchema);
	}

	const typeLabel = firstText(task.sourceDataSourceType, task.sourceConnectorKey, task.sourceType);
	const nameLabel = firstText(task.sourceDataSourceName);
	const sourceBadge =
		nameLabel && typeLabel ? `${nameLabel} (${typeLabel})` : typeLabel || nameLabel || "未标注来源库";
	const rawMode = String(task.syncMode || "").trim().toUpperCase();
	const loadMode =
		rawMode === "FULL" || rawMode === "FULL_REFRESH"
			? "FULL"
			: rawMode === "INCREMENTAL"
				? "INCREMENTAL"
				: undefined;

	return {
		targetSchema: resolved.targetSchema,
		targetTable: resolved.targetTable,
		sourceBadge,
		...(loadMode ? { loadMode } : {}),
	};
}
export function pipelineIssue(draft: ModelSpecDraft): string | null {
	const pipeline = draft.pipeline;
	if (!pipeline) return null;
	if (pipeline.version !== 1) return "当前加工步骤版本尚不支持编辑，已保留原配置";
	if (!pipeline.nodes.length || pipeline.nodes.length > 64) return "加工步骤需要1至64个节点";
	const ids = new Set<string>();
	for (const node of pipeline.nodes) {
		if (!/^[A-Za-z_][A-Za-z0-9_]{0,47}$/.test(node.id) || ids.has(node.id)) return "步骤标识须有效且不重复";
		if (!PIPELINE_KINDS.includes(node.kind as (typeof PIPELINE_KINDS)[number]))
			return "当前客户端不支持此类步骤，已保留原配置";
		ids.add(node.id);
	}
	const targets = pipeline.nodes.filter((n) => n.kind === "TARGET");
	const multiStage = isMultiStageOrchestration(pipeline);
	if (draft.implementationInputMode === "GENERATED") {
		if (draft.generationStrategyType !== "PIPELINE_ORCHESTRATION") {
			return "当前按模型生成策略不支持多步骤加工，请切换为「多步骤独立编排」或先清除多步骤配置";
		}
		if (!multiStage) {
			return "无固定输入源的多步骤编排需要包含独立查询（QUERY）、批量加载（BULK_LOAD）或脚本节点（SCRIPT）";
		}
		if (pipelineUsesBoundInputs(pipeline)) {
			return "按模型生成的多步骤独立编排不能引用原加工配置（BASELINE）或未指定来源引用的来源节点（SOURCE）";
		}
	}
	if (!multiStage && (targets.length !== 1 || targets[0].id !== pipeline.output)) return "当前加工需要一个明确的输出步骤";
	if (pipeline.outputs?.some((outId) => !ids.has(outId))) return "编排输出列表引用了不存在的步骤";
	const targetIds = new Set(targets.map((n) => n.id));
	const complete = new Set<string>(),
		active = new Set<string>();
	const visit = (id: string): string | null => {
		if (complete.has(id)) return null;
		if (active.has(id)) return "加工步骤存在循环引用，请调整连接";
		const node = pipeline.nodes.find((n) => n.id === id);
		if (!node) return "加工步骤引用了已移除的输入";
		active.add(id);
		for (const input of node.inputs) {
			if (!input.trim()) return `步骤 ${node.id} 尚未选择上游输入，请在右侧面板选择输入步骤`;
			if (targetIds.has(input)) return "输出步骤不能作为加工输入";
			const issue = visit(input);
			if (issue) return issue;
		}
		active.delete(id);
		complete.add(id);
		return null;
	};
	for (const node of pipeline.nodes) {
		if (node.kind === "QUERY" && (typeof node.config.sql !== "string" || !node.config.sql.trim())) {
			return `独立查询步骤 ${node.id} 请填写只读 SELECT / WITH 查询语句`;
		}
		const issue = visit(node.id);
		if (issue) return issue;
	}
	if (!multiStage) {
		const names = pipelineStrings(targets[0], "fields");
		const expected = draft.fields.map((field) => field.name);
		if (
			names.length !== expected.length ||
			new Set(names).size !== names.length ||
			expected.some((n) => !names.includes(n))
		)
			return "输出步骤字段须与模型设计一致，请检查新增、删除或重命名的字段";
	} else {
		for (const target of targets) {
			if (!pipelineStrings(target, "fields").length) return `输出步骤 ${target.id} 至少需要声明一个输出字段`;
		}
	}
	return null;
}
/** Authoring hints only. Actual type/reference validation is performed by the server's same compiler. */
export function pipelineFields(pipeline: TransformPipeline, id: string, active = new Set<string>()): PipelineField[] {
	if (active.has(id)) return [];
	const node = pipeline.nodes.find((n) => n.id === id);
	if (!node) return [];
	const next = new Set(active);
	next.add(id);
	const input = (index = 0) => pipelineFields(pipeline, node.inputs[index] || "", next);
	const declared = (key: string) =>
		pipelineRows(node, key).map((row) => ({ name: String(row.name || ""), dataType: String(row.dataType || "未知") }));
	if (["SOURCE", "BASELINE", "MAP"].includes(node.kind)) return declared("fields");
	if (node.kind === "JOIN")
		return pipelineRows(node, "fields").map((row) => ({
			name: String(row.name || ""),
			dataType: input(row.side === "RIGHT" ? 1 : 0).find((f) => f.name === row.field)?.dataType || "未知",
		}));
	if (node.kind === "AGGREGATE")
		return [
			...input().filter((f) => pipelineStrings(node, "groupBy").includes(f.name)),
			...pipelineRows(node, "aggregations").map((row) => ({
				name: String(row.name || ""),
				dataType: ["COUNT", "COUNT_DISTINCT"].includes(String(row.function))
					? "BIGINT"
					: ["SUM", "AVG"].includes(String(row.function))
						? "NUMERIC"
						: input().find((f) => f.name === row.sourceField)?.dataType || "未知",
			})),
		];
	if (node.kind === "WINDOW")
		return [
			...input(),
			...pipelineRows(node, "columns").map((row) => ({
				name: String(row.name || ""),
				dataType: ["ROW_NUMBER", "RANK", "DENSE_RANK"].includes(String(row.function)) ? "BIGINT" : "NUMERIC",
			})),
		];
	if (node.kind === "UNION") {
		const fields = new Map<string, PipelineField>();
		for (let i = 0; i < node.inputs.length; i++)
			for (const f of input(i)) if (!fields.has(f.name)) fields.set(f.name, f);
		return [...fields.values()];
	}
	if (node.kind === "SPLIT") {
		const mode = typeof node.config.mode === "string" ? node.config.mode : "COLUMN_SPLIT";
		if (mode === "COLUMN_SPLIT") {
			const sourceField = typeof node.config.sourceField === "string" ? node.config.sourceField : "";
			const keepSource = node.config.keepSource !== false;
			const targets = pipelineStrings(node, "targets");
			return [
				...input().filter((f) => keepSource || f.name !== sourceField),
				...targets.filter(Boolean).map((name) => ({ name, dataType: "STRING" })),
			];
		}
		return input();
	}
	if (["QUERY", "SCRIPT", "BULK_LOAD"].includes(node.kind)) {
		const explicit = declared("fields");
		return explicit.length ? explicit : input();
	}
	if (node.kind === "TARGET")
		return pipelineStrings(node, "fields").map(
			(name) => input().find((f) => f.name === name) || { name, dataType: "未知" },
		);
	return input();
}
export function movePipelineStep(pipeline: TransformPipeline, id: string): TransformPipeline | null {
	const node = pipeline.nodes.find((n) => n.id === id);
	if (!node || node.inputs.length !== 1 || ["TARGET", "SOURCE", "BASELINE"].includes(node.kind)) return null;
	const parent = pipeline.nodes.find((n) => n.id === node.inputs[0]);
	if (
		!parent ||
		parent.inputs.length !== 1 ||
		["TARGET", "SOURCE", "BASELINE"].includes(parent.kind) ||
		pipeline.nodes.filter((n) => n.inputs.includes(parent.id)).length !== 1 ||
		pipeline.nodes.filter((n) => n.inputs.includes(node.id)).length !== 1
	)
		return null;
	return {
		...pipeline,
		nodes: pipeline.nodes.map((n) =>
			n.id === id
				? { ...n, inputs: [...parent.inputs] }
				: n.id === parent.id
					? { ...n, inputs: [id] }
					: { ...n, inputs: n.inputs.map((input) => (input === id ? parent.id : input)) },
		),
	};
}
export const inspectPipeline = (draft: ModelSpecDraft, inputCount: number, selectedStepId?: string) => {
	if (!draft.base) throw new Error("请先保存模型设计，再检查加工步骤");
	return api.post<PipelineInspection>({
		url: `/modeling/model-specs/${encodeURIComponent(draft.base.id)}/implementation/pipeline/${selectedStepId ? "inspect-step" : "inspect"}`,
		data: {
			modelRevision: draft.base.revision,
			modelChecksum: draft.base.checksum,
			inputCount,
			pipeline: draft.pipeline,
			...(selectedStepId ? { selectedStepId } : {}),
		},
		timeout: 5000,
		_skipErrorToast: true,
	} as any);
};
export const compilePipelineOrchestration = (draft: ModelSpecDraft) => {
	if (!draft.base) throw new Error("请先保存模型设计，再执行编排编译预览");
	return api.post<PipelineOrchestrationCompileResult>({
		url: `/modeling/model-specs/${encodeURIComponent(draft.base.id)}/implementation/pipeline/orchestrate/compile`,
		data: {
			modelRevision: draft.base.revision,
			modelChecksum: draft.base.checksum,
			pipeline: draft.pipeline,
		},
		timeout: 10000,
		_skipErrorToast: true,
	} as any);
};
export const executePipelineOrchestration = (
	modelSpecId: string,
	pipeline: TransformPipeline,
	options?: ExecutePipelineOrchestrationOptions,
) => {
	if (!modelSpecId) throw new Error("请先保存模型设计，再执行多阶段编排");
	return api.post<PipelineOrchestrationExecuteResult>({
		url: `/modeling/model-specs/${encodeURIComponent(modelSpecId)}/implementation/pipeline/orchestrate/execute`,
		data: {
			...(options?.modelRevision !== undefined ? { modelRevision: options.modelRevision } : {}),
			...(options?.modelChecksum !== undefined ? { modelChecksum: options.modelChecksum } : {}),
			pipeline,
			dryRun: options?.dryRun ?? true,
			...(options?.maxPreviewRows !== undefined ? { maxPreviewRows: options.maxPreviewRows } : {}),
		},
		timeout: 30000,
		_skipErrorToast: true,
	} as any);
};

export const getPipelineOrchestrationRun = (modelSpecId: string, runId: string, signal?: AbortSignal) => {
	const config = {
		url: `/modeling/model-specs/${encodeURIComponent(modelSpecId)}/implementation/pipeline/orchestrate/runs/${encodeURIComponent(runId)}`,
		signal,
		_skipErrorToast: true,
	};
	return api.get<PipelineOrchestrationExecuteResult>(config);
};
