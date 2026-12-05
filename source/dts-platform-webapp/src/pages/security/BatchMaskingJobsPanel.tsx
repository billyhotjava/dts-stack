import { MinusCircleOutlined, PlusOutlined } from "@ant-design/icons";
import { Button, Card, Form, Input, Modal, Popconfirm, Select, Space, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useState } from "react";
import { toast } from "sonner";
import {
	createMaskingJob,
	deleteMaskingJob,
	listMaskingJobRuns,
	listMaskingJobs,
	type MaskingColumnRule,
	previewMaskingStrategy,
	runMaskingJob,
	type SecurityMaskingJob,
	type SecurityMaskingRun,
	updateMaskingJob,
} from "@/api/securityExtendedApi";
import { CompactTable } from "@/components/table";
import { formatTime } from "@/utils/textUtils";

const { Text } = Typography;

export const EXTENDED_MASKING_STRATEGIES = [
	{ label: "PARTIAL（部分隐藏）", value: "PARTIAL" },
	{ label: "PHONE_MASK（手机号脱敏）", value: "PHONE_MASK" },
	{ label: "ID_CARD_MASK（身份证脱敏）", value: "ID_CARD_MASK" },
	{ label: "EMAIL_MASK（邮箱脱敏）", value: "EMAIL_MASK" },
	{ label: "HASH（哈希摘要）", value: "HASH" },
	{ label: "REDACT（固定替换 ***）", value: "REDACT" },
	{ label: "NULLIFY（置空）", value: "NULLIFY" },
];

const DEFAULT_PREVIEW_SAMPLES: Record<string, string> = {
	PARTIAL: "张建国\n13800138000\n北京市海淀区中关村大街1号",
	PHONE_MASK: "13800138000\n18612345678",
	ID_CARD_MASK: "110101199001011234\n31010419881212002X",
	EMAIL_MASK: "alice.wang@example.com\nops@corp.cn",
	HASH: "13800138000\nsecret-token-01",
	REDACT: "机密字段内容\n13800138000",
	NULLIFY: "敏感原值A\n敏感原值B",
};

const WRITE_MODE_OPTIONS = [
	{ label: "OVERWRITE（覆写目标表）", value: "OVERWRITE" },
	{ label: "APPEND（追加写入）", value: "APPEND" },
];

type DatasetOptionItem = {
	id: string;
	name: string;
	hiveDatabase?: string;
	hiveTable?: string;
};

function parseColumnRules(raw?: string): MaskingColumnRule[] {
	if (!raw) return [];
	try {
		const parsed = JSON.parse(raw);
		if (Array.isArray(parsed)) {
			return parsed
				.map((item) => ({
					column: String((item as any)?.column || "").trim(),
					strategy: String((item as any)?.strategy || "PARTIAL").trim(),
				}))
				.filter((item) => Boolean(item.column));
		}
		if (parsed && typeof parsed === "object") {
			return Object.entries(parsed as Record<string, unknown>).map(([column, strategy]) => ({
				column,
				strategy: String(strategy || "PARTIAL"),
			}));
		}
		return [];
	} catch {
		return [];
	}
}

