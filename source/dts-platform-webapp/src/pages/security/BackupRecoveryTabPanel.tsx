import {
	DownloadOutlined,
	PlayCircleOutlined,
	PlusOutlined,
	RedoOutlined,
	SafetyCertificateOutlined,
} from "@ant-design/icons";
import {
	Alert,
	Button,
	Card,
	Descriptions,
	Form,
	Input,
	InputNumber,
	Modal,
	Popconfirm,
	Select,
	Space,
	Switch,
	Tag,
	Tooltip,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useState } from "react";
import { toast } from "sonner";
import {
	type BackupChainNodeResult,
	type BackupTableVerifyItem,
	type BackupVerifyRestoreResult,
	createBackupPlan,
	deleteBackupPlan,
	getBackupReport,
	listBackupPlanRuns,
	listBackupPlans,
	listDrills,
	recordDrill,
	restoreBackupRun,
	type SecurityBackupPlan,
	type SecurityBackupRun,
	type SecurityDisasterRecoveryDrill,
	triggerBackupPlan,
	updateBackupPlan,
	verifyBackupRun,
} from "@/api/securityExtendedApi";
import { CompactTable } from "@/components/table";
import { formatTime } from "@/utils/textUtils";

type ParsedRunDetails = {
	checksum?: string;
	artifactSizeBytes?: number;
	engine?: string;
	effectiveMode?: string;
	tableCount?: number;
	totalRows?: number;
	parentRunId?: string;
	storageFallbackUsed?: boolean;
	notes?: string;
	errorMessage?: string;
};

function parseRunDetails(run: SecurityBackupRun): ParsedRunDetails {
	const result: ParsedRunDetails = {};
	if (run.checksum) {
		result.checksum = String(run.checksum).trim();
	}
	if (!run.detailsJson) {
		return result;
	}
	try {
		const raw = JSON.parse(run.detailsJson) as Record<string, unknown>;
		if (raw && typeof raw === "object") {
			const sha = raw.sha256 || raw.checksum;
			if (typeof sha === "string" && sha.trim()) {
				result.checksum = sha.trim();
			}
			if (typeof raw.artifactSizeBytes === "number" && Number.isFinite(raw.artifactSizeBytes)) {
				result.artifactSizeBytes = raw.artifactSizeBytes;
			}
			if (typeof raw.engine === "string" && raw.engine.trim()) {
				result.engine = raw.engine.trim();
			}
			if (typeof raw.effectiveMode === "string" && raw.effectiveMode.trim()) {
				result.effectiveMode = raw.effectiveMode.trim();
			}
			if (typeof raw.tableCount === "number" && Number.isFinite(raw.tableCount)) {
				result.tableCount = raw.tableCount;
			}
			if (typeof raw.totalRows === "number" && Number.isFinite(raw.totalRows)) {
				result.totalRows = raw.totalRows;
			}
			if (typeof raw.parentRunId === "string" && raw.parentRunId.trim()) {
				result.parentRunId = raw.parentRunId.trim();
			}
			if (typeof raw.storageFallbackUsed === "boolean") {
				result.storageFallbackUsed = raw.storageFallbackUsed;
			}
			if (typeof raw.notes === "string" && raw.notes.trim()) {
				result.notes = raw.notes.trim();
			}
			if (typeof raw.errorMessage === "string" && raw.errorMessage.trim()) {
				result.errorMessage = raw.errorMessage.trim();
			}
		}
	} catch {
		// ignore malformed detailsJson
	}
	return result;
}

