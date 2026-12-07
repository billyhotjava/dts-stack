import { Alert, Button, Collapse, InputNumber, Segmented, Select, Space, Table, Tag, Typography } from "antd";
import { useEffect, useMemo, useRef, useState } from "react";
import {
	cancelModelNodePreview,
	createModelNodePreview,
	getModelNodePreview,
	getNodePreviewBatch,
	type ModelNodePreviewResult,
	type ModelNodeSourceRow,
} from "@/api/modelNodePreviewApi";
import type { ModelRunBudget, ModelRunInput } from "@/api/modelRunPlanApi";
import { ModelNodeOriginalRowDialog } from "./ModelNodeOriginalRowDialog";
import { SuggestedIngestionActionButton } from "./SuggestedIngestionActionButton";
import type { TransformPipeline } from "./services/modelTransformPipeline";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";
import {
	normalizeModelingRequestFailure,
	type SuggestedIngestionAction,
} from "./services/planningProjectionService";

const STATES: Record<string, string> = {
	QUEUED: "等待取样",
	RUNNING: "正在取样加工",
	SUCCEEDED: "取样成功",
	FAILED: "取样失败",
	CANCEL_REQUESTED: "正在停止",
	CANCELLED: "已停止",
	EXPIRED: "结果已过期",
};

const NODE_KIND_LABELS: Record<string, string> = {
	SOURCE: "数据输入",
	BASELINE: "基线输出",
	MAP: "字段映射",
	FILTER: "条件过滤",
	JOIN: "多表关联",
	AGGREGATE: "聚合汇总",
	DEDUP: "去重",
	WINDOW: "窗口计算",
	SORT: "排序",
	UNION: "合并",
	SPLIT: "分支拆分",
	QUERY: "SQL 查询",
	SCRIPT: "脚本加工",
	BULK_LOAD: "批量写入",
	TARGET: "目标输出",
};

type PreviewHistoryEntry = {
	previewId: string;
	stepId: string;
	stepLabel: string;
	status: ModelNodePreviewResult["status"];
	rowCount: number;
	columnCount: number;
	badCount: number;
	masked: boolean;
	key: string;
	recordedAt: string;
};
const active = (value?: ModelNodePreviewResult) =>
	Boolean(value && ["QUEUED", "RUNNING", "CANCEL_REQUESTED"].includes(value.status));
