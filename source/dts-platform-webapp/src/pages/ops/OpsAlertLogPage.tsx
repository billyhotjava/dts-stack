import { useCallback, useEffect, useMemo, useState } from "react";
import {
	Button,
	Card,
	Form,
	Input,
	InputNumber,
	Select,
	Space,
	Switch,
	Tabs,
	Tag,
	Typography,
	message,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import { useNavigate, useSearchParams } from "react-router";
import apiClient from "@/api/apiClient";
import { PageHeader } from "@/components/page-header";
import opsService, { type OpsAlert } from "@/api/services/opsService";
import { actionColumn, appendDetailAction, CompactTable, RecordDetailDrawer } from "@/components/table";
import { formatTime } from "@/utils/textUtils";
import { OpsStructuredAuditLogPanel } from "./OpsStructuredAuditLogPanel";

const { Text } = Typography;

type OpsAlertRule = {
	id: string;
	name: string;
	metricType: string;
	targetFilter?: string | null;
	operator: string;
	thresholdValue: number;
	windowMinutes: number;
	severity: string;
	enabled: boolean;
	ownerLogin?: string | null;
	createdBy?: string | null;
	createdAt?: string;
	updatedAt?: string;
};

type OpsAlertEvent = {
	id: string;
	ruleId?: string | null;
	ruleName?: string | null;
	metricType: string;
	severity: string;
	status: string;
	title: string;
	message?: string | null;
	observedValue?: number | null;
	thresholdValue?: number | null;
	occurredAt?: string;
	ackedBy?: string | null;
	ackedAt?: string | null;
	resolvedBy?: string | null;
	resolvedAt?: string | null;
	resolveNote?: string | null;
};

type RuleFormValues = {
	name: string;
	metricType: string;
	targetFilter?: string;
	operator: string;
	thresholdValue: number;
	windowMinutes: number;
	severity: string;
	enabled: boolean;
	ownerLogin?: string;
};

const METRIC_TYPE_OPTIONS = [
	{ label: "任务失败次数", value: "FAILURE_COUNT" },
	{ label: "任务失败率 (%)", value: "FAILURE_RATE" },
	{ label: "任务最大耗时 (ms)", value: "DURATION_MS" },
	{ label: "质量异常次数", value: "QUALITY_FAILURES" },
	{ label: "JVM 堆内存占比 (%)", value: "JVM_MEMORY_PCT" },
	{ label: "CPU 使用率 (%)", value: "CPU_USAGE_PCT" },
	{ label: "磁盘使用率 (%)", value: "DISK_USAGE_PCT" },
	{ label: "磁盘使用率 (DISK_USAGE, %)", value: "DISK_USAGE" },
	{ label: "API 平均延迟 (ms)", value: "API_LATENCY_MS" },
	{ label: "平台 API 5xx 错误率 (%)", value: "API_ERROR_RATE" },
	{ label: "备份失败次数", value: "BACKUP_FAILURE" },
];

const METRIC_TYPE_LABELS: Record<string, string> = {
	FAILURE_COUNT: "任务失败次数",
	FAILURE_RATE: "任务失败率 (%)",
	DURATION_MS: "任务最大耗时 (ms)",
	QUALITY_FAILURES: "质量异常次数",
	JVM_MEMORY_PCT: "JVM 堆内存占比 (%)",
	CPU_USAGE_PCT: "CPU 使用率 (%)",
	DISK_USAGE_PCT: "磁盘使用率 (%)",
	DISK_USAGE: "磁盘使用率 (%)",
	API_LATENCY_MS: "API 平均延迟 (ms)",
	API_ERROR_RATE: "平台 API 5xx 错误率 (%)",
	BACKUP_FAILURE: "备份失败次数",
};

const OPERATOR_OPTIONS = [
	{ label: "大于 (>)", value: "GT" },
	{ label: "大于等于 (>=)", value: "GTE" },
	{ label: "小于 (<)", value: "LT" },
	{ label: "小于等于 (<=)", value: "LTE" },
];

const OPERATOR_SYMBOLS: Record<string, string> = {
	GT: ">",
	GTE: ">=",
	LT: "<",
	LTE: "<=",
};

const SEVERITY_OPTIONS = [
	{ label: "提示 (INFO)", value: "INFO" },
	{ label: "警告 (WARNING)", value: "WARNING" },
	{ label: "严重 (CRITICAL)", value: "CRITICAL" },
];

const SEVERITY_META: Record<string, { label: string; color: string }> = {
	INFO: { label: "提示", color: "blue" },
	WARNING: { label: "警告", color: "orange" },
	CRITICAL: { label: "严重", color: "red" },
};

const EVENT_STATUS_OPTIONS = [
	{ label: "待处理 (OPEN)", value: "OPEN" },
	{ label: "已确认 (ACKED)", value: "ACKED" },
	{ label: "已关闭 (RESOLVED)", value: "RESOLVED" },
];

const EVENT_STATUS_META: Record<string, { label: string; color: string }> = {
	OPEN: { label: "待处理", color: "error" },
	ACKED: { label: "已确认", color: "processing" },
	RESOLVED: { label: "已关闭", color: "success" },
};

export default function OpsAlertLogPage() {
	const navigate = useNavigate();
	const [searchParams, setSearchParams] = useSearchParams();
	const activeTab = searchParams.get("tab") || "events";
	const setActiveTab = (tab: string) => {
		const next = new URLSearchParams(searchParams);
		if (tab && tab !== "events") next.set("tab", tab);
		else next.delete("tab");
		setSearchParams(next, { replace: true });
	};

	// Existing system/quality alerts state (/api/ops/alerts)
	const [alerts, setAlerts] = useState<OpsAlert[]>([]);
	const [loading, setLoading] = useState(false);
	const [detailRow, setDetailRow] = useState<OpsAlert | null>(null);

	// Custom alert events state (/api/ops/alert-events)
	const [events, setEvents] = useState<OpsAlertEvent[]>([]);
	const [eventsLoading, setEventsLoading] = useState(false);
	const [statusFilter, setStatusFilter] = useState<string | undefined>(undefined);
	const [severityFilter, setSeverityFilter] = useState<string | undefined>(undefined);
	const [metricFilter, setMetricFilter] = useState<string | undefined>(undefined);
	const [actionEventId, setActionEventId] = useState<string | null>(null);
	const [resolveTarget, setResolveTarget] = useState<OpsAlertEvent | null>(null);
	const [resolveNote, setResolveNote] = useState("");
	const [resolving, setResolving] = useState(false);

	// Alert rules normal page tab & inline form state (/api/ops/alert-rules)
	const [rules, setRules] = useState<OpsAlertRule[]>([]);
	const [rulesLoading, setRulesLoading] = useState(false);
	const [evaluating, setEvaluating] = useState(false);
	const [ruleEditorOpen, setRuleEditorOpen] = useState(false);
	const [editingRule, setEditingRule] = useState<OpsAlertRule | null>(null);
	const [savingRule, setSavingRule] = useState(false);
	const [togglingRuleId, setTogglingRuleId] = useState<string | null>(null);
	const [ruleForm] = Form.useForm<RuleFormValues>();
	const selectedMetricType = Form.useWatch("metricType", ruleForm);
	const isApiErrorRateRule = selectedMetricType === "API_ERROR_RATE";
	const isSystemServiceScopedMetric =
		selectedMetricType === "JVM_MEMORY_PCT" || selectedMetricType === "CPU_USAGE_PCT";
	const isLocalOnlySystemMetric =
		selectedMetricType === "DISK_USAGE" ||
		selectedMetricType === "DISK_USAGE_PCT" ||
		selectedMetricType === "API_LATENCY_MS";

	const loadAlerts = useCallback(async () => {
		setLoading(true);
		try {
			const list = await opsService.alerts({ limit: 200 });
			setAlerts(Array.isArray(list) ? (list as OpsAlert[]) : []);
		} catch {
			// handled by global interceptor
		} finally {
			setLoading(false);
		}
	}, []);

	const loadEvents = useCallback(async () => {
		setEventsLoading(true);
		try {
			const list = await apiClient.get<OpsAlertEvent[]>({
				url: "/ops/alert-events",
				params: {
					status: statusFilter || undefined,
					severity: severityFilter || undefined,
					metricType: metricFilter || undefined,
					limit: 100,
				},
			});
			setEvents(Array.isArray(list) ? list : []);
		} catch {
			// handled by global interceptor
		} finally {
			setEventsLoading(false);
		}
	}, [metricFilter, severityFilter, statusFilter]);

	const loadRules = useCallback(async () => {
		setRulesLoading(true);
		try {
			const list = await apiClient.get<OpsAlertRule[]>({ url: "/ops/alert-rules" });
			setRules(Array.isArray(list) ? list : []);
		} catch {
			// handled by global interceptor
		} finally {
			setRulesLoading(false);
		}
	}, []);

	useEffect(() => {
		void loadAlerts();
	}, [loadAlerts]);

	useEffect(() => {
		void loadEvents();
	}, [loadEvents]);

	useEffect(() => {
		void loadRules();
	}, [loadRules]);

	const handleEvaluate = useCallback(async () => {
		setEvaluating(true);
		try {
			const res = await apiClient.post<{ evaluated?: number; triggered?: number; insufficientData?: number }>({
				url: "/ops/alert-rules/evaluate",
			});
			const evaluated = Number(res?.evaluated ?? 0);
			const triggered = Number(res?.triggered ?? 0);
			const insufficient = res?.insufficientData ?? 0;
			const summary = `检查 ${evaluated} 条规则，新触发 ${triggered} 条告警`;
			if (insufficient > 0) {
				message.info(`${summary}，${insufficient} 条规则因采样不足跳过`);
			} else {
				message.success(summary);
			}
			void loadEvents();
		} catch {
			// handled by global interceptor
		} finally {
			setEvaluating(false);
		}
	}, [loadEvents]);

	const handleAckEvent = useCallback(
		async (record: OpsAlertEvent) => {
			setActionEventId(record.id);
			try {
				await apiClient.post<OpsAlertEvent>({ url: `/ops/alert-events/${encodeURIComponent(record.id)}/ack` });
				message.success("告警已确认");
				void loadEvents();
			} catch {
				// handled by global interceptor
			} finally {
				setActionEventId(null);
			}
		},
		[loadEvents],
	);

	const handleConfirmResolve = async () => {
		if (!resolveTarget) return;
		setResolving(true);
		try {
			await apiClient.post<OpsAlertEvent>({
				url: `/ops/alert-events/${encodeURIComponent(resolveTarget.id)}/resolve`,
				data: { note: resolveNote.trim() || undefined },
			});
			message.success("告警已关闭");
			setResolveTarget(null);
			setResolveNote("");
			void loadEvents();
		} catch {
			// handled by global interceptor
		} finally {
			setResolving(false);
		}
	};

	const openCreateRuleModal = useCallback(() => {
		setEditingRule(null);
		ruleForm.resetFields();
		ruleForm.setFieldsValue({
			metricType: "FAILURE_COUNT",
			operator: "GTE",
			thresholdValue: 1,
			windowMinutes: 60,
			severity: "WARNING",
			enabled: true,
		});
		setActiveTab("rules");
		setRuleEditorOpen(true);
	}, [ruleForm]);

	const openEditRuleModal = useCallback(
		(rule: OpsAlertRule) => {
			setEditingRule(rule);
			ruleForm.resetFields();
			ruleForm.setFieldsValue({
				name: rule.name,
				metricType: rule.metricType,
				targetFilter: rule.targetFilter ?? "",
				operator: rule.operator,
				thresholdValue: rule.thresholdValue,
				windowMinutes: rule.windowMinutes,
				severity: rule.severity,
				enabled: rule.enabled !== false,
				ownerLogin: rule.ownerLogin ?? "",
			});
			setActiveTab("rules");
			setRuleEditorOpen(true);
		},
		[ruleForm],
	);

	const handleSaveRule = async () => {
		try {
			const values = await ruleForm.validateFields();
			const targetFilter = values.targetFilter?.trim() ?? "";
			setSavingRule(true);
			if (editingRule) {
				await apiClient.put<OpsAlertRule>({
					url: `/ops/alert-rules/${encodeURIComponent(editingRule.id)}`,
					data: {
						name: values.name.trim(),
						metricType: values.metricType,
						targetFilter,
						operator: values.operator,
						thresholdValue: values.thresholdValue,
						windowMinutes: values.windowMinutes,
						severity: values.severity,
						enabled: values.enabled !== false,
						ownerLogin: values.ownerLogin?.trim() ?? "",
					},
				});
				message.success("告警规则已更新");
			} else {
				await apiClient.post<OpsAlertRule>({
					url: "/ops/alert-rules",
					data: {
						name: values.name.trim(),
						metricType: values.metricType,
						targetFilter: targetFilter || null,
						operator: values.operator,
						thresholdValue: values.thresholdValue,
						windowMinutes: values.windowMinutes,
						severity: values.severity,
						enabled: values.enabled !== false,
						ownerLogin: values.ownerLogin?.trim() || null,
					},
				});
				message.success("告警规则已创建");
			}
			setRuleEditorOpen(false);
			setEditingRule(null);
			ruleForm.resetFields();
			void loadRules();
		} catch {
			// validation error or handled by interceptor
		} finally {
			setSavingRule(false);
		}
	};

	const handleToggleRule = useCallback(
		async (rule: OpsAlertRule, enabled: boolean) => {
			setTogglingRuleId(rule.id);
			try {
				await apiClient.put<OpsAlertRule>({
					url: `/ops/alert-rules/${encodeURIComponent(rule.id)}`,
					data: { enabled },
				});
				message.success(enabled ? "规则已启用" : "规则已停用");
				void loadRules();
			} catch {
				// handled by global interceptor
			} finally {
				setTogglingRuleId(null);
			}
		},
		[loadRules],
	);

	const handleDeleteRule = useCallback(
		async (rule: OpsAlertRule) => {
			try {
				await apiClient.delete<boolean>({ url: `/ops/alert-rules/${encodeURIComponent(rule.id)}` });
				message.success("告警规则已删除");
				void loadRules();
			} catch {
				// handled by global interceptor
			}
		},
		[loadRules],
	);

	const baseColumns: ColumnsType<OpsAlert> = useMemo(
		() => [
			{ title: "类型", dataIndex: "type", width: 120, render: (v) => <Tag>{v || "-"}</Tag> },
			{
				title: "规则",
				dataIndex: "ruleName",
				render: (v) => v || "-",
				sorter: (a, b) => (a.ruleName || "").localeCompare(b.ruleName || ""),
			},
			{ title: "状态", dataIndex: "status", width: 120, render: (v) => <Tag>{v || "-"}</Tag> },
			{ title: "严重性", dataIndex: "severity", width: 120, render: (v) => <Tag>{v || "-"}</Tag> },
			{ title: "描述", dataIndex: "message", render: (v) => <Text type="secondary">{v || "-"}</Text> },
			actionColumn<OpsAlert>(
				(record) => [
					{
						key: "rule",
						label: "查看质量规则",
						onClick: () =>
							navigate(`/governance/rules?ruleId=${encodeURIComponent(record.ruleId || record.ruleName || "")}`),
					},
					{
						key: "source",
						label: "查看数据源",
						onClick: () => navigate(`/foundation/data-sources?datasetId=${encodeURIComponent(record.datasetId || "")}`),
					},
					{
						key: "asset",
						label: "查看资产",
						onClick: () => navigate(`/catalog/assets?datasetId=${encodeURIComponent(record.datasetId || "")}`),
					},
					{
						key: "todo",
						label: "创建待办",
						disabled: true,
						tooltip: "后端待办创建接口未接入，不能在前端伪造待办",
					},
				],
				{ width: 360 },
			),
		],
		[navigate],
	);

	const columns = useMemo(() => appendDetailAction(baseColumns, (row) => setDetailRow(row)), [baseColumns]);

	const eventColumns: ColumnsType<OpsAlertEvent> = useMemo(
		() => [
			{
				title: "告警标题",
				dataIndex: "title",
				width: 220,
				render: (v, record) => (
					<div>
						<div className="font-medium">{v || record.ruleName || "-"}</div>
						{record.ruleName ? <Text type="secondary" style={{ fontSize: 12 }}>规则：{record.ruleName}</Text> : null}
					</div>
				),
			},
			{
				title: "监控指标",
				dataIndex: "metricType",
				width: 150,
				render: (v: string) => <Tag>{METRIC_TYPE_LABELS[v] || v || "-"}</Tag>,
			},
			{
				title: "严重性",
				dataIndex: "severity",
				width: 100,
				render: (v: string) => {
					const meta = SEVERITY_META[String(v || "").toUpperCase()];
					return <Tag color={meta?.color || "default"}>{meta?.label || v || "-"}</Tag>;
				},
			},
			{
				title: "状态",
				dataIndex: "status",
				width: 100,
				render: (v: string) => {
					const meta = EVENT_STATUS_META[String(v || "").toUpperCase()];
					return <Tag color={meta?.color || "default"}>{meta?.label || v || "-"}</Tag>;
				},
			},
			{
				title: "观测值 / 阈值",
				key: "values",
				width: 140,
				render: (_, record) =>
					record.observedValue != null || record.thresholdValue != null
						? `${record.observedValue ?? "-"} / ${record.thresholdValue ?? "-"}`
						: "-",
			},
			{
				title: "说明",
				dataIndex: "message",
				render: (v, record) => (
					<div>
						<Text type="secondary">{v || "-"}</Text>
						{record.ackedBy ? (
							<div style={{ fontSize: 12 }}>
								<Text type="secondary">确认人：{record.ackedBy}</Text>
							</div>
						) : null}
						{record.resolvedBy ? (
							<div style={{ fontSize: 12 }}>
								<Text type="secondary">
									关闭人：{record.resolvedBy}
									{record.resolveNote ? `（${record.resolveNote}）` : ""}
								</Text>
							</div>
						) : null}
					</div>
				),
			},
			{
				title: "触发时间",
				dataIndex: "occurredAt",
				width: 170,
				render: (v) => formatTime(v),
			},
			actionColumn<OpsAlertEvent>(
				(record) => {
					const upperStatus = String(record.status || "").toUpperCase();
					return [
						{
							key: "ack",
							label: "确认",
							hidden: upperStatus !== "OPEN",
							loading: actionEventId === record.id,
							onClick: () => void handleAckEvent(record),
						},
						{
							key: "resolve",
							label: "关闭",
							hidden: upperStatus === "RESOLVED",
							onClick: () => {
								setResolveTarget(record);
								setResolveNote("");
							},
						},
					];
				},
				{ width: 150 },
			),
		],
		[actionEventId, handleAckEvent],
	);

	const ruleColumns: ColumnsType<OpsAlertRule> = useMemo(
		() => [
			{
				title: "规则名称",
				dataIndex: "name",
				width: 170,
				render: (v, record) => (
					<div>
						<div className="font-medium">{v}</div>
						{record.targetFilter ? (
							<Text type="secondary" style={{ fontSize: 12 }}>
								对象过滤：{record.targetFilter}
							</Text>
						) : null}
					</div>
				),
			},
			{
				title: "监控指标",
				dataIndex: "metricType",
				width: 140,
				render: (v: string) => <Tag>{METRIC_TYPE_LABELS[v] || v}</Tag>,
			},
			{
				title: "阈值条件",
				key: "condition",
				width: 150,
				render: (_, record) =>
					`${OPERATOR_SYMBOLS[record.operator] || record.operator} ${record.thresholdValue}（${record.windowMinutes}分钟）`,
			},
			{
				title: "严重性",
				dataIndex: "severity",
				width: 90,
				render: (v: string) => {
					const meta = SEVERITY_META[String(v || "").toUpperCase()];
					return <Tag color={meta?.color || "default"}>{meta?.label || v}</Tag>;
				},
			},
			{
				title: "责任人",
				dataIndex: "ownerLogin",
				width: 100,
				render: (v) => v || "-",
			},
			{
				title: "启用",
				dataIndex: "enabled",
				width: 80,
				render: (val: boolean, record) => (
					<Switch
						size="small"
						checked={val !== false}
						loading={togglingRuleId === record.id}
						onChange={(checked) => void handleToggleRule(record, checked)}
					/>
				),
			},
			actionColumn<OpsAlertRule>(
				(record) => [
					{
						key: "edit",
						label: "编辑",
						onClick: () => openEditRuleModal(record),
					},
					{
						key: "delete",
						label: "删除",
						danger: true,
						confirm: `确认删除告警规则「${record.name}」？`,
						onClick: () => void handleDeleteRule(record),
					},
				],
				{ width: 130, fixed: false },
			),
		],
		[handleDeleteRule, handleToggleRule, openEditRuleModal, togglingRuleId],
	);

	return (
		<div className="space-y-6 px-6 py-6">
			<PageHeader
				title="告警与错误日志"
				actions={
					<Space wrap>
						<Button loading={evaluating} onClick={() => void handleEvaluate()}>
							立即评估
						</Button>
						<Button type="primary" onClick={openCreateRuleModal}>
							新建告警规则
						</Button>
						<Button
							onClick={() => {
								void loadEvents();
								void loadAlerts();
								void loadRules();
							}}
						>
							刷新
						</Button>
					</Space>
				}
			/>

			<Tabs
				activeKey={activeTab}
				onChange={setActiveTab}
				items={[
					{
						key: "events",
						label: `自定义告警事件（${events.length}）`,
						children: (
							<Space direction="vertical" size={16} className="w-full">
								{resolveTarget ? (
									<Card
										size="small"
										title="关闭告警事件"
										extra={
											<Space>
												<Button
													onClick={() => {
														setResolveTarget(null);
														setResolveNote("");
													}}
												>
													取消
												</Button>
												<Button type="primary" loading={resolving} onClick={() => void handleConfirmResolve()}>
													确认关闭
												</Button>
											</Space>
										}
									>
										<div className="space-y-3">
											<Text>
												即将关闭告警：<Text strong>{resolveTarget.title || resolveTarget.ruleName}</Text>
											</Text>
											<Input.TextArea
												rows={3}
												placeholder="填写处置说明（可选）"
												value={resolveNote}
												maxLength={500}
												onChange={(event) => setResolveNote(event.target.value)}
											/>
										</div>
									</Card>
								) : null}
								<Card
									title="自定义告警事件"
									extra={
										<Space wrap>
											<Select
												allowClear
												placeholder="状态筛选"
												style={{ width: 150 }}
												value={statusFilter}
												options={EVENT_STATUS_OPTIONS}
												onChange={(val) => setStatusFilter(val || undefined)}
											/>
											<Select
												allowClear
												placeholder="严重性筛选"
												style={{ width: 150 }}
												value={severityFilter}
												options={SEVERITY_OPTIONS}
												onChange={(val) => setSeverityFilter(val || undefined)}
											/>
											<Select
												allowClear
												placeholder="监控指标筛选"
												style={{ width: 180 }}
												value={metricFilter}
												options={METRIC_TYPE_OPTIONS}
												onChange={(val) => setMetricFilter(val || undefined)}
											/>
											<Button
												onClick={() => {
													setStatusFilter(undefined);
													setSeverityFilter(undefined);
													setMetricFilter(undefined);
												}}
											>
												重置
											</Button>
										</Space>
									}
								>
									<CompactTable<OpsAlertEvent>
										rowKey="id"
										columns={eventColumns}
										dataSource={events}
										loading={eventsLoading}
										scroll={{ x: 1120 }}
									/>
								</Card>
							</Space>
						),
					},
					{
						key: "rules",
						label: `告警规则管理（${rules.length}）`,
						children: (
							<Space direction="vertical" size={16} className="w-full">
								{ruleEditorOpen ? (
									<Card
										size="small"
										title={editingRule ? "编辑自定义告警规则" : "新建自定义告警规则"}
										extra={
											<Space>
												<Button
													onClick={() => {
														setRuleEditorOpen(false);
														setEditingRule(null);
														ruleForm.resetFields();
													}}
												>
													取消
												</Button>
												<Button type="primary" loading={savingRule} onClick={() => void handleSaveRule()}>
													{editingRule ? "保存规则" : "创建规则"}
												</Button>
											</Space>
										}
									>
										<Form form={ruleForm} layout="vertical">
											<Form.Item name="name" label="规则名称" rules={[{ required: true, message: "请输入规则名称" }]}>
												<Input placeholder="例如：近1小时失败任务超过3次" maxLength={120} />
											</Form.Item>
											<Form.Item name="metricType" label="监控指标" rules={[{ required: true, message: "请选择监控指标" }]}>
												<Select
													options={METRIC_TYPE_OPTIONS}
													onChange={(value) => {
														if (value === "API_ERROR_RATE") {
															ruleForm.setFieldValue("targetFilter", "");
														} else if (
															(value === "DISK_USAGE" ||
																value === "DISK_USAGE_PCT" ||
																value === "API_LATENCY_MS") &&
															ruleForm.getFieldValue("targetFilter") &&
															String(ruleForm.getFieldValue("targetFilter")).trim().toLowerCase() !==
																"dts-platform"
														) {
															ruleForm.setFieldValue("targetFilter", "dts-platform");
														}
													}}
												/>
											</Form.Item>
											<Form.Item
												name="targetFilter"
												label="对象过滤（可选）"
												extra={
													isSystemServiceScopedMetric
														? "支持按服务名过滤：dts-platform、dts-ingestion、dts-dataservice、dts-analytics、dts-admin、dts-mdm"
														: isLocalOnlySystemMetric
															? "磁盘与接口延迟指标仅统计本机 dts-platform"
															: undefined
												}
											>
												<Input
													disabled={isApiErrorRateRule}
													placeholder={
														isApiErrorRateRule
															? "统计平台 API 整体错误率"
															: isSystemServiceScopedMetric
																? "服务名，如 dts-platform、dts-ingestion、dts-mdm（留空默认本机）"
																: isLocalOnlySystemMetric
																	? "仅支持本机平台服务（留空或填写 dts-platform）"
																	: "任务入口、表名或备份计划标识"
													}
													maxLength={120}
												/>
											</Form.Item>
											<Space style={{ width: "100%" }} size={12} align="start" wrap>
												<Form.Item
													name="operator"
													label="比较运算符"
													rules={[{ required: true, message: "请选择运算符" }]}
													style={{ width: 170 }}
												>
													<Select options={OPERATOR_OPTIONS} />
												</Form.Item>
												<Form.Item
													name="thresholdValue"
													label="阈值"
													rules={[{ required: true, message: "请输入阈值" }]}
													style={{ width: 140 }}
												>
													<InputNumber style={{ width: "100%" }} />
												</Form.Item>
												<Form.Item
													name="windowMinutes"
													label="统计窗口（分钟）"
													rules={[{ required: true, message: "请输入窗口分钟数" }]}
													style={{ width: 150 }}
												>
													<InputNumber min={1} max={10080} style={{ width: "100%" }} />
												</Form.Item>
												<Form.Item name="severity" label="严重性" rules={[{ required: true, message: "请选择严重性" }]} style={{ width: 200 }}>
													<Select options={SEVERITY_OPTIONS} />
												</Form.Item>
												<Form.Item name="ownerLogin" label="责任人账号（可选）" style={{ width: 200 }}>
													<Input placeholder="如 opadmin" maxLength={60} />
												</Form.Item>
												<Form.Item name="enabled" label={editingRule ? "启用规则" : "创建后立即启用"} valuePropName="checked">
													<Switch />
												</Form.Item>
											</Space>
										</Form>
									</Card>
								) : null}
								<Card
									title="自定义告警规则"
									extra={
										<Space>
											<Button loading={evaluating} onClick={() => void handleEvaluate()}>
												立即评估
											</Button>
											<Button type="primary" onClick={openCreateRuleModal}>
												新建规则
											</Button>
										</Space>
									}
								>
									<CompactTable<OpsAlertRule>
										rowKey="id"
										columns={ruleColumns}
										dataSource={rules}
										loading={rulesLoading}
										scroll={{ x: 820 }}
									/>
								</Card>
							</Space>
						),
					},
					{
						key: "runtime-alerts",
						label: `运行与质量告警（${alerts.length}）`,
						children: (
							<Space direction="vertical" size={16} className="w-full">
								<Card title="运行与质量告警记录">
									<CompactTable<OpsAlert>
										rowKey={(record, idx) => `${record.type}-${idx}`}
										columns={columns}
										dataSource={alerts}
										loading={loading}
									/>
								</Card>
								<RecordDetailDrawer<OpsAlert>
									open={detailRow !== null}
									onClose={() => setDetailRow(null)}
									record={detailRow}
									columns={baseColumns}
									title="告警详情"
								/>
							</Space>
						),
					},
					{
						key: "error-logs",
						label: "系统错误与调用日志",
						children: <OpsStructuredAuditLogPanel />,
					},
				]}
			/>
		</div>
	);
}
