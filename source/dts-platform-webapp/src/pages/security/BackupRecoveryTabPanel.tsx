import { DownloadOutlined, PlayCircleOutlined, PlusOutlined } from "@ant-design/icons";
import { Alert, Button, Card, Form, Input, InputNumber, Modal, Popconfirm, Select, Space, Switch, Tag } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useState } from "react";
import { toast } from "sonner";
import {
	createBackupPlan,
	deleteBackupPlan,
	getBackupReport,
	listBackupPlanRuns,
	listBackupPlans,
	listDrills,
	recordDrill,
	type SecurityBackupPlan,
	type SecurityBackupRun,
	type SecurityDisasterRecoveryDrill,
	triggerBackupPlan,
	updateBackupPlan,
} from "@/api/securityExtendedApi";
import { CompactTable } from "@/components/table";
import { formatTime } from "@/utils/textUtils";

const BACKUP_TYPE_OPTIONS = [
	{ label: "FULL（全量备份）", value: "FULL" },
	{ label: "INCREMENTAL（增量备份）", value: "INCREMENTAL" },
];

const SCOPE_TYPE_OPTIONS = [
	{ label: "FULL_DB（整库）", value: "FULL_DB" },
	{ label: "SCHEMA（指定 Schema）", value: "SCHEMA" },
	{ label: "CONFIG（系统配置）", value: "CONFIG" },
	{ label: "DATASET（指定数据集）", value: "DATASET" },
];

const RESULT_OPTIONS = [
	{ label: "SUCCESS（成功）", value: "SUCCESS" },
	{ label: "FAIL（失败）", value: "FAIL" },
];

function todayDateText(): string {
	const now = new Date();
	const yyyy = now.getFullYear();
	const mm = String(now.getMonth() + 1).padStart(2, "0");
	const dd = String(now.getDate()).padStart(2, "0");
	return `${yyyy}-${mm}-${dd}`;
}

function downloadMarkdownFile(filename: string, content: string) {
	const blob = new Blob([content], { type: "text/markdown;charset=utf-8" });
	const url = URL.createObjectURL(blob);
	const link = document.createElement("a");
	link.href = url;
	link.download = filename;
	document.body.appendChild(link);
	link.click();
	document.body.removeChild(link);
	URL.revokeObjectURL(url);
}

function resultTag(result?: string | null) {
	const upper = String(result || "").toUpperCase();
	if (!upper) return <Tag>-</Tag>;
	if (upper === "SUCCESS" || upper === "OK" || upper === "PASS") return <Tag color="green">成功</Tag>;
	if (upper === "FAIL" || upper === "FAILED" || upper === "ERROR") return <Tag color="red">失败</Tag>;
	if (upper === "RUNNING" || upper === "PENDING") return <Tag color="blue">{upper}</Tag>;
	return <Tag>{result}</Tag>;
}