function formatBytes(bytes?: number | null): string {
	if (bytes == null || !Number.isFinite(bytes) || bytes < 0) return "-";
	if (bytes < 1024) return `${bytes} B`;
	if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
	if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
	return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

function shortChecksum(checksum?: string | null): string {
	if (!checksum) return "-";
	const trimmed = String(checksum).trim();
	return trimmed.length > 12 ? `${trimmed.slice(0, 12)}...` : trimmed;
}

function tableStatusTag(status?: string | null) {
	const upper = String(status || "").toUpperCase();
	if (upper === "RESTORED") {
		return <Tag color="green">已回放恢复</Tag>;
	}
	if (upper === "COMPATIBLE" || upper === "READY_FOR_RESTORE") {
		return <Tag color="green">{upper === "COMPATIBLE" ? "结构兼容" : "可恢复"}</Tag>;
	}
	if (upper === "TABLE_MISSING") {
		return <Tag color="red">目标表缺失</Tag>;
	}
	if (upper === "COLUMN_MISMATCH") {
		return <Tag color="orange">列结构差异</Tag>;
	}
	return <Tag>{status || "-"}</Tag>;
}

const ISOLATED_SCHEMA_PATTERN = /^[a-z_][a-z0-9_]{0,62}$/;

function resolveRestoreMode(result?: BackupVerifyRestoreResult | null): "VERIFY_ONLY" | "ISOLATED_RESTORE" | "EXTERNAL_CLI_GUIDANCE" {
	const explicit = String(result?.restoreMode || "")
		.trim()
		.toUpperCase();
	if (explicit === "ISOLATED_RESTORE" || explicit === "EXTERNAL_CLI_GUIDANCE" || explicit === "VERIFY_ONLY") {
		return explicit;
	}
	return result?.dryRun === false && result?.restored ? "ISOLATED_RESTORE" : "VERIFY_ONLY";
}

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
	const [verifyingRunId, setVerifyingRunId] = useState<string | null>(null);
	const [restoringRunId, setRestoringRunId] = useState<string | null>(null);
	const [verifyModalTitle, setVerifyModalTitle] = useState<string>("备份制品校验结果");
	const [verifyResult, setVerifyResult] = useState<BackupVerifyRestoreResult | null>(null);
	const [isolatedRestoreRunId, setIsolatedRestoreRunId] = useState<string | null>(null);
	const [isolatedTargetSchema, setIsolatedTargetSchema] = useState<string>("");
	const [isolatedSchemaError, setIsolatedSchemaError] = useState<string>("");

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
			const res = String(run?.result || "").toUpperCase();
			if (res === "SUCCESS") {
				toast.success(`备份策略「${plan.title}」执行成功`);
			} else {
				toast.error(`备份策略「${plan.title}」执行失败：${run?.summary || res || "FAILED"}`);
			}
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

	const handleVerifyRun = async (run: SecurityBackupRun) => {
		if (!run.id) return;
		setVerifyingRunId(run.id);
		try {
			const res = await verifyBackupRun(run.id);
			setVerifyModalTitle("备份制品完整性校验结果");
			setVerifyResult(res);
			toast.success(res?.message || "备份制品 SHA-256 校验通过");
		} catch (error: any) {
			toast.error(error?.message || "备份制品校验失败");
		} finally {
			setVerifyingRunId(null);
		}
	};

	const openIsolatedRestoreModal = (runId: string) => {
		setIsolatedRestoreRunId(runId);
		setIsolatedTargetSchema("");
		setIsolatedSchemaError("");
	};

	const handleRestoreRun = async (runId: string, dryRun = true, targetSchema?: string): Promise<boolean> => {
		if (!runId) return false;
		setRestoringRunId(runId);
		try {
			const res = await restoreBackupRun(runId, dryRun, targetSchema);
			const mode = resolveRestoreMode(res);
			if (mode === "ISOLATED_RESTORE") {
				setVerifyModalTitle("备份隔离 Schema 恢复结果（ISOLATED_RESTORE）");
			} else if (mode === "EXTERNAL_CLI_GUIDANCE") {
				setVerifyModalTitle("外部归档校验与恢复指引（EXTERNAL_CLI_GUIDANCE）");
			} else {
				setVerifyModalTitle("备份恢复预演校验结果（VERIFY_ONLY，只读）");
			}
			setVerifyResult(res);
			if (mode === "ISOLATED_RESTORE" && res?.verified) {
				toast.success(
					`隔离 Schema 恢复完成（目标 Schema：${res.isolatedSchema || "-"}，回放表 ${res.replayedTables ?? res.tableCount ?? 0} 张，最终恢复 ${res.restoredRows ?? res.totalRows ?? 0} 行），已自动登记灾备演练记录`,
				);
			} else if (res?.verified && res?.schemaCompatible !== false) {
				toast.success(
					mode === "EXTERNAL_CLI_GUIDANCE"
						? "外部归档校验通过，请按恢复指引执行命令行恢复，已自动登记灾备演练记录"
						: "预演校验通过（VERIFY_ONLY，只读），已自动登记灾备演练记录",
				);
			} else {
				toast.warning(res?.message || "恢复校验完成，存在结构差异请核查");
			}
			await loadAll();
			return true;
		} catch (error: any) {
			toast.error(error?.message || (dryRun ? "恢复预演校验失败" : "执行隔离 Schema 恢复失败"));
			return false;
		} finally {
			setRestoringRunId(null);
		}
	};

	const handleConfirmIsolatedRestore = async () => {
		if (!isolatedRestoreRunId) return;
		const trimmed = isolatedTargetSchema.trim();
		if (trimmed) {
			if (!ISOLATED_SCHEMA_PATTERN.test(trimmed)) {
				setIsolatedSchemaError("目标 Schema 仅允许小写字母、数字和下划线，且以字母或下划线开头（最长 63 字符）");
				return;
			}
			if (trimmed === "public" || trimmed === "information_schema" || trimmed.startsWith("pg_")) {
				setIsolatedSchemaError("禁止将隔离恢复目标 Schema 指向生产默认 Schema（public）或系统 Schema");
				return;
			}
		}
		setIsolatedSchemaError("");
		const ok = await handleRestoreRun(isolatedRestoreRunId, false, trimmed || undefined);
		if (ok) {
			setIsolatedRestoreRunId(null);
			setIsolatedTargetSchema("");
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
				width={1160}
			>
				<CompactTable<SecurityBackupRun>
					rowKey="id"
					loading={runsLoading}
					dataSource={runs}
					scroll={{ x: 1100 }}
					pagination={{ pageSize: 8 }}
					columns={[
						{ title: "结果", dataIndex: "result", width: 80, render: (v) => resultTag(v) },
						{ title: "开始时间", dataIndex: "startedAt", width: 155, render: (v) => formatTime(v) },
						{ title: "完成时间", dataIndex: "finishedAt", width: 155, render: (v) => formatTime(v) },
						{
							title: "校验和 (SHA-256)",
							key: "checksum",
							width: 145,
							render: (_: unknown, row) => {
								const details = parseRunDetails(row);
								if (!details.checksum) return "-";
								return (
									<Tooltip title={details.checksum}>
										<code className="rounded bg-slate-100 px-1.5 py-0.5 text-xs text-slate-700">
											{shortChecksum(details.checksum)}
										</code>
									</Tooltip>
								);
							},
						},
						{
							title: "文件大小",
							key: "artifactSizeBytes",
							width: 95,
							render: (_: unknown, row) => formatBytes(parseRunDetails(row).artifactSizeBytes),
						},
						{
							title: "制品路径",
							dataIndex: "artifactUri",
							width: 190,
							ellipsis: true,
							render: (v?: string | null) =>
								v ? (
									<Tooltip title={v}>
										<span>{v}</span>
									</Tooltip>
								) : (
									"-"
								),
						},
						{
							title: "执行详情",
							key: "details",
							width: 240,
							render: (_: unknown, row) => {
								const d = parseRunDetails(row);
								return (
									<div className="space-y-1">
										<Space size={4} wrap>
											{d.engine ? <Tag color="geekblue">{d.engine}</Tag> : null}
											{d.effectiveMode ? (
												<Tag color={d.effectiveMode === "INCREMENTAL" ? "cyan" : "blue"}>{d.effectiveMode}</Tag>
											) : null}
											{d.tableCount != null && d.totalRows != null ? (
												<Tag>{`${d.tableCount} 表 / ${d.totalRows} 行`}</Tag>
											) : null}
										</Space>
										{row.summary ? (
											<Tooltip title={row.summary}>
												<div className="truncate text-xs text-slate-500">{row.summary}</div>
											</Tooltip>
										) : null}
									</div>
								);
							},
						},
						{
							title: "操作",
							key: "runActions",
							width: 265,
							fixed: "right",
							render: (_: unknown, row) => {
								const isSuccess = String(row.result || "").toUpperCase() === "SUCCESS";
								if (!isSuccess) {
									return <span className="text-xs text-slate-400">-</span>;
								}
								const d = parseRunDetails(row);
								const supportsIsolatedRestore = !d.engine || d.engine === "JDBC_SNAPSHOT";
								return (
									<Space size={4} wrap>
										<Button
											size="small"
											icon={<SafetyCertificateOutlined />}
											loading={verifyingRunId === row.id}
											disabled={restoringRunId === row.id}
											onClick={() => void handleVerifyRun(row)}
										>
											校验制品
										</Button>
										<Tooltip title="预演校验 (VERIFY_ONLY，只读，不写入数据库)">
											<Button
												size="small"
												type="primary"
												ghost
												icon={<RedoOutlined />}
												loading={restoringRunId === row.id}
												disabled={verifyingRunId === row.id}
												onClick={() => void handleRestoreRun(row.id, true)}
											>
												预演校验
											</Button>
										</Tooltip>
										{supportsIsolatedRestore ? (
											<Tooltip title="执行隔离 Schema 恢复 (ISOLATED_RESTORE，写入隔离 Schema)">
												<Button
													size="small"
													loading={restoringRunId === row.id}
													disabled={verifyingRunId === row.id}
													onClick={() => openIsolatedRestoreModal(row.id)}
												>
													隔离恢复
												</Button>
											</Tooltip>
										) : null}
									</Space>
								);
							},
						},
					]}
				/>
			</Modal>

			<Modal
				open={Boolean(verifyResult)}
				title={verifyModalTitle}
				onCancel={() => setVerifyResult(null)}
				width={900}
				footer={
					<Space>
						{verifyResult?.runId &&
						verifyResult.artifactFormat === "DTS_JDBC_SNAPSHOT" &&
						resolveRestoreMode(verifyResult) === "VERIFY_ONLY" ? (
							<Button
								type="primary"
								ghost
								icon={<RedoOutlined />}
								loading={restoringRunId === verifyResult.runId}
								onClick={() => openIsolatedRestoreModal(verifyResult.runId)}
							>
								执行隔离 Schema 恢复
							</Button>
						) : null}
						<Button type="primary" onClick={() => setVerifyResult(null)}>
							关闭
						</Button>
					</Space>
				}
			>
				{verifyResult ? (() => {
					const restoreMode = resolveRestoreMode(verifyResult);
					const isIsolatedRestore = restoreMode === "ISOLATED_RESTORE";
					return (
					<div className="space-y-4">
						<Alert
							type={verifyResult.verified && verifyResult.schemaCompatible !== false ? "success" : "warning"}
							showIcon
							message={verifyResult.message || (verifyResult.verified ? "校验通过" : "校验存在告警")}
						/>

						<Descriptions bordered size="small" column={2}>
							<Descriptions.Item label="恢复模式">
								{isIsolatedRestore ? (
									<Tag color="purple">执行隔离 Schema 恢复 (ISOLATED_RESTORE，写入隔离 Schema)</Tag>
								) : restoreMode === "EXTERNAL_CLI_GUIDANCE" ? (
									<Tag color="gold">外部归档校验与恢复指引 (EXTERNAL_CLI_GUIDANCE，只读)</Tag>
								) : (
									<Tag color="blue">预演校验 (VERIFY_ONLY，只读)</Tag>
								)}
							</Descriptions.Item>
							<Descriptions.Item label="制品格式">
								<Space size={4}>
									<Tag>{verifyResult.artifactFormat || "-"}</Tag>
									{verifyResult.effectiveMode ? <Tag color="cyan">{verifyResult.effectiveMode}</Tag> : null}
								</Space>
							</Descriptions.Item>
							{isIsolatedRestore || verifyResult.isolatedSchema ? (
								<Descriptions.Item label="隔离目标 Schema">
									<code className="rounded bg-slate-100 px-1.5 py-0.5 text-xs text-purple-700">
										{verifyResult.isolatedSchema || "-"}
									</code>
								</Descriptions.Item>
							) : null}
							{isIsolatedRestore ? (
								<Descriptions.Item label="回放统计">
									{`回放表 ${verifyResult.replayedTables ?? verifyResult.tableCount ?? 0} 张 / 回放写入 ${verifyResult.replayedRows ?? 0} 行 / 回放删除 ${verifyResult.deletedRowsReplayed ?? 0} 行 / 最终恢复 ${verifyResult.restoredRows ?? verifyResult.totalRows ?? 0} 行`}
								</Descriptions.Item>
							) : null}
							<Descriptions.Item label="增量链深度">{`${verifyResult.chainDepth ?? 1} 节点`}</Descriptions.Item>
							<Descriptions.Item label="文件大小">{formatBytes(verifyResult.fileSizeBytes)}</Descriptions.Item>
							<Descriptions.Item label="表 / 行统计">
								{`${verifyResult.tableCount ?? 0} 张表 / ${verifyResult.totalRows ?? 0} 行`}
							</Descriptions.Item>
							<Descriptions.Item label="演练留痕">
								{verifyResult.drillRecorded ? (
									<Tag color="green">已登记灾备演练记录</Tag>
								) : (
									<Tag>仅校验（未新增演练记录）</Tag>
								)}
							</Descriptions.Item>
							<Descriptions.Item label="SHA-256 校验和" span={2}>
								<Space size={6} wrap>
									<code className="break-all rounded bg-slate-100 px-1.5 py-0.5 text-xs">
										{verifyResult.checksum || "-"}
									</code>
									{verifyResult.checksumMatched ? <Tag color="green">逐字一致</Tag> : null}
								</Space>
							</Descriptions.Item>
							<Descriptions.Item label="制品路径" span={2}>
								<span className="break-all text-xs">{verifyResult.artifactUri || "-"}</span>
							</Descriptions.Item>
						</Descriptions>

						{verifyResult.restoreCommand ? (
							<div className="space-y-2">
								<Alert
									type="info"
									showIcon
									message="外部二进制归档恢复指引"
									description={verifyResult.restoreGuidance || "请在具备数据库客户端工具的运维节点执行以下命令："}
								/>
								<pre className="overflow-auto rounded border border-slate-200 bg-slate-50 p-2.5 text-xs">
									{verifyResult.restoreCommand}
								</pre>
							</div>
						) : null}

						{Array.isArray(verifyResult.chain) && verifyResult.chain.length > 0 ? (
							<div>
								<div className="mb-1.5 text-xs font-medium text-slate-600">
									已校验备份链节点（{verifyResult.chain.length}）
								</div>
								<CompactTable<BackupChainNodeResult>
									rowKey={(row, idx) => row.runId || `chain-${idx}`}
									dataSource={verifyResult.chain}
									pagination={false}
									columns={[
										{
											title: "顺序",
											key: "seq",
											width: 60,
											render: (_: unknown, _r, idx) => `#${idx + 1}`,
										},
										{
											title: "模式",
											dataIndex: "effectiveMode",
											width: 120,
											render: (v?: string | null) => <Tag>{v || "FULL"}</Tag>,
										},
										{
											title: "SHA-256",
											dataIndex: "checksum",
											width: 150,
											render: (v?: string | null) =>
												v ? (
													<Tooltip title={v}>
														<code className="text-xs">{shortChecksum(v)}</code>
													</Tooltip>
												) : (
													"-"
												),
										},
										{
											title: "大小",
											dataIndex: "fileSizeBytes",
											width: 95,
											render: (v?: number | null) => formatBytes(v),
										},
										{
											title: "表 / 行",
											key: "counts",
											width: 120,
											render: (_: unknown, r) => `${r.tableCount ?? 0} 表 / ${r.rowCount ?? 0} 行`,
										},
										{
											title: "校验",
											dataIndex: "checksumMatched",
											width: 85,
											render: (v?: boolean) => (v ? <Tag color="green">通过</Tag> : <Tag color="red">异常</Tag>),
										},
									]}
								/>
							</div>
						) : null}

						{Array.isArray(verifyResult.tables) && verifyResult.tables.length > 0 ? (
							<div>
								<div className="mb-1.5 text-xs font-medium text-slate-600">
									{isIsolatedRestore
										? `隔离 Schema 回放库表统计（${verifyResult.tables.length} 张表）`
										: `快照库表预演统计（${verifyResult.tables.length} 张表）`}
								</div>
								<CompactTable<BackupTableVerifyItem>
									rowKey={(row, idx) => `${row.schema || "public"}.${row.table}-${idx}`}
									dataSource={verifyResult.tables}
									pagination={{ pageSize: 6 }}
									columns={[
										{
											title: "库表",
											key: "fullTable",
											render: (_: unknown, r) =>
												r.isolatedSchema && r.isolatedTable
													? `${r.isolatedSchema}.${r.isolatedTable}`
													: `${r.schema || "public"}.${r.table}`,
										},
										{
											title: "导出方式",
											dataIndex: "filterMode",
											width: 145,
											render: (v?: string | null) => <Tag>{v || "FULL"}</Tag>,
										},
										{ title: "列数", dataIndex: "columnCount", width: 75, render: (v) => v ?? "-" },
										...(isIsolatedRestore
											? [
													{
														title: "回放写入 / 删除",
														key: "replayDelta",
														width: 135,
														render: (_: unknown, r: BackupTableVerifyItem) =>
															`${r.replayedRows ?? 0} / ${r.deletedRowsReplayed ?? 0}`,
													},
												]
											: []),
										{
											title: isIsolatedRestore ? "最终恢复行数" : "待恢复行数",
											dataIndex: "rowCount",
											width: 115,
										},
										{
											title: "状态",
											dataIndex: "status",
											width: 110,
											render: (v?: string | null) => tableStatusTag(v),
										},
									]}
								/>
							</div>
						) : null}
					</div>
					);
				})() : null}
			</Modal>

			<Modal
				open={Boolean(isolatedRestoreRunId)}
				title="确认执行隔离 Schema 恢复（ISOLATED_RESTORE）"
				onCancel={() => {
					if (!restoringRunId) {
						setIsolatedRestoreRunId(null);
						setIsolatedTargetSchema("");
						setIsolatedSchemaError("");
					}
				}}
				onOk={() => void handleConfirmIsolatedRestore()}
				okText="确认写入隔离 Schema"
				cancelText="取消"
				confirmLoading={Boolean(isolatedRestoreRunId && restoringRunId === isolatedRestoreRunId)}
				width={560}
				destroyOnClose
			>
				<div className="space-y-3">
					<Alert
						type="warning"
						showIcon
						message="此操作将执行真实事务回放并写入隔离 Schema"
						description="系统将把该备份及完整增量链事务性回放写入目标隔离 Schema（不会修改生产 public Schema），并在完成后自动登记灾备演练记录。"
					/>
					<div className="space-y-1.5">
						<div className="text-sm font-medium text-slate-700">目标隔离 Schema（可选）</div>
						<Input
							value={isolatedTargetSchema}
							onChange={(event) => {
								setIsolatedTargetSchema(event.target.value);
								if (isolatedSchemaError) setIsolatedSchemaError("");
							}}
							placeholder="留空自动生成 dts_restore_<runId前缀>，例如 dts_restore_drill_01"
							maxLength={63}
							disabled={Boolean(isolatedRestoreRunId && restoringRunId === isolatedRestoreRunId)}
						/>
						<div className="text-xs text-slate-500">
							仅支持小写字母、数字和下划线且以字母或下划线开头，禁止填写 public 或系统 Schema。
						</div>
						{isolatedSchemaError ? <Alert type="error" showIcon message={isolatedSchemaError} /> : null}
					</div>
				</div>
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