function sourceIndexes(pipeline: TransformPipeline, selected: string, count: number) {
	const available = new Map(pipeline.nodes.map((node) => [node.id, node]));
	const seen = new Set<string>();
	const result = new Set<number>();
	const visit = (id: string) => {
		if (seen.has(id)) return;
		seen.add(id);
		const node = available.get(id);
		if (!node) return;
		if (node.kind === "SOURCE" && Number.isInteger(node.config.inputIndex)) result.add(Number(node.config.inputIndex));
		if (node.kind === "BASELINE") for (let i = 0; i < count; i++) result.add(i);
		node.inputs.forEach(visit);
	};
	visit(selected);
	return [...result].sort((a, b) => a - b);
}
export function ModelNodePreviewPanel({
	draft,
	selectedStepId,
	schemaSaved,
}: {
	draft: ModelSpecDraft;
	selectedStepId: string;
	schemaSaved: boolean;
}) {
	const [expanded, setExpanded] = useState(false);
	const [environment, setEnvironment] = useState<string>("dev");
	const [resultView, setResultView] = useState<"rows" | "schema" | "bad" | "history">("rows");
	const [history, setHistory] = useState<PreviewHistoryEntry[]>([]);
	const [taskIds, setTaskIds] = useState<Record<string, number | null>>({});
	const [batches, setBatches] = useState<Record<string, ModelRunInput>>({});
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const [failureAction, setFailureAction] = useState<SuggestedIngestionAction | null>(null);
	const [result, setResult] = useState<ModelNodePreviewResult>();
	const [sourceRow, setSourceRow] = useState<{ key: string; source: ModelNodeSourceRow }>();
	const [sample, setSample] = useState(100);
	const [limit, setLimit] = useState(20);
	const [budget, setBudget] = useState<ModelRunBudget>({
		maxInputRows: 1000000,
		maxOutputRowsPerModel: 1000000,
		maxEstimatedCost: 1000000,
		timeoutSeconds: 30,
		threads: 1,
	});
	const [resultKey, setResultKey] = useState("");
	const [now, setNow] = useState(Date.now());
	const [polling, setPolling] = useState(true);
	const mounted = useRef(true);
	const sequence = useRef(0);
	const model = draft.base;
	const implementation = draft.implementationBase;
	const inputs = implementation?.inputs || [];
	const selectedNode = useMemo(
		() => draft.pipeline?.nodes.find((node) => node.id === selectedStepId),
		[draft.pipeline, selectedStepId],
	);
	const selectedStepLabel =
		(typeof selectedNode?.config?.label === "string" && selectedNode.config.label.trim()) ||
		(typeof selectedNode?.config?.name === "string" && selectedNode.config.name.trim()) ||
		selectedStepId;
	const selectedStepKindLabel = selectedNode?.kind ? NODE_KIND_LABELS[selectedNode.kind] || selectedNode.kind : "";
	const indexes = draft.pipeline ? sourceIndexes(draft.pipeline, selectedStepId, inputs.length) : [];
	const selections = indexes
		.map((index) => ({ index, input: inputs[index] }))
		.filter((value) => value.input && "sourceBindingId" in value.input);
	const key = JSON.stringify([
		model?.id,
		model?.revision,
		model?.checksum,
		implementation?.implementationChecksum,
		draft.pipeline,
		selectedStepId,
		environment,
		batches,
		budget,
		sample,
		limit,
	]);
	const currentKey = useRef(key);
	currentKey.current = key;
	const running = active(result);
	const modelId = model?.id,
		previewId = result?.previewId,
		previewStatus = result?.status;
	useEffect(() => {
		mounted.current = true;
		const timer = window.setInterval(() => setNow(Date.now()), 1000);
		return () => {
			mounted.current = false;
			sequence.current++;
			window.clearInterval(timer);
		};
	}, []);
	useEffect(() => {
		if (
			!modelId ||
			!previewId ||
			!previewStatus ||
			!["QUEUED", "RUNNING", "CANCEL_REQUESTED"].includes(previewStatus) ||
			!expanded ||
			!polling
		)
			return;
		let disposed = false;
		let timer: number | undefined;
		const poll = async () => {
			try {
				const value = await getModelNodePreview(modelId, previewId);
				if (disposed) return;
				setResult(value);
				setFailure("");
				setFailureAction(null);
				if (active(value)) timer = window.setTimeout(() => void poll(), 1500);
			} catch (error) {
				if (!disposed) {
					const normalized = normalizeModelingRequestFailure(error, "预览状态读取失败，可重新读取或停止");
					setFailure(normalized.message);
					setFailureAction(normalized.suggestedIngestionAction ?? null);
					setPolling(false);
				}
			}
		};
		timer = window.setTimeout(() => void poll(), 1000);
		return () => {
			disposed = true;
			if (timer !== undefined) window.clearTimeout(timer);
		};
	}, [modelId, previewId, previewStatus, expanded, polling]);
	const readBatch = async (source: string) => {
		if (!model || !environment || !taskIds[source]) return;
		setBusy(true);
		setFailure("");
		setFailureAction(null);
		const seq = ++sequence.current;
		const expected = currentKey.current;
		try {
			const value = await getNodePreviewBatch(model.id, source, taskIds[source] as number, environment);
			if (mounted.current && seq === sequence.current && expected === currentKey.current)
				setBatches((old) => ({ ...old, [source]: value }));
		} catch (error) {
			if (mounted.current && seq === sequence.current) {
				const normalized = normalizeModelingRequestFailure(error, "读取已提交批次失败");
				setFailure(normalized.message);
				setFailureAction(normalized.suggestedIngestionAction ?? null);
			}
		} finally {
			if (mounted.current) setBusy(false);
		}
	};
	const submit = async () => {
		if (!model || !implementation || !draft.pipeline || !environment) return;
		setBusy(true);
		setFailure("");
		setFailureAction(null);
		const expected = key;
		try {
			const value = await createModelNodePreview(model.id, {
				modelRevision: model.revision,
				modelChecksum: model.checksum,
				implementationRevision: implementation.implementationRevision,
				implementationChecksum: implementation.implementationChecksum,
				pipeline: draft.pipeline,
				selectedStepId,
				environment,
				budget,
				sampleRowsPerInput: sample,
				limit,
				sources: selections.map(({ input }) => {
					const source = input as { sourceBindingId: string; resolvedVersion: string };
					const fact = batches[source.sourceBindingId];
					return {
						sourceBindingId: source.sourceBindingId,
						resolvedVersion: source.resolvedVersion,
						ingestionTaskId: fact.taskId,
						batchId: fact.batchId,
						executionId: fact.executionId,
						range: null,
					};
				}),
			});
			if (mounted.current) {
				setResult(value);
				setResultKey(expected);
				setPolling(true);
			}
		} catch (error) {
			if (mounted.current) {
				const normalized = normalizeModelingRequestFailure(error, "节点预览提交失败");
				setFailure(normalized.message);
				setFailureAction(normalized.suggestedIngestionAction ?? null);
			}
		} finally {
			if (mounted.current) setBusy(false);
		}
	};
	const cancel = async () => {
		if (!model || !result) return;
		setBusy(true);
		setFailure("");
		try {
			const value = await cancelModelNodePreview(model.id, result.previewId);
			if (mounted.current) {
				setResult(value);
				setPolling(true);
			}
		} catch (error) {
			if (mounted.current)
				setFailure(normalizeModelingRequestFailure(error, "停止尚未确认，请重新读取查询状态").message);
		} finally {
			if (mounted.current) setBusy(false);
		}
	};
	const expired = Boolean(result && Date.parse(result.expiresAt) <= now);
	const fresh = Boolean(result && resultKey === key && !expired);
	useEffect(() => {
		if (!result || !resultKey) return;
		if (!["SUCCEEDED", "FAILED", "CANCELLED"].includes(result.status)) return;
		setHistory((prev) => {
			const entry: PreviewHistoryEntry = {
				previewId: result.previewId,
				stepId: result.selectedStepId || selectedStepId,
				stepLabel: selectedStepLabel,
				status: result.status,
				rowCount: result.rows?.length || 0,
				columnCount: result.columns?.length || 0,
				badCount: result.badRows?.length || 0,
				masked: Boolean(result.masked),
				key: resultKey,
				recordedAt: new Date().toLocaleTimeString("zh-CN", { hour: "2-digit", minute: "2-digit", second: "2-digit" }),
			};
			const deduped = prev.filter((item) => item.previewId !== entry.previewId);
			return [entry, ...deduped].slice(0, 5);
		});
	}, [result, resultKey, selectedStepId, selectedStepLabel]);
	const schemaSummaryRows = useMemo(() => {
		if (!result?.columns?.length) return [];
		const totalRows = result.rows?.length || 0;
		return result.columns.map((col, idx) => {
			let nullCount = 0;
			let sampleValue = "—";
			for (const row of result.rows || []) {
				const value = row[col.name];
				if (value == null || value === "") {
					nullCount++;
				} else if (sampleValue === "—") {
					sampleValue = String(value);
				}
			}
			const nonNullRate = totalRows > 0 ? Math.round(((totalRows - nullCount) / totalRows) * 100) : 100;
			return {
				key: `${col.name}-${idx}`,
				name: col.name,
				dataType: col.dataType || "STRING",
				nonNullRate: totalRows > 0 ? `${nonNullRate}% (${totalRows - nullCount}/${totalRows})` : "0 行样本",
				sampleValue,
			};
		});
	}, [result?.columns, result?.rows]);
	const allowed = Boolean(
		model &&
			implementation &&
			schemaSaved &&
			environment &&
			indexes.length > 0 &&
			((implementation.inputMode === "PHYSICAL_ASSET" &&
				selections.length === indexes.length &&
				selections.every(({ input }) => "sourceBindingId" in input && batches[input.sourceBindingId])) ||
				(implementation.inputMode === "UPSTREAM_MODEL" &&
					indexes.every((index) => {
						const input = inputs[index];
						return (
							input &&
							"modelSpecId" in input &&
							"implementationRevision" in input &&
							Number(input.implementationRevision) > 0
						);
					}))),
	);
	return (
		<Collapse
			activeKey={expanded ? ["preview"] : []}
			onChange={(keys) => setExpanded(keys.includes("preview"))}
			items={[
				{
					key: "preview",
					label: (
						<Space size={6} wrap>
							<span>{`单节点样例预览 · ${selectedStepLabel}`}</span>
							{selectedStepKindLabel ? <Tag color="blue">{selectedStepKindLabel}</Tag> : null}
							{fresh && result?.status === "SUCCEEDED" ? (
								<Tag color="success">{`已返回 ${result.rows.length} 行 · ${result.columns.length} 列`}</Tag>
							) : null}
							{result && !fresh ? <Tag color="warning">设计已变更</Tag> : null}
						</Space>
					),
					children: (
						<Space direction="vertical" style={{ width: "100%" }}>
							{failure ? (
								<Alert
									type="error"
									showIcon
									message={failure}
									action={
										failureAction ? <SuggestedIngestionActionButton action={failureAction} /> : undefined
									}
								/>
							) : null}
							{!schemaSaved || !implementation ? (
								<Alert type="warning" message="请先保存模型字段设计和加工来源配置，再读取真实样本。" />
							) : null}
							<Space wrap>
								<Select
									aria-label="预览环境"
									placeholder="选择环境"
									value={environment}
									disabled={busy || running}
									style={{ width: 150 }}
									options={[
										{ value: "dev", label: "开发环境" },
										{ value: "test", label: "测试环境" },
										{ value: "prod", label: "生产环境" },
									]}
									onChange={(value) => {
										setEnvironment(value);
										setBatches({});
									}}
								/>
								<span>每个输入先取样</span>
								<InputNumber
									aria-label="每输入样本数"
									min={1}
									max={500}
									precision={0}
									value={sample}
									disabled={busy || running}
									onChange={(value) => setSample(value || 1)}
								/>
								<span>最多返回</span>
								<InputNumber
									aria-label="预览返回行数"
									min={1}
									max={100}
									precision={0}
									value={limit}
									disabled={busy || running}
									onChange={(value) => setLimit(value || 1)}
								/>
							</Space>
							{implementation?.inputMode === "UPSTREAM_MODEL" ? (
								<Alert
									type="info"
									showIcon
									message="按已保存的上游模型及加工版本取样；提交前会确认可读取的数据版本。"
								/>
							) : null}
							{selections.map(({ index, input }) => {
								const source = input as { sourceBindingId: string };
								return (
									<Space key={source.sourceBindingId} wrap>
										<span>输入 {index + 1}</span>
										<InputNumber
											aria-label={`输入${index + 1}接入任务编号`}
											min={1}
											precision={0}
											value={taskIds[source.sourceBindingId]}
											disabled={busy || running}
											onChange={(value) => {
												setTaskIds((old) => ({ ...old, [source.sourceBindingId]: value }));
												setBatches((old) => {
													const next = { ...old };
													delete next[source.sourceBindingId];
													return next;
												});
											}}
										/>
										<Button
											disabled={!environment || !taskIds[source.sourceBindingId] || busy || running}
											onClick={() => void readBatch(source.sourceBindingId)}
										>
											读取已提交批次
										</Button>
										<span>
											{batches[source.sourceBindingId]
												? `${batches[source.sourceBindingId].batchId} · ${batches[source.sourceBindingId].committedRows} 行`
												: "尚未选择批次"}
										</span>
									</Space>
								);
							})}
							{fresh && result?.upstreams?.length ? (
								<div aria-label="本次取样的上游数据版本">
									{result.upstreams.map((input) => (
										<Typography.Paragraph key={input.pin.modelSpecId}>
											{input.schemaName}.{input.identifier} · 模型 V{input.pin.modelRevision} / 加工 V
											{input.pin.implementationRevision}· 数据运行 {input.dataRunGroupId} · {input.committedAt}
										</Typography.Paragraph>
									))}
								</div>
							) : null}
							<Space wrap>
								{(
									[
										["maxInputRows", "最多输入批次行数"],
										["maxEstimatedCost", "最高估算成本"],
										["timeoutSeconds", "预览时限（秒）"],
									] as const
								).map(([name, label]) => (
									<label key={name} htmlFor={`node-preview-${name}`}>
										{label}
										<InputNumber
											id={`node-preview-${name}`}
											aria-label={label}
											min={1}
											precision={0}
											max={name === "timeoutSeconds" ? 60 : Number.MAX_SAFE_INTEGER}
											value={budget[name]}
											disabled={busy || running}
											onChange={(value) => setBudget((old) => ({ ...old, [name]: value || 1 }))}
										/>
									</label>
								))}
							</Space>
							<Space wrap>
								<Button
									type="primary"
									loading={busy}
									disabled={!allowed || busy || running}
									onClick={() => void submit()}
								>
									预览选中步骤
								</Button>
								{running ? (
									<>
										<Button danger disabled={busy} onClick={() => void cancel()}>
											停止预览
										</Button>
										<Button disabled={busy} onClick={() => setPolling(true)}>
											重新读取状态
										</Button>
									</>
								) : null}
							</Space>
							{result ? (
								<Typography.Text>
									{STATES[result.status] || result.status}
									{result.errorCode ? ` · ${result.errorCode}` : ""}
								</Typography.Text>
							) : null}
							{result && !fresh ? (
								<Alert type="warning" message="配置、选中步骤或版本已变化，或样本已过期，请重新预览。" />
							) : null}
							{fresh && result?.status === "FAILED" && result.badRows.length ? (
								<>
									<Alert
										type="warning"
										showIcon
										message={`发现样本字段转换问题 · ${result.diagnosisStatus === "BUDGET_LIMIT" ? "诊断已达到预算上限" : "已定位样本问题"}`}
									/>
									<Table
										size="small"
										pagination={false}
										rowKey={(_, index) => String(index)}
										dataSource={result.badRows}
										columns={[
											{ title: "步骤", dataIndex: "stepId" },
											{ title: "字段", dataIndex: "field" },
											{ title: "问题", render: () => "类型转换失败" },
											{
												title: "来源位置",
												render: (_, row) => (
													<Space wrap>
														{row.sourceRows.map((source, index) => (
															<Button
																key={`${source.sourceBindingId}:${index}`}
																size="small"
																disabled={!source.rowNumber || !source.fileChecksum}
																onClick={() => setSourceRow({ key, source })}
															>
																任务 {source.taskId} · 行 {source.rowNumber || "未知"}
															</Button>
														))}
													</Space>
												),
											},
										]}
									/>
								</>
							) : null}
							{sourceRow?.key === key ? (
								<ModelNodeOriginalRowDialog source={sourceRow.source} onClose={() => setSourceRow(undefined)} />
							) : null}
							{fresh && result?.status === "SUCCEEDED" ? (
								<>
									<div
										className="grid grid-cols-2 gap-2 rounded-lg border border-slate-200 bg-slate-50 p-3 md:grid-cols-5"
										data-testid="node-preview-summary"
									>
										<div>
											<div className="text-[11px] text-slate-500">输入样本上限</div>
											<div className="text-sm font-semibold text-slate-900">{`≤ ${sample} 行/源`}</div>
										</div>
										<div>
											<div className="text-[11px] text-slate-500">输出样本行</div>
											<div className="text-sm font-semibold text-slate-900">
												{`${result.rows.length} 行`}
												{result.rows.length === 0 ? "（正常零行）" : ""}
											</div>
										</div>
										<div>
											<div className="text-[11px] text-slate-500">输出列数</div>
											<div className="text-sm font-semibold text-slate-900">{`${result.columns.length} 列`}</div>
										</div>
										<div>
											<div className="text-[11px] text-slate-500">样本异常项</div>
											<div className="text-sm font-semibold text-slate-900">{`${result.badRows.length} 项`}</div>
										</div>
										<div>
											<div className="text-[11px] text-slate-500">脱敏保护</div>
											<div className="text-sm font-semibold text-slate-900">
												{result.masked ? <Tag color="green">已脱敏</Tag> : <Tag>原值可见</Tag>}
											</div>
										</div>
									</div>
									<Alert
										type="info"
										showIcon
										message={`本次先对每个输入取最多 ${sample} 行，再执行步骤加工；返回 ${result.rows.length} 行${result.masked ? "，结果已脱敏" : ""}。`}
									/>
									<Segmented
										value={resultView}
										onChange={(val) => setResultView(val as "rows" | "schema" | "bad" | "history")}
										options={[
											{ label: `结果数据 (${result.rows.length})`, value: "rows" },
											{ label: `输出列结构 (${result.columns.length})`, value: "schema" },
											{ label: `异常定位 (${result.badRows.length})`, value: "bad" },
											{ label: `预览历史 (${history.length})`, value: "history" },
										]}
									/>
									{resultView === "schema" ? (
										<Table
											size="small"
											pagination={false}
											rowKey="key"
											dataSource={schemaSummaryRows}
											columns={[
												{ title: "字段名", dataIndex: "name" },
												{
													title: "输出类型",
													dataIndex: "dataType",
													render: (val: string) => <Tag>{val}</Tag>,
												},
												{ title: "非空率（样本）", dataIndex: "nonNullRate" },
												{ title: "首个样本值", dataIndex: "sampleValue", ellipsis: true },
											]}
										/>
									) : resultView === "bad" ? (
										result.badRows.length > 0 ? (
											<Table
												size="small"
												pagination={false}
												rowKey={(_, index) => String(index)}
												dataSource={result.badRows}
												columns={[
													{ title: "步骤", dataIndex: "stepId" },
													{ title: "字段", dataIndex: "field" },
													{ title: "问题码", dataIndex: "code" },
													{
														title: "来源位置",
														render: (_, row) => (
															<Space wrap>
																{row.sourceRows.map((source, index) => (
																	<Button
																		key={`${source.sourceBindingId}:${index}`}
																		size="small"
																		disabled={!source.rowNumber || !source.fileChecksum}
																		onClick={() => setSourceRow({ key, source })}
																	>
																		任务 {source.taskId} · 行 {source.rowNumber || "未知"}
																	</Button>
																))}
															</Space>
														),
													},
												]}
											/>
										) : (
											<Alert type="success" showIcon message="当前步骤样本未发现字段转换异常。" />
										)
									) : resultView === "history" ? (
										<Table
											size="small"
											pagination={false}
											rowKey="previewId"
											dataSource={history}
											columns={[
												{ title: "时间", dataIndex: "recordedAt", width: 96 },
												{ title: "步骤", dataIndex: "stepLabel" },
												{
													title: "状态",
													dataIndex: "status",
													render: (val: string) => <Tag>{STATES[val] || val}</Tag>,
												},
												{
													title: "输出摘要",
													render: (_: unknown, item: PreviewHistoryEntry) =>
														`${item.rowCount} 行 · ${item.columnCount} 列 · 异常 ${item.badCount}`,
												},
												{
													title: "时效",
													render: (_: unknown, item: PreviewHistoryEntry) =>
														item.key === key ? <Tag color="success">当前设计</Tag> : <Tag color="warning">已过期</Tag>,
												},
											]}
										/>
									) : (
										<Table<{ id: string; values: Record<string, string | null> }>
											size="small"
											scroll={{ x: 600 }}
											pagination={false}
											dataSource={result.rows.map((row, index) => ({ values: row, id: String(index) }))}
											rowKey="id"
											columns={[
												...result.columns.map((column) => ({
													title: `${column.name} (${column.dataType})`,
													dataIndex: column.name,
													render: (_: unknown, row: { values: Record<string, string | null> }) =>
														row.values[column.name] == null ? "NULL" : String(row.values[column.name]),
												})),
												{
													title: "来源位置",
													key: "sourceRows",
													render: (_: unknown, row: { id: string }) => (
														<Space wrap>
															{(result.sourceRows[Number(row.id)] || []).map((source, index) => (
																<Button
																	key={`${source.sourceBindingId}:${index}`}
																	size="small"
																	disabled={!source.rowNumber || !source.fileChecksum}
																	onClick={() => setSourceRow({ key, source })}
																>
																	行 {source.rowNumber || "未知"}
																</Button>
															))}
														</Space>
													),
												},
											]}
										/>
									)}
								</>
							) : null}
						</Space>
					),
				},
			]}
		/>
	);
}
