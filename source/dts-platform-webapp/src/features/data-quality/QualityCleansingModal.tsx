import { Alert, Button, Card, Descriptions, Input, Select, Space, Switch, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useEffect, useMemo, useRef, useState } from "react";
import { toast } from "sonner";
import {
	executeCleansing,
	listCleansingFunctions,
	previewCleansing,
	type QualityCleansingExecuteResult,
	type QualityCleansingFunction,
	type QualityCleansingPreviewResult,
	type QualityCleansingRecommendedModel,
	type QualityCleansingRequest,
	type QualityCleansingSampleRow,
} from "@/api/platformApi";
import { CompactTable } from "@/components/table";
import { toList } from "./qualityTypes";

const MATCH_SOURCE_LABELS: Record<string, string> = {
	EXPLICIT: "手动选择清洗模型",
	RULE_DEFINITION: "规则定义绑定模型",
	RULE_TEMPLATE: "规则模板自动推荐",
	NONE: "未匹配",
};

const UNMATCHED_REASON_LABELS: Record<string, string> = {
	"no-matching-cleansing-model": "当前规则未自动匹配到适用清洗模型，请在上方手动选择清洗模型后重新预览。",
	"no-target-column": "未能从规则定义自动识别清洗目标列，请在上方指定目标字段后重新预览。",
	"model-requires-parameters": "匹配到的清洗模型需要补充参数，请填写参数后重新预览。",
};

const CATEGORY_LABELS: Record<string, string> = {
	WHITESPACE: "空白清理",
	FORMAT: "格式规范",
	DATE: "日期规范",
	ENUM: "枚举映射",
	COMPLETENESS: "空值补全",
	CUSTOM: "自定义",
};

const CLEANSING_MODE_LABELS: Record<string, string> = {
	INCREMENTAL: "增量叠洗（保留已清洗列）",
	REBUILD: "从 ODS 原表重建",
};

const parseRuleDefinitionObject = (raw: unknown): Record<string, unknown> => {
	if (!raw) return {};
	if (typeof raw === "object" && !Array.isArray(raw)) {
		return raw as Record<string, unknown>;
	}
	if (typeof raw === "string") {
		try {
			const parsed = JSON.parse(raw);
			if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
				return parsed as Record<string, unknown>;
			}
		} catch {
			return {};
		}
	}
	return {};
};

const extractInitialParamValues = (def: Record<string, unknown>): Record<string, string> => {
	const out: Record<string, string> = {};
	const mergeMap = (candidate: unknown) => {
		if (!candidate || typeof candidate !== "object" || Array.isArray(candidate)) return;
		for (const [k, v] of Object.entries(candidate as Record<string, unknown>)) {
			if (!k.trim() || v == null) continue;
			const text = Array.isArray(v) ? v.map((item) => String(item)).join(",") : String(v);
			if (text.trim()) out[k.trim()] = text.trim();
		}
	};
	mergeMap(def.params);
	mergeMap(def.cleansingParams);
	if (!out.default_value && out.defaultValue) {
		out.default_value = out.defaultValue;
	}
	for (const key of ["default_value", "target", "aliases"] as const) {
		const raw = def[key];
		if (!out[key] && raw != null) {
			const text = Array.isArray(raw) ? raw.map((item) => String(item)).join(",") : String(raw);
			if (text.trim()) out[key] = text.trim();
		}
	}
	return out;
};

const extractRuleMatchedCodes = (def: Record<string, unknown>): string[] => {
	const codes = new Set<string>();
	const pushCode = (raw: unknown) => {
		if (!raw) return;
		if (typeof raw === "object" && !Array.isArray(raw)) {
			const obj = raw as Record<string, unknown>;
			pushCode(obj.code ?? obj.functionCode ?? obj.functionCodes);
			return;
		}
		if (Array.isArray(raw)) {
			raw.forEach((item) => pushCode(item));
			return;
		}
		for (const part of String(raw).split(",")) {
			const trimmed = part.trim().toUpperCase();
			if (trimmed) codes.add(trimmed);
		}
	};
	pushCode(def.cleansingFunctions);
	pushCode(def.cleansingFunctionCode);
	pushCode(def.cleansingFunction);
	pushCode(def.cleansingModel);
	if (codes.size === 0) {
		const templateCode = String(def.templateCode || def.template || def.ruleType || def.type || "")
			.trim()
			.toUpperCase();
		if (templateCode === "NOT_NULL" || templateCode === "NULL_CHECK" || templateCode === "COMPLETENESS_NOT_NULL") {
			codes.add("FILL_DEFAULT");
		} else if (templateCode === "ENUM_CHECK" || templateCode === "ENUM_MAP") {
			codes.add("ENUM_MAP");
		}
	}
	return Array.from(codes);
};