export function BatchMaskingJobsPanel({ datasets }: { datasets: DatasetOptionItem[] }) {
	// (a) Online Strategy Preview state
	const [previewStrategy, setPreviewStrategy] = useState("PHONE_MASK");
	const [previewSamplesText, setPreviewSamplesText] = useState(DEFAULT_PREVIEW_SAMPLES.PHONE_MASK);
	const [previewLoading, setPreviewLoading] = useState(false);
	const [previewItems, setPreviewItems] = useState<Array<{ original: string; masked: string }>>([]);

	// (b) Batch Static Masking Jobs state
	const [jobs, setJobs] = useState<SecurityMaskingJob[]>([]);
	const [jobsLoading, setJobsLoading] = useState(false);
	const [runningJobId, setRunningJobId] = useState<string | null>(null);
	const [jobModalOpen, setJobModalOpen] = useState(false);
	const [editingJob, setEditingJob] = useState<SecurityMaskingJob | null>(null);
	const [jobSaving, setJobSaving] = useState(false);
	const [jobForm] = Form.useForm();

	// Run history drawer state
	const [historyJob, setHistoryJob] = useState<SecurityMaskingJob | null>(null);
	const [runs, setRuns] = useState<SecurityMaskingRun[]>([]);
	const [runsLoading, setRunsLoading] = useState(false);

	const datasetOptions = useMemo(
		() => datasets.map((item) => ({ label: item.name, value: item.id })),
		[datasets],
	);

	const loadJobs = useCallback(async () => {
		setJobsLoading(true);
		try {
			const list = await listMaskingJobs(true);
			setJobs(Array.isArray(list) ? list : []);
		} catch {
			setJobs([]);
		} finally {
			setJobsLoading(false);
		}
	}, []);

	useEffect(() => {
		void loadJobs();
	}, [loadJobs]);

	const handlePreview = async () => {
		const samples = previewSamplesText
			.split(/\r?\n/)
			.map((line) => line.trim())
			.filter(Boolean);
		if (samples.length === 0) {
			toast.warning("请输入至少一行待测试样例值");
			return;
		}
		setPreviewLoading(true);
		try {
			const res = await previewMaskingStrategy({ strategy: previewStrategy, samples });
			setPreviewItems(Array.isArray(res?.items) ? res.items : []);
		} catch (error: any) {
			toast.error(error?.message || "脱敏预览请求失败");
		} finally {
			setPreviewLoading(false);
		}
	};

	const openCreateJobModal = (job?: SecurityMaskingJob) => {
		setEditingJob(job || null);
		if (job) {
			const parsedRules = parseColumnRules(job.columnRulesJson);
			jobForm.setFieldsValue({
				name: job.name,
				sourceDatasetId: job.sourceDatasetId,
				sourceTable: job.sourceTable,
				targetTable: job.targetTable,
				writeMode: job.writeMode || "OVERWRITE",
				columnRules: parsedRules.length > 0 ? parsedRules : [{ column: "", strategy: "PARTIAL" }],
			});
		} else {
			jobForm.resetFields();
			jobForm.setFieldsValue({
				writeMode: "OVERWRITE",
				columnRules: [{ column: "", strategy: "PARTIAL" }],
			});
		}
		setJobModalOpen(true);
	};

	const handleSourceDatasetChange = (datasetId: string) => {
		const found = datasets.find((d) => d.id === datasetId);
		if (!found) return;
		const currentSource = String(jobForm.getFieldValue("sourceTable") || "").trim();
		if (!currentSource) {
			const tableRef =
				found.hiveDatabase && found.hiveTable
					? `${found.hiveDatabase}.${found.hiveTable}`
					: found.hiveTable || "";
			if (tableRef) {
				jobForm.setFieldValue("sourceTable", tableRef);
				if (!String(jobForm.getFieldValue("targetTable") || "").trim()) {
					jobForm.setFieldValue("targetTable", `${tableRef}_masked`);
				}
			}
		}
	};

	const saveJob = async () => {
		try {
			const values = await jobForm.validateFields();
			const columnRules: MaskingColumnRule[] = (Array.isArray(values.columnRules) ? values.columnRules : [])
				.map((item: any) => ({
					column: String(item?.column || "").trim(),
					strategy: String(item?.strategy || "PARTIAL").trim(),
				}))
				.filter((item: MaskingColumnRule) => Boolean(item.column));
			if (columnRules.length === 0) {
				toast.warning("请至少配置一条字段脱敏规则");
				return;
			}
			const sourceTable = String(values.sourceTable || "").trim();
			const targetTable = String(values.targetTable || "").trim();
			if (sourceTable.toLowerCase() === targetTable.toLowerCase()) {
				toast.error("目标表不能与源表同名，避免覆盖原始数据");
				return;
			}
			setJobSaving(true);
			const payload = {
				name: String(values.name || "").trim(),
				sourceDatasetId: String(values.sourceDatasetId || "").trim(),
				sourceTable,
				targetTable,
				writeMode: values.writeMode || "OVERWRITE",
				columnRules,
			};
			if (editingJob?.id) {
				await updateMaskingJob(editingJob.id, payload);
				toast.success("批量脱敏作业已更新");
			} else {
				await createMaskingJob(payload);
				toast.success("批量脱敏作业已创建");
			}
			setJobModalOpen(false);
			await loadJobs();
		} catch (error: any) {
			if (error?.errorFields) return;
			toast.error(error?.message || "保存批量脱敏作业失败");
		} finally {
			setJobSaving(false);
		}
	};

	const triggerJobRun = async (job: SecurityMaskingJob) => {
		setRunningJobId(job.id);
		try {
			const run = await runMaskingJob(job.id);
			if (String(run?.status || "").toUpperCase() === "SUCCESS") {
				toast.success(`脱敏作业「${job.name}」执行成功，处理 ${run.rowsProcessed ?? 0} 行`);
			} else {
				toast.error(`脱敏作业执行失败：${run?.errorMessage || run?.status || "未知错误"}`);
			}
			await loadJobs();
		} catch (error: any) {
			toast.error(error?.message || "执行脱敏作业失败");
		} finally {
			setRunningJobId(null);
		}
	};

	const removeJob = async (id: string) => {
		try {
			await deleteMaskingJob(id);
			toast.success("已删除批量脱敏作业");
			await loadJobs();
		} catch (error: any) {
			toast.error(error?.message || "删除脱敏作业失败");
		}
	};

	const openRunHistory = async (job: SecurityMaskingJob) => {
		setHistoryJob(job);
		setRuns([]);
		setRunsLoading(true);
		try {
			const list = await listMaskingJobRuns(job.id);
			setRuns(Array.isArray(list) ? list : []);
		} catch (error: any) {
			toast.error(error?.message || "加载运行记录失败");
		} finally {
			setRunsLoading(false);
		}
	};

	const jobColumns: ColumnsType<SecurityMaskingJob> = [
		{ title: "作业名称", dataIndex: "name", width: 170, ellipsis: true },
		{
			title: "源表",
			dataIndex: "sourceTable",
			width: 170,
			render: (v: string) => <Text code>{v || "-"}</Text>,
		},
		{
			title: "目标表",
			dataIndex: "targetTable",
			width: 170,
			render: (v: string) => <Text code>{v || "-"}</Text>,
		},
		{
			title: "字段规则",
			dataIndex: "columnRulesJson",
			width: 190,
			render: (raw?: string) => {
				const rules = parseColumnRules(raw);
				if (rules.length === 0) return "-";
				return (
					<Space size={[4, 4]} wrap>
						{rules.slice(0, 3).map((r) => (
							<Tag key={`${r.column}-${r.strategy}`}>
								{r.column}: {r.strategy}
							</Tag>
						))}
						{rules.length > 3 ? <Tag>+{rules.length - 3}</Tag> : null}
					</Space>
				);
			},
		},
		{
			title: "写入模式",
			dataIndex: "writeMode",
			width: 100,
			render: (v?: string) => <Tag color={v === "APPEND" ? "blue" : "geekblue"}>{v || "OVERWRITE"}</Tag>,
		},
		{
			title: "最近运行",
			key: "lastRun",
			width: 190,
			render: (_: unknown, row) =>
				row.lastRunAt ? (
					<Space size={4}>
						<Tag color={row.lastRunStatus === "SUCCESS" ? "green" : row.lastRunStatus === "FAILED" ? "red" : "blue"}>
							{row.lastRunStatus || "-"}
						</Tag>
						<span className="text-xs text-slate-500">{formatTime(row.lastRunAt)}</span>
					</Space>
				) : (
					<span className="text-xs text-slate-400">尚未执行</span>
				),
		},
		{
			title: "操作",
			key: "actions",
			width: 240,
			fixed: "right",
			render: (_: unknown, row) => (
				<Space size={6} wrap>
					<Button
						size="small"
						type="primary"
						loading={runningJobId === row.id}
						onClick={() => void triggerJobRun(row)}
					>
						立即执行
					</Button>
					<Button size="small" onClick={() => void openRunHistory(row)}>
						运行记录
					</Button>
					<Button size="small" onClick={() => openCreateJobModal(row)}>
						编辑
					</Button>
					<Popconfirm title="确认删除该批量脱敏作业？" onConfirm={() => void removeJob(row.id)}>
						<Button size="small" danger>
							删除
						</Button>
					</Popconfirm>
				</Space>
			),
		},
	];

	return (
		<div className="mt-4 space-y-4">
			<Card size="small" title="脱敏策略在线预览">
				<Space direction="vertical" size={12} className="w-full">
					<Space wrap align="center">
						<Text>脱敏策略：</Text>
						<Select
							style={{ width: 240 }}
							value={previewStrategy}
							options={EXTENDED_MASKING_STRATEGIES}
							onChange={(val) => {
								setPreviewStrategy(val);
								if (DEFAULT_PREVIEW_SAMPLES[val]) {
									setPreviewSamplesText(DEFAULT_PREVIEW_SAMPLES[val]);
								}
							}}
						/>
						<Button type="primary" loading={previewLoading} onClick={() => void handlePreview()}>
							测试脱敏效果
						</Button>
					</Space>
					<div className="grid gap-3 md:grid-cols-2">
						<div>
							<div className="mb-1 text-xs text-slate-500">测试样例（每行一条原始值）</div>
							<Input.TextArea
								rows={4}
								value={previewSamplesText}
								onChange={(event) => setPreviewSamplesText(event.target.value)}
								placeholder="每行输入一条测试值，例如手机号、身份证号或邮箱"
							/>
						</div>
						<div>
							<div className="mb-1 text-xs text-slate-500">脱敏对比结果</div>
							<CompactTable<{ original: string; masked: string }>
								size="small"
								rowKey={(_, idx) => String(idx)}
								dataSource={previewItems}
								pagination={false}
								columns={[
									{ title: "原始值", dataIndex: "original", ellipsis: true },
									{
										title: "脱敏结果",
										dataIndex: "masked",
										ellipsis: true,
										render: (v: string) => <Text code>{v || "(空)"}</Text>,
									},
								]}
							/>
						</div>
					</div>
				</Space>
			</Card>

			<Card
				size="small"
				title="批量静态脱敏作业"
				extra={
					<Space size={8}>
						<Button size="small" loading={jobsLoading} onClick={() => void loadJobs()}>
							刷新
						</Button>
						<Button size="small" type="primary" onClick={() => openCreateJobModal()}>
							新建脱敏作业
						</Button>
					</Space>
				}
			>
				<CompactTable<SecurityMaskingJob>
					rowKey="id"
					columns={jobColumns}
					dataSource={jobs}
					loading={jobsLoading}
					scroll={{ x: 1120 }}
					pagination={{ pageSize: 10 }}
				/>
			</Card>

			<Modal
				open={jobModalOpen}
				title={editingJob ? "编辑批量静态脱敏作业" : "新建批量静态脱敏作业"}
				onCancel={() => {
					if (!jobSaving) setJobModalOpen(false);
				}}
				onOk={() => void saveJob()}
				okText="保存作业"
				confirmLoading={jobSaving}
				width={680}
				destroyOnClose
			>
				<Form form={jobForm} layout="vertical">
					<Form.Item label="作业名称" name="name" rules={[{ required: true, message: "请输入作业名称" }]}>
						<Input placeholder="例如：客户主表测试库静态脱敏" />
					</Form.Item>
					<Form.Item
						label="源数据集"
						name="sourceDatasetId"
						rules={[{ required: true, message: "请选择源数据集" }]}
					>
						<Select
							showSearch
							optionFilterProp="label"
							options={datasetOptions}
							disabled={Boolean(editingJob)}
							placeholder="选择源数据集"
							onChange={handleSourceDatasetChange}
						/>
					</Form.Item>
					<div className="grid gap-3 md:grid-cols-2">
						<Form.Item
							label="源物理表名"
							name="sourceTable"
							rules={[{ required: true, message: "请输入源物理表名（如 public.orders）" }]}
						>
							<Input disabled={Boolean(editingJob)} placeholder="例如：public.customer_raw" />
						</Form.Item>
						<Form.Item
							label="目标物理表名（不可与源表同名）"
							name="targetTable"
							rules={[{ required: true, message: "请输入目标物理表名" }]}
						>
							<Input placeholder="例如：public.customer_masked" />
						</Form.Item>
					</div>
					<Form.Item label="写入模式" name="writeMode" rules={[{ required: true }]}>
						<Select options={WRITE_MODE_OPTIONS} />
					</Form.Item>
					<div className="mb-1 text-sm font-medium text-slate-700">字段脱敏规则</div>
					<Form.List name="columnRules">
						{(fields, { add, remove }) => (
							<Space direction="vertical" size={8} className="w-full">
								{fields.map(({ key, name, ...restField }) => (
									<Space key={key} align="baseline" className="w-full">
										<Form.Item
											{...restField}
											name={[name, "column"]}
											rules={[{ required: true, message: "请输入字段名" }]}
											style={{ marginBottom: 0, width: 240 }}
										>
											<Input placeholder="字段名，例如 mobile_phone" />
										</Form.Item>
										<Form.Item
											{...restField}
											name={[name, "strategy"]}
											rules={[{ required: true, message: "请选择脱敏策略" }]}
											style={{ marginBottom: 0, width: 240 }}
										>
											<Select options={EXTENDED_MASKING_STRATEGIES} placeholder="选择脱敏策略" />
										</Form.Item>
										{fields.length > 1 ? (
											<Button
												type="text"
												danger
												icon={<MinusCircleOutlined />}
												onClick={() => remove(name)}
											/>
										) : null}
									</Space>
								))}
								<Button type="dashed" icon={<PlusOutlined />} onClick={() => add({ column: "", strategy: "PARTIAL" })}>
									添加脱敏字段
								</Button>
							</Space>
						)}
					</Form.List>
				</Form>
			</Modal>

			{historyJob ? (
				<Card
					className="mt-4"
					data-testid="batch-masking-run-history-panel"
					title={`脱敏作业运行记录：${historyJob.name}`}
					extra={
						<Space>
							<Button size="small" loading={runsLoading} onClick={() => void openRunHistory(historyJob)}>
								刷新
							</Button>
							<Button size="small" onClick={() => setHistoryJob(null)}>
								返回脱敏作业列表
							</Button>
						</Space>
					}
				>
				<CompactTable<SecurityMaskingRun>
					rowKey="id"
					loading={runsLoading}
					dataSource={runs}
					pagination={{ pageSize: 10 }}
					expandable={{
						rowExpandable: (row) => Boolean(row.logText || row.errorMessage),
						expandedRowRender: (row) => (
							<pre className="max-h-56 overflow-auto rounded bg-slate-50 p-2 text-xs text-slate-700">
								{row.logText || row.errorMessage || "-"}
							</pre>
						),
					}}
					columns={[
						{
							title: "状态",
							dataIndex: "status",
							width: 100,
							render: (v?: string) => (
								<Tag color={v === "SUCCESS" ? "green" : v === "FAILED" ? "red" : "blue"}>{v || "-"}</Tag>
							),
						},
						{
							title: "处理行数",
							dataIndex: "rowsProcessed",
							width: 100,
							render: (v?: number) => Number(v ?? 0).toLocaleString(),
						},
						{ title: "触发人", dataIndex: "triggeredBy", width: 110, render: (v) => v || "-" },
						{ title: "开始时间", dataIndex: "startedAt", width: 165, render: (v) => formatTime(v) },
						{ title: "结束时间", dataIndex: "finishedAt", width: 165, render: (v) => formatTime(v) },
						{
							title: "错误信息",
							dataIndex: "errorMessage",
							ellipsis: true,
							render: (v?: string | null) => v || "-",
						},
					]}
				/>
				</Card>
			) : null}
		</div>
	);
}