export function BackupRecoveryTabPanel() {
	const [plans, setPlans] = useState<SecurityBackupPlan[]>([]);
	const [drills, setDrills] = useState<SecurityDisasterRecoveryDrill[]>([]);
	const [loading, setLoading] = useState(false);
	const [forbidden, setForbidden] = useState(false);

	// Plan create/edit modal
	const [planModalOpen, setPlanModalOpen] = useState(false);
	const [editingPlan, setEditingPlan] = useState<SecurityBackupPlan | null>(null);
	const [planSaving, setPlanSaving] = useState(false);
	const [planForm] = Form.useForm<SecurityBackupPlan>();
	const [triggeringPlanId, setTriggeringPlanId] = useState<string | null>(null);

	// Plan runs history modal
	const [runsPlan, setRunsPlan] = useState<SecurityBackupPlan | null>(null);
	const [runs, setRuns] = useState<SecurityBackupRun[]>([]);
	const [runsLoading, setRunsLoading] = useState(false);

	// Drill record modal
	const [drillModalOpen, setDrillModalOpen] = useState(false);
	const [drillSaving, setDrillSaving] = useState(false);
	const [drillForm] = Form.useForm<SecurityDisasterRecoveryDrill>();

	// Markdown report preview modal
	const [reportMarkdown, setReportMarkdown] = useState<string | null>(null);
	const [reportLoading, setReportLoading] = useState(false);

	const loadAll = useCallback(async () => {
		setLoading(true);
		try {
			const [planList, drillList] = await Promise.all([listBackupPlans(true), listDrills(true)]);
			setPlans(Array.isArray(planList) ? planList : []);
			setDrills(Array.isArray(drillList) ? drillList : []);
			setForbidden(false);
		} catch (error: any) {
			if (error?.response?.status === 403) {
				setForbidden(true);
			} else {
				toast.error(error?.message || "加载备份与恢复数据失败");
			}
		} finally {
			setLoading(false);
		}
	}, []);

	useEffect(() => {
		void loadAll();
	}, [loadAll]);

	const openPlanModal = (plan?: SecurityBackupPlan) => {
		setEditingPlan(plan || null);
		if (plan) {
			planForm.setFieldsValue({
				title: plan.title,
				targetKey: plan.targetKey,
				backupType: plan.backupType || "FULL",
				scopeType: plan.scopeType || "FULL_DB",
				cronExpression: plan.cronExpression || plan.schedule || "",
				retentionDays: plan.retentionDays ?? 30,
				storagePath: plan.storagePath || "/var/backups/dts",
				enabled: plan.enabled !== false,
				description: plan.description || "",
				notes: plan.notes || "",
			});
		} else {
			planForm.resetFields();
			planForm.setFieldsValue({
				backupType: "FULL",
				scopeType: "FULL_DB",
				cronExpression: "0 0 2 * * *",
				retentionDays: 30,
				storagePath: "/var/backups/dts",
				enabled: true,
			});
		}
		setPlanModalOpen(true);
	};

	const savePlan = async () => {
		try {
			const values = await planForm.validateFields();
			setPlanSaving(true);
			const payload: SecurityBackupPlan = {
				...values,
				schedule: values.cronExpression || values.schedule,
			};
			if (editingPlan?.id) {
				await updateBackupPlan(editingPlan.id, payload);
				toast.success("备份策略已更新");
			} else {
				await createBackupPlan(payload);
				toast.success("备份策略已创建");
			}
			setPlanModalOpen(false);
			await loadAll();
		} catch (error: any) {
			if (error?.errorFields) return;
			toast.error(error?.message || "保存备份策略失败");
		} finally {
			setPlanSaving(false);
		}
	};

	const removePlan = async (id?: string) => {
		if (!id) return;
		try {
			await deleteBackupPlan(id);
			toast.success("已删除备份策略");
			await loadAll();
		} catch (error: any) {
			toast.error(error?.message || "删除备份策略失败");
		}
	};

	const handleTriggerPlan = async (plan: SecurityBackupPlan) => {
		if (!plan.id) return;
		setTriggeringPlanId(plan.id);
		try {
			const run = await triggerBackupPlan(plan.id);
			toast.success(`已触发备份策略「${plan.title}」，结果：${run?.result || "SUCCESS"}`);
			await loadAll();
		} catch (error: any) {
			toast.error(error?.message || "触发备份失败");
		} finally {
			setTriggeringPlanId(null);
		}
	};

	const openRunsModal = async (plan: SecurityBackupPlan) => {
		if (!plan.id) return;
		setRunsPlan(plan);
		setRuns([]);
		setRunsLoading(true);
		try {
			const list = await listBackupPlanRuns(plan.id);
			setRuns(Array.isArray(list) ? list : []);
		} catch (error: any) {
			toast.error(error?.message || "加载备份运行记录失败");
		} finally {
			setRunsLoading(false);
		}
	};

	const openDrillModal = () => {
		drillForm.resetFields();
		drillForm.setFieldsValue({
			drillDate: todayDateText(),
			result: "SUCCESS",
			rpoMinutes: 15,
			rtoMinutes: 30,
		});
		setDrillModalOpen(true);
	};

	const saveDrill = async () => {
		try {
			const values = await drillForm.validateFields();
			setDrillSaving(true);
			await recordDrill(values);
			toast.success("灾备演练记录已保存");
			setDrillModalOpen(false);
			await loadAll();
		} catch (error: any) {
			if (error?.errorFields) return;
			toast.error(error?.message || "保存演练记录失败");
		} finally {
			setDrillSaving(false);
		}
	};

	const handleExportReport = async () => {
		setReportLoading(true);
		try {
			const report = await getBackupReport();
			const md = String(report?.markdown || "# 备份恢复与灾备演练报告\n\n（暂无内容）");
			setReportMarkdown(md);
			downloadMarkdownFile(`backup-dr-report-${todayDateText()}.md`, md);
			toast.success("已导出备份恢复与灾备演练 Markdown 报告");
		} catch (error: any) {
			toast.error(error?.message || "导出报告失败");
		} finally {
			setReportLoading(false);
		}
	};

	if (forbidden) {
		return (
			<Alert
				type="warning"
				showIcon
				message="当前账号暂无备份与恢复管理权限"
				description="备份策略管理、手动触发与灾备演练记录需要院级管理员角色权限。"
			/>
		);
	}

	const planColumns: ColumnsType<SecurityBackupPlan> = [
		{
			title: "策略名称",
			dataIndex: "title",
			width: 170,
			render: (v: string, row) => (
				<Space size={4}>
					<span>{v || "-"}</span>
					<Tag color={row.enabled !== false ? "green" : "default"}>{row.enabled !== false ? "启用" : "停用"}</Tag>
				</Space>
			),
		},
		{ title: "目标标识", dataIndex: "targetKey", width: 130 },
		{
			title: "备份类型",
			dataIndex: "backupType",
			width: 110,
			render: (v?: string) => (
				<Tag color={v === "INCREMENTAL" ? "cyan" : "blue"}>{v === "INCREMENTAL" ? "增量" : "全量"}</Tag>
			),
		},
		{ title: "范围", dataIndex: "scopeType", width: 100, render: (v?: string) => <Tag>{v || "FULL_DB"}</Tag> },
		{
			title: "调度 Cron",
			key: "cron",
			width: 140,
			render: (_: unknown, row) => row.cronExpression || row.schedule || "-",
		},
		{
			title: "保留天数",
			dataIndex: "retentionDays",
			width: 90,
			render: (v?: number | null) => (v != null ? `${v} 天` : "-"),
		},
		{ title: "存储路径", dataIndex: "storagePath", width: 170, ellipsis: true, render: (v) => v || "-" },
		{ title: "最近执行", dataIndex: "lastRunAt", width: 160, render: (v) => formatTime(v) },
		{ title: "最近结果", dataIndex: "lastResult", width: 90, render: (v) => resultTag(v) },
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
						icon={<PlayCircleOutlined />}
						loading={triggeringPlanId === row.id}
						onClick={() => void handleTriggerPlan(row)}
					>
						触发
					</Button>
					<Button size="small" onClick={() => void openRunsModal(row)}>
						历史
					</Button>
					<Button size="small" onClick={() => openPlanModal(row)}>
						编辑
					</Button>
					<Popconfirm title="确认删除该备份策略？" onConfirm={() => void removePlan(row.id)}>
						<Button size="small" danger>
							删除
						</Button>
					</Popconfirm>
				</Space>
			),
		},
	];

	const drillColumns: ColumnsType<SecurityDisasterRecoveryDrill> = [
		{ title: "演练日期", dataIndex: "drillDate", width: 120, render: (v) => v || "-" },
		{ title: "演练场景", dataIndex: "scenario", width: 220, ellipsis: true },
		{ title: "目标标识", dataIndex: "targetKey", width: 120, render: (v) => v || "-" },
		{ title: "演练结果", dataIndex: "result", width: 90, render: (v) => resultTag(v) },
		{
			title: "RPO",
			dataIndex: "rpoMinutes",
			width: 90,
			render: (v?: number | null) => (v != null ? `${v} 分钟` : "-"),
		},
		{
			title: "RTO",
			dataIndex: "rtoMinutes",
			width: 90,
			render: (v?: number | null) => (v != null ? `${v} 分钟` : "-"),
		},
		{ title: "演练摘要", dataIndex: "summary", ellipsis: true, render: (v) => v || "-" },
		{ title: "佐证路径", dataIndex: "evidenceUri", width: 170, ellipsis: true, render: (v) => v || "-" },
	];

	return (
		<div className="space-y-4">
			<div className="flex flex-wrap items-center justify-between gap-2">
				<span className="text-sm text-slate-600">管理平台数据库与资产配置的全量/增量备份计划及灾备恢复演练记录。</span>
				<Space wrap>
					<Button icon={<DownloadOutlined />} loading={reportLoading} onClick={() => void handleExportReport()}>
						导出 Markdown 报告
					</Button>
					<Button loading={loading} onClick={() => void loadAll()}>
						刷新
					</Button>
				</Space>
			</div>

			<Card
				size="small"
				title="备份策略清单"
				extra={
					<Button size="small" type="primary" icon={<PlusOutlined />} onClick={() => openPlanModal()}>
						新建备份策略
					</Button>
				}
			>
				<CompactTable<SecurityBackupPlan>
					rowKey={(row, idx) => row.id || `plan-${idx}`}
					columns={planColumns}
					dataSource={plans}
					loading={loading}
					scroll={{ x: 1320 }}
					pagination={{ pageSize: 8 }}
				/>
			</Card>

			<Card
				size="small"
				title="灾备恢复演练记录"
				extra={
					<Button size="small" type="primary" icon={<PlusOutlined />} onClick={openDrillModal}>
						登记演练记录
					</Button>
				}
			>
				<CompactTable<SecurityDisasterRecoveryDrill>
					rowKey={(row, idx) => row.id || `drill-${idx}`}
					columns={drillColumns}
					dataSource={drills}
					loading={loading}
					scroll={{ x: 1000 }}
					pagination={{ pageSize: 8 }}
				/>
			</Card>

			<Modal
				open={planModalOpen}
				title={editingPlan ? "编辑备份策略" : "新建备份策略"}
				onCancel={() => {
					if (!planSaving) setPlanModalOpen(false);
				}}
				onOk={() => void savePlan()}
				okText="保存"
				confirmLoading={planSaving}
				width={640}
				destroyOnClose
			>
				<Form form={planForm} layout="vertical">
					<div className="grid gap-3 md:grid-cols-2">
						<Form.Item label="策略名称" name="title" rules={[{ required: true, message: "请输入策略名称" }]}>
							<Input placeholder="例如：核心业务库每日全量备份" />
						</Form.Item>
						<Form.Item label="目标标识 (targetKey)" name="targetKey" rules={[{ required: true, message: "请输入目标标识" }]}>
							<Input placeholder="例如：dts-platform-pg" />
						</Form.Item>
					</div>
					<div className="grid gap-3 md:grid-cols-2">
						<Form.Item label="备份类型" name="backupType" rules={[{ required: true }]}>
							<Select options={BACKUP_TYPE_OPTIONS} />
						</Form.Item>
						<Form.Item label="备份范围" name="scopeType" rules={[{ required: true }]}>
							<Select options={SCOPE_TYPE_OPTIONS} />
						</Form.Item>
					</div>
					<div className="grid gap-3 md:grid-cols-2">
						<Form.Item label="Cron 调度表达式" name="cronExpression">
							<Input placeholder="例如：0 0 2 * * *" />
						</Form.Item>
						<Form.Item label="保留天数" name="retentionDays">
							<InputNumber min={1} max={3650} style={{ width: "100%" }} />
						</Form.Item>
					</div>
					<Form.Item label="存储路径" name="storagePath">
						<Input placeholder="例如：/var/backups/dts" />
					</Form.Item>
					<Form.Item label="策略说明" name="description">
						<Input.TextArea rows={2} placeholder="可选描述" />
					</Form.Item>
					<Form.Item label="启用策略" name="enabled" valuePropName="checked">
						<Switch />
					</Form.Item>
				</Form>
			</Modal>

			<Modal
				open={Boolean(runsPlan)}
				title={runsPlan ? `备份运行历史：${runsPlan.title}` : "备份运行历史"}
				footer={<Button onClick={() => setRunsPlan(null)}>关闭</Button>}
				onCancel={() => setRunsPlan(null)}
				width={860}
			>
				<CompactTable<SecurityBackupRun>
					rowKey="id"
					loading={runsLoading}
					dataSource={runs}
					pagination={{ pageSize: 8 }}
					columns={[
						{ title: "结果", dataIndex: "result", width: 90, render: (v) => resultTag(v) },
						{ title: "开始时间", dataIndex: "startedAt", width: 165, render: (v) => formatTime(v) },
						{ title: "完成时间", dataIndex: "finishedAt", width: 165, render: (v) => formatTime(v) },
						{ title: "制品路径", dataIndex: "artifactUri", width: 220, ellipsis: true, render: (v) => v || "-" },
						{ title: "摘要", dataIndex: "summary", ellipsis: true, render: (v) => v || "-" },
					]}
				/>
			</Modal>

			<Modal
				open={drillModalOpen}
				title="登记灾备恢复演练记录"
				onCancel={() => {
					if (!drillSaving) setDrillModalOpen(false);
				}}
				onOk={() => void saveDrill()}
				okText="保存演练记录"
				confirmLoading={drillSaving}
				width={600}
				destroyOnClose
			>
				<Form form={drillForm} layout="vertical">
					<div className="grid gap-3 md:grid-cols-2">
						<Form.Item
							label="演练日期 (YYYY-MM-DD)"
							name="drillDate"
							rules={[{ required: true, message: "请输入演练日期" }]}
						>
							<Input placeholder="YYYY-MM-DD" />
						</Form.Item>
						<Form.Item label="目标标识" name="targetKey">
							<Input placeholder="例如：dts-platform-pg" />
						</Form.Item>
					</div>
					<Form.Item label="演练场景" name="scenario" rules={[{ required: true, message: "请输入演练场景" }]}>
						<Input placeholder="例如：核心元数据主库故障切换与备份恢复" />
					</Form.Item>
					<div className="grid gap-3 md:grid-cols-3">
						<Form.Item label="演练结果" name="result" rules={[{ required: true }]}>
							<Select options={RESULT_OPTIONS} />
						</Form.Item>
						<Form.Item label="RPO（分钟）" name="rpoMinutes">
							<InputNumber min={0} max={10000} style={{ width: "100%" }} />
						</Form.Item>
						<Form.Item label="RTO（分钟）" name="rtoMinutes">
							<InputNumber min={0} max={10000} style={{ width: "100%" }} />
						</Form.Item>
					</div>
					<Form.Item label="演练摘要" name="summary">
						<Input.TextArea rows={2} placeholder="演练步骤与验证结论" />
					</Form.Item>
					<Form.Item label="佐证路径" name="evidenceUri">
						<Input placeholder="例如：/var/backups/drills/2026-12-01.log" />
					</Form.Item>
				</Form>
			</Modal>

			<Modal
				open={Boolean(reportMarkdown)}
				title="备份恢复与灾备演练报告预览"
				onCancel={() => setReportMarkdown(null)}
				footer={
					<Space>
						<Button
							type="primary"
							onClick={() => {
								if (reportMarkdown) {
									downloadMarkdownFile(`backup-dr-report-${todayDateText()}.md`, reportMarkdown);
								}
							}}
						>
							再次下载 .md
						</Button>
						<Button onClick={() => setReportMarkdown(null)}>关闭</Button>
					</Space>
				}
				width={760}
			>
				<pre className="max-h-96 overflow-auto rounded border border-slate-200 bg-slate-50 p-3 text-xs whitespace-pre-wrap">
					{reportMarkdown}
				</pre>
			</Modal>
		</div>
	);
}