const formatSampleValue = (value: unknown) => {
	if (value === null || value === undefined) return <span className="text-slate-400">NULL</span>;
	const text = String(value);
	if (text === "") return <span className="text-slate-400">(空字符串)</span>;
	return text;
};

export interface QualityCleansingModalProps {
	open: boolean;
	runId: string;
	datasetName?: string;
	suggestedColumns?: string[];
	ruleDefinition?: unknown;
	canManage?: boolean;
	onClose: () => void;
	onExecuted: () => void | Promise<void>;
}

export function QualityCleansingModal({
	open,
	runId,
	datasetName,
	suggestedColumns = [],
	ruleDefinition,
	canManage = true,
	onClose,
	onExecuted,
}: QualityCleansingModalProps) {
	const [functions, setFunctions] = useState<QualityCleansingFunction[]>([]);
	const [functionsLoading, setFunctionsLoading] = useState(false);
	const [selectedCodes, setSelectedCodes] = useState<string[]>([]);
	const [targetColumns, setTargetColumns] = useState<string[]>([]);
	const [paramValues, setParamValues] = useState<Record<string, string>>({});
	const [reason, setReason] = useState("");
	const [rebuildFromOds, setRebuildFromOds] = useState(false);
	const [previewing, setPreviewing] = useState(false);
	const [executing, setExecuting] = useState(false);
	const [preview, setPreview] = useState<QualityCleansingPreviewResult>();
	const [executionResult, setExecutionResult] = useState<QualityCleansingExecuteResult>();
	const [rememberedModels, setRememberedModels] = useState<QualityCleansingRecommendedModel[]>([]);
	const [rememberedRequiredParams, setRememberedRequiredParams] = useState<string[]>([]);

	const parsedRuleDefinition = useMemo(() => parseRuleDefinitionObject(ruleDefinition), [ruleDefinition]);

	useEffect(() => {
		if (!open) return;
		let cancelled = false;
		setPreview(undefined);
		setExecutionResult(undefined);
		setRememberedModels([]);
		setRememberedRequiredParams([]);
		setSelectedCodes([]);
		setTargetColumns([]);
		setParamValues(extractInitialParamValues(parseRuleDefinitionObject(ruleDefinition)));
		setReason("");
		setRebuildFromOds(false);
		setFunctionsLoading(true);
		void listCleansingFunctions()
			.then((response) => {
				if (cancelled) return;
				setFunctions(toList<QualityCleansingFunction>(response));
			})
			.catch((error) => {
				if (cancelled) return;
				toast.error(error instanceof Error ? error.message : "清洗模型列表加载失败");
				setFunctions([]);
			})
			.finally(() => {
				if (!cancelled) setFunctionsLoading(false);
			});
		return () => {
			cancelled = true;
		};
	}, [open, runId]);

	const autoMatchedCodes = useMemo(() => {
		const codes = new Set<string>();
		for (const model of preview?.recommendedModels || rememberedModels) {
			if (model?.code) codes.add(String(model.code).trim().toUpperCase());
		}
		for (const model of preview?.appliedModels || []) {
			if (model?.code) codes.add(String(model.code).trim().toUpperCase());
		}
		if (codes.size === 0) {
			for (const code of extractRuleMatchedCodes(parsedRuleDefinition)) {
				codes.add(code);
			}
		}
		return Array.from(codes);
	}, [parsedRuleDefinition, preview?.appliedModels, preview?.recommendedModels, rememberedModels]);

	const activeCodes = useMemo(
		() => (selectedCodes.length > 0 ? selectedCodes : autoMatchedCodes),
		[autoMatchedCodes, selectedCodes],
	);

	const selectedFunctionItems = useMemo(() => {
		const codeSet = new Set(activeCodes.map((code) => code.toUpperCase()));
		return functions.filter((fn) => codeSet.has(String(fn.code || "").toUpperCase()));
	}, [activeCodes, functions]);

	const requiredParams = useMemo(() => {
		const ordered = new Set<string>();
		for (const fn of selectedFunctionItems) {
			for (const param of fn.requiredParams || []) {
				const trimmed = String(param || "").trim();
				if (trimmed) ordered.add(trimmed);
			}
		}
		for (const model of preview?.recommendedModels || rememberedModels) {
			for (const param of model.requiredParams || []) {
				const trimmed = String(param || "").trim();
				if (trimmed) ordered.add(trimmed);
			}
		}
		for (const param of preview?.requiredParams || rememberedRequiredParams) {
			const trimmed = String(param || "").trim();
			if (trimmed) ordered.add(trimmed);
		}
		return Array.from(ordered);
	}, [preview?.recommendedModels, preview?.requiredParams, rememberedModels, rememberedRequiredParams, selectedFunctionItems]);

	const columnOptions = useMemo(() => {
		const unique = Array.from(
			new Set(suggestedColumns.map((col) => String(col || "").trim()).filter(Boolean)),
		);
		return unique.map((col) => ({ value: col, label: col }));
	}, [suggestedColumns]);

	const invalidatePreview = () => {
		setPreview(undefined);
		setExecutionResult(undefined);
	};

	const buildPayload = (includeChecksum: boolean): QualityCleansingRequest => {
		const normalizedParams: Record<string, unknown> = {};
		for (const key of requiredParams) {
			const raw = (paramValues[key] || "").trim();
			if (raw) {
				normalizedParams[key] = raw;
			}
		}
		const payload: QualityCleansingRequest = {
			runId,
			functionCodes: selectedCodes.length > 0 ? selectedCodes : undefined,
			targetColumns: targetColumns.length > 0 ? targetColumns : undefined,
			params: Object.keys(normalizedParams).length > 0 ? normalizedParams : undefined,
			sampleLimit: 20,
			rebuildFromOds,
		};
		if (includeChecksum && preview?.previewChecksum) {
			payload.previewChecksum = preview.previewChecksum;
		}
		if (includeChecksum && reason.trim()) {
			payload.reason = reason.trim();
		}
		return payload;
	};

	const handlePreview = async () => {
		if (!canManage || !runId) return;
		setPreviewing(true);
		setExecutionResult(undefined);
		try {
			const result = await previewCleansing(buildPayload(false));
			setPreview(result);
			if (result?.recommendedModels?.length) {
				setRememberedModels(result.recommendedModels);
			}
			if (result?.requiredParams?.length) {
				setRememberedRequiredParams(result.requiredParams);
			}
			if (result?.matched) {
				toast.success(`只读预览完成，预计影响 ${result.affectedRows ?? 0} 行`);
			} else {
				toast.warning(
					(result?.reason && UNMATCHED_REASON_LABELS[result.reason]) || "未匹配到可执行的清洗模型",
				);
			}
		} catch (error) {
			setPreview(undefined);
			toast.error(error instanceof Error ? error.message : "数据清洗预览失败");
		} finally {
			setPreviewing(false);
		}
	};

	const handleExecute = async () => {
		if (!canManage || !runId || !preview?.matched || !preview.previewChecksum) return;
		setExecuting(true);
		try {
			const result = await executeCleansing(buildPayload(true));
			setExecutionResult(result);
			toast.success(`数据清洗执行完成，已写入加工层并修正 ${result?.updatedRows ?? 0} 行`);
			await onExecuted();
		} catch (error) {
			toast.error(error instanceof Error ? error.message : "数据清洗执行失败");
		} finally {
			setExecuting(false);
		}
	};

	const sampleColumns: ColumnsType<QualityCleansingSampleRow> = [
		{ title: "目标字段", dataIndex: "column", key: "column", width: 160, ellipsis: true },
		{
			title: "清洗前",
			dataIndex: "beforeVal",
			key: "beforeVal",
			ellipsis: true,
			render: (value) => formatSampleValue(value),
		},
		{
			title: "清洗后",
			dataIndex: "afterVal",
			key: "afterVal",
			ellipsis: true,
			render: (value) => formatSampleValue(value),
		},
	];

	const containerRef = useRef<HTMLDivElement | null>(null);
	const canExecute = Boolean(
		canManage && preview?.matched && preview?.previewChecksum && !previewing && !executing && !executionResult,
	);

	useEffect(() => {
		if (open && typeof containerRef.current?.scrollIntoView === "function") {
			containerRef.current.scrollIntoView({ behavior: "smooth", block: "nearest" });
		}
	}, [open, runId]);

	if (!open) return null;

	return (
		<div ref={containerRef} data-testid="quality-cleansing-panel">
			<Card
				title="规则驱动数据清洗"
				extra={
					<Space wrap>
						<Button loading={previewing} disabled={!canManage || executing || !runId} onClick={() => void handlePreview()}>
							只读预览
						</Button>
						<Button
							type="primary"
							danger
							loading={executing}
							disabled={!canExecute}
							onClick={() => void handleExecute()}
						>
							确认执行清洗
						</Button>
						<Button disabled={executing} onClick={onClose}>
							收起
						</Button>
					</Space>
				}
			>
				<Space direction="vertical" size={14} style={{ width: "100%" }}>
				{!canManage ? (
					<Alert
						showIcon
						type="warning"
						message="当前角色仅具备只读权限，不能预览或执行数据清洗"
					/>
				) : null}
				<Alert
					showIcon
					type="info"
					message="受管贴源表（ods_*）只读预览与校验和确认"
					description={`当前运行：${runId}${datasetName ? ` · 资产：${datasetName}` : ""}。清洗结果写入加工层输出表，贴源表保持原样。必须先执行「只读预览」核对来源表、输出表、影响行数和前后对比样本，校验和生效后方可确认执行清洗。`}
				/>

				<Space direction="vertical" size={8} style={{ width: "100%" }}>
					<div>
						<div className="mb-1 text-xs font-medium text-slate-600">
							清洗模型（留空默认按质量规则自动匹配推荐）
						</div>
						<Select
							mode="multiple"
							allowClear
							showSearch
							optionFilterProp="label"
							disabled={!canManage || executing}
							loading={functionsLoading}
							value={selectedCodes}
							onChange={(values) => {
								setSelectedCodes(values);
								setRememberedModels([]);
								setRememberedRequiredParams([]);
								invalidatePreview();
							}}
							placeholder="自动按规则匹配推荐（或手动选择一个或多个清洗模型）"
							style={{ width: "100%" }}
							options={functions.map((fn) => ({
								value: fn.code,
								label: `[${fn.code}] ${fn.name}${fn.category ? ` · ${CATEGORY_LABELS[fn.category] || fn.category}` : ""}`,
								fn,
							}))}
							optionRender={(option) => {
								const fn = (option.data as { fn?: QualityCleansingFunction }).fn;
								if (!fn) return option.label;
								return (
									<div className="py-0.5">
										<Space size={6} wrap>
											<span className="font-medium">{fn.name}</span>
											<Tag>{fn.code}</Tag>
											{fn.category ? (
												<Tag color="blue">{CATEGORY_LABELS[fn.category] || fn.category}</Tag>
											) : null}
											{fn.parameterless === false && fn.requiredParams?.length ? (
												<Tag color="orange">参数：{fn.requiredParams.join(", ")}</Tag>
											) : (
												<Tag color="green">免参</Tag>
											)}
										</Space>
										{fn.description ? (
											<div className="text-xs text-slate-500">{fn.description}</div>
										) : null}
									</div>
								);
							}}
						/>
					</div>

					<div>
						<div className="mb-1 text-xs font-medium text-slate-600">
							清洗目标列（留空自动使用规则绑定列）
						</div>
						<Select
							mode="tags"
							allowClear
							disabled={!canManage || executing}
							value={targetColumns}
							onChange={(values) => {
								setTargetColumns(values);
								invalidatePreview();
							}}
							placeholder="留空自动识别，或输入/选择目标列名"
							style={{ width: "100%" }}
							options={columnOptions}
						/>
					</div>

					{requiredParams.length > 0 ? (
						<Space direction="vertical" size={8} style={{ width: "100%" }}>
							{requiredParams.map((param) => (
								<div key={param}>
									<div className="mb-1 text-xs font-medium text-slate-600">
										清洗模型参数：{param}
									</div>
									<Input
										aria-label={`清洗模型参数：${param}`}
										disabled={!canManage || executing}
										value={paramValues[param] || ""}
										onChange={(event) => {
											const next = event.target.value;
											setParamValues((prev) => ({ ...prev, [param]: next }));
											invalidatePreview();
										}}
										placeholder={
											param === "aliases"
												? "多个枚举别名以英文逗号分隔，例如：Y,yes,1"
												: `请输入 ${param} 的取值`
										}
									/>
								</div>
							))}
						</Space>
					) : null}

					<div className="flex items-center justify-between gap-3 rounded border border-slate-200 px-3 py-2">
						<div>
							<div className="text-xs font-medium text-slate-700">从 ODS 原表重建 dwd_*_cleansed（覆盖历史清洗列）</div>
							<div className="text-xs text-slate-500">默认关闭，直接基于现有加工层表增量叠洗，保留其他规则已清洗列。</div>
						</div>
						<Switch
							aria-label="从 ODS 原表重建"
							checked={rebuildFromOds}
							disabled={!canManage || executing}
							onChange={(checked) => {
								setRebuildFromOds(checked);
								invalidatePreview();
							}}
						/>
					</div>

					<div>
						<div className="mb-1 text-xs font-medium text-slate-600">清洗说明（可选，记录至变更审计日志）</div>
						<Input
							value={reason}
							onChange={(event) => setReason(event.target.value)}
							placeholder="例如：根据质量检测结果清理空白与异常格式"
							disabled={!canManage || executing}
						/>
					</div>
				</Space>

				{preview ? (
					preview.matched ? (
						<Space direction="vertical" size={12} style={{ width: "100%" }}>
							<Descriptions bordered size="small" column={{ xs: 1, md: 2 }}>
								<Descriptions.Item label="来源表（ods_*）">
									<Typography.Text code>{preview.targetTable || "-"}</Typography.Text>
								</Descriptions.Item>
								<Descriptions.Item label="输出表（加工层）">
									<Typography.Text code>{preview.outputTable || "-"}</Typography.Text>
								</Descriptions.Item>
								<Descriptions.Item label="模型匹配来源">
									<Tag color="blue">
										{MATCH_SOURCE_LABELS[String(preview.matchSource || "")] || preview.matchSource || "-"}
									</Tag>
								</Descriptions.Item>
								<Descriptions.Item label="目标列">
									{(preview.targetColumns || []).length > 0
										? preview.targetColumns?.map((col) => <Tag key={col}>{col}</Tag>)
										: "-"}
								</Descriptions.Item>
								<Descriptions.Item label="预计影响行数">
									<Typography.Text strong>{Number(preview.affectedRows || 0).toLocaleString()}</Typography.Text>
								</Descriptions.Item>
								<Descriptions.Item label="清洗模式">
									<Tag color={preview.cleansingMode === "REBUILD" ? "orange" : "green"}>
										{CLEANSING_MODE_LABELS[String(preview.cleansingMode || "")] || preview.cleansingMode || "增量叠洗"}
									</Tag>
								</Descriptions.Item>
								<Descriptions.Item label="适用清洗模型" span={2}>
									<Space size={4} wrap>
										{(preview.appliedModels || []).map((model, idx) => (
											<Tag key={`${model.code}-${model.column}-${idx}`} color="cyan">
												{model.name || model.code} ({model.column})
											</Tag>
										))}
									</Space>
								</Descriptions.Item>
								<Descriptions.Item label="预览校验和" span={2}>
									<Typography.Text code copyable>
										{preview.previewChecksum || "-"}
									</Typography.Text>
								</Descriptions.Item>
							</Descriptions>

							<div>
								<div className="mb-1 text-xs font-medium text-slate-600">
									前后对比样本（共 {(preview.samples || []).length} 条）
								</div>
								<CompactTable<QualityCleansingSampleRow>
									rowKey={(row, idx) => `${row.column}-${idx}`}
									size="small"
									columns={sampleColumns}
									dataSource={preview.samples || []}
									pagination={{ pageSize: 5 }}
								/>
							</div>
						</Space>
					) : (
						<Alert
							showIcon
							type="warning"
							message="未能匹配可执行清洗计划"
							description={
								(preview.reason && UNMATCHED_REASON_LABELS[preview.reason]) ||
								`状态：${preview.status || "NO_MATCHING_MODEL"}`
							}
						/>
					)
				) : null}

				{executionResult ? (
					<Alert
						showIcon
						type="success"
						message="数据清洗已执行完成"
						description={
							<Space direction="vertical" size={4}>
								<div>
									输出表：<strong>{executionResult.outputTable || "-"}</strong>（来源{" "}
									{executionResult.targetTable || "-"} 保持原样） · 清洗模式：
									<strong>
										{CLEANSING_MODE_LABELS[String(executionResult.cleansingMode || "")] ||
											executionResult.cleansingMode ||
											"增量叠洗"}
									</strong>{" "}
									· 清洗修正行数：
									<strong>{Number(executionResult.updatedRows || 0).toLocaleString()}</strong>
								</div>
								{executionResult.editLogId ? (
									<div>
										变更日志编号：<Typography.Text code>{executionResult.editLogId}</Typography.Text>
									</div>
								) : null}
							</Space>
						}
					/>
				) : null}
			</Space>
			</Card>
		</div>
	);
}

export const QualityCleansingPanel = QualityCleansingModal;
