import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import dayjs from "dayjs";
import type { EChartsOption } from "echarts";
import {
	Alert,
	Button,
	Card,
	Col,
	Empty,
	InputNumber,
	Progress,
	Row,
	Select,
	Space,
	Statistic,
	Tabs,
	Tag,
	Typography,
} from "antd";
import apiClient from "@/api/apiClient";
import { actionColumn, CompactTable } from "@/components/table";
import type { ColumnsType } from "antd/es/table";
import { Chart } from "@/components/chart/chart";
import { EmptyState } from "@/components/empty-state";
import { PageHeader } from "@/components/page-header";
import { useLogPreview } from "@/components/log-preview/LogPreviewContext";
import { useNavigate } from "react-router";
import { getModelingAuthorization } from "@/api/modelingAccessApi";
import opsService, {
	type ExternalRun,
	type OpsAlert,
	type OpsDevCenterMetrics,
	type OpsDevCenterTopFailure,
	type OpsOverview,
} from "@/api/services/opsService";
import {
	ingestionTaskAPI,
	type IngestionTaskDTO,
	type IngestionGovernanceOverviewDTO,
	type IngestionExecutionObservabilityDTO,
} from "@/api/ingestion";
import { formatDepartmentLabel, formatWarehousePlanOptionLabels } from "@/utils/warehousePlanLabel";

type OpsJvmMetrics = {
	heapUsedMb?: number;
	heapMaxMb?: number;
	heapUsagePct?: number;
	liveThreads?: number;
	availableProcessors?: number;
	systemLoadAverage?: number;
	cpuUsagePct?: number;
	uptimeSeconds?: number;
};

type OpsConnectionPoolMetrics = {
	activeConnections?: number;
	idleConnections?: number;
	totalConnections?: number;
	threadsAwaitingConnection?: number;
	maximumPoolSize?: number;
};

type OpsDatabaseMetrics = {
	databaseSizeMb?: number | null;
	activeSessions?: number;
	status?: string;
	message?: string;
};

type OpsPeerServiceMetric = {
	service: string;
	status?: string;
	heapUsagePct?: number | null;
	cpuUsagePct?: number | null;
	threads?: number | null;
};

type OpsDiskMetrics = {
	path?: string;
	totalGb?: number | null;
	usedGb?: number | null;
	freeGb?: number | null;
	diskUsagePct?: number | null;
	usagePct?: number | null;
};

type OpsApiLatencyMetrics = {
	avgLatencyMs?: number | null;
	maxLatencyMs?: number | null;
	requestCount?: number | null;
};

type OpsResourceSummary = {
	collectedAt?: string;
	jvm?: OpsJvmMetrics;
	disk?: OpsDiskMetrics;
	http?: OpsApiLatencyMetrics;
	apiLatency?: OpsApiLatencyMetrics;
	latency?: OpsApiLatencyMetrics;
	diskUsagePct?: number | null;
	usedGb?: number | null;
	totalGb?: number | null;
	avgLatencyMs?: number | null;
	maxLatencyMs?: number | null;
	connectionPool?: OpsConnectionPoolMetrics;
	database?: OpsDatabaseMetrics;
	services?: OpsPeerServiceMetric[];
};

type OpsPerformancePoint = {
	timestamp?: string;
	heapUsagePct?: number;
	cpuUsagePct?: number;
	diskUsagePct?: number | null;
	avgLatencyMs?: number | null;
	maxLatencyMs?: number | null;
	liveThreads?: number;
	activeDbConnections?: number;
};

type OpsPerformanceTrends = {
	generatedAt?: string;
	points?: OpsPerformancePoint[];
	latest?: OpsPerformancePoint;
};

function formatUptime(seconds?: number): string {
	if (seconds == null || !Number.isFinite(seconds) || seconds < 0) return "--";
	const total = Math.floor(seconds);
	const days = Math.floor(total / 86400);
	const hours = Math.floor((total % 86400) / 3600);
	const mins = Math.floor((total % 3600) / 60);
	if (days > 0) return `${days}天 ${hours}小时`;
	if (hours > 0) return `${hours}小时 ${mins}分`;
	return `${mins}分钟`;
}

function serviceStatusTag(status?: string) {
	const upper = String(status || "").toUpperCase();
	if (upper === "UP") return <Tag color="success">正常 (UP)</Tag>;
	if (upper === "UNREACHABLE") return <Tag color="error">不可达</Tag>;
	if (upper === "UNCONFIGURED") return <Tag>未配置</Tag>;
	return <Tag>{status || "-"}</Tag>;
}

const peerServiceColumns: ColumnsType<OpsPeerServiceMetric> = [
	{ title: "微服务", dataIndex: "service", width: 180, render: (v) => <Typography.Text strong>{v}</Typography.Text> },
	{ title: "健康状态", dataIndex: "status", width: 130, render: (v) => serviceStatusTag(v) },
	{
		title: "堆内存占用",
		dataIndex: "heapUsagePct",
		width: 220,
		render: (v: number | null | undefined) =>
			v == null ? (
				"-"
			) : (
				<Progress
					percent={Math.min(100, Math.max(0, Number(v)))}
					size="small"
					status={v >= 85 ? "exception" : "normal"}
					format={() => `${Number(v).toFixed(1)}%`}
				/>
			),
	},
	{
		title: "CPU 使用率",
		dataIndex: "cpuUsagePct",
		width: 200,
		render: (v: number | null | undefined) =>
			v == null ? (
				"-"
			) : (
				<Progress
					percent={Math.min(100, Math.max(0, Number(v)))}
					size="small"
					status={v >= 85 ? "exception" : "normal"}
					format={() => `${Number(v).toFixed(1)}%`}
				/>
			),
	},
	{ title: "活跃线程数", dataIndex: "threads", width: 120, align: "right", render: (v) => (v == null ? "-" : v) },
];

const perfPointColumns: ColumnsType<OpsPerformancePoint> = [
	{
		title: "采样时间",
		dataIndex: "timestamp",
		width: 170,
		render: (v) => (v ? dayjs(v).format("MM-DD HH:mm:ss") : "-"),
	},
	{
		title: "堆内存 (%)",
		dataIndex: "heapUsagePct",
		width: 200,
		render: (v: number | undefined) =>
			v == null ? (
				"-"
			) : (
				<Progress
					percent={Math.min(100, Math.max(0, Number(v)))}
					size="small"
					status={v >= 85 ? "exception" : "normal"}
					format={() => `${Number(v).toFixed(1)}%`}
				/>
			),
	},
	{
		title: "CPU (%)",
		dataIndex: "cpuUsagePct",
		width: 200,
		render: (v: number | undefined) =>
			v == null ? (
				"-"
			) : (
				<Progress
					percent={Math.min(100, Math.max(0, Number(v)))}
					size="small"
					status={v >= 85 ? "exception" : "normal"}
					format={() => `${Number(v).toFixed(1)}%`}
				/>
			),
	},
	{ title: "活跃线程", dataIndex: "liveThreads", width: 110, align: "right", render: (v) => (v == null ? "-" : v) },
	{
		title: "活跃数据库连接",
		dataIndex: "activeDbConnections",
		width: 130,
		align: "right",
		render: (v) => (v == null ? "-" : v),
	},
	{
		title: "磁盘 (%)",
		dataIndex: "diskUsagePct",
		width: 110,
		align: "right",
		render: (v: number | null | undefined) => (v == null ? "-" : `${Number(v).toFixed(1)}%`),
	},
	{
		title: "平均耗时 (ms)",
		dataIndex: "avgLatencyMs",
		width: 120,
		align: "right",
		render: (v: number | null | undefined) => (v == null ? "-" : Number(v).toFixed(1)),
	},
	{
		title: "最大耗时 (ms)",
		dataIndex: "maxLatencyMs",
		width: 120,
		align: "right",
		render: (v: number | null | undefined) => (v == null ? "-" : Number(v).toFixed(1)),
	},
];

// ─── Dev-center table columns ────────────────────────────────────────
const alertColumns: ColumnsType<OpsAlert> = [
	{ title: "类型", dataIndex: "type", width: 120 },
	{
		title: "规则",
		dataIndex: "ruleName",
		render: (value) => value || "-",
		sorter: (a, b) => (a.ruleName || "").localeCompare(b.ruleName || ""),
	},
	{ title: "状态", dataIndex: "status", width: 120 },
	{ title: "严重性", dataIndex: "severity", width: 120, render: (value) => value || "-" },
	{ title: "描述", dataIndex: "message", render: (value) => value || "-" },
];

// ─── Ingestion observability table columns ───────────────────────────
const ingestionTrendColumns = [
	{ title: "日期", dataIndex: "day", key: "day", width: 120 },
	{ title: "总执行", dataIndex: "total", key: "total", width: 90 },
	{ title: "成功", dataIndex: "success", key: "success", width: 90 },
	{ title: "失败", dataIndex: "failed", key: "failed", width: 90 },
	{ title: "超时", dataIndex: "timeout", key: "timeout", width: 90 },
];

const sourceLoadColumns = [
	{
		title: "来源数据源",
		dataIndex: "sourceDataSourceId",
		key: "sourceDataSourceId",
		render: (value: string | undefined) => value || "N/A",
	},
	{
		title: "来源类型",
		dataIndex: "sourceType",
		key: "sourceType",
		render: (value: string | undefined) => value || "unknown",
	},
	{ title: "运行中", dataIndex: "running", key: "running", width: 100 },
	{ title: "排队中", dataIndex: "preparing", key: "preparing", width: 100 },
];

const projectLoadColumns = [
	{ title: "项目标识", dataIndex: "projectKey", key: "projectKey" },
	{ title: "运行中", dataIndex: "running", key: "running", width: 100 },
	{ title: "排队中", dataIndex: "preparing", key: "preparing", width: 100 },
];

// ─── Component ───────────────────────────────────────────────────────
export default function OpsOverviewPage() {
	const { openLogPreview } = useLogPreview();
	const navigate = useNavigate();

	// ── Dev-center state ──
	const [overview, setOverview] = useState<OpsOverview | null>(null);
	const [metrics, setMetrics] = useState<OpsDevCenterMetrics | null>(null);
	const [alerts, setAlerts] = useState<OpsAlert[]>([]);
	const [days, setDays] = useState<number>(7);
	const [entryKey, setEntryKey] = useState<string | undefined>(undefined);
	const [ownerDept, setOwnerDept] = useState<string | undefined>(undefined);
	const [planId, setPlanId] = useState<string | undefined>(undefined);
	const [departmentNames, setDepartmentNames] = useState<Map<string, string> | null>(null);
	const [loading, setLoading] = useState(false);
	const loadEpoch = useRef(0);

	// ── Ingestion observability state ──
	const [governanceOverview, setGovernanceOverview] = useState<IngestionGovernanceOverviewDTO | null>(null);
	const [governanceLoading, setGovernanceLoading] = useState(false);
	const [governanceHours, setGovernanceHours] = useState<number>(24);
	const [observability, setObservability] = useState<IngestionExecutionObservabilityDTO | null>(null);
	const [observabilityLoading, setObservabilityLoading] = useState(false);
	const [obsTaskId, setObsTaskId] = useState<number | undefined>(undefined);
	const [obsSourceType, setObsSourceType] = useState<string | undefined>(undefined);
	const [obsDays, setObsDays] = useState<number>(7);
	const [obsTimeoutMinutes, setObsTimeoutMinutes] = useState<number>(10);
	const [ingestionTasks, setIngestionTasks] = useState<IngestionTaskDTO[]>([]);

	// ── DAG cards state ──
	const [runningDags, setRunningDags] = useState<ExternalRun[]>([]);
	const [failedDags, setFailedDags] = useState<ExternalRun[]>([]);
	const [dagCardsLoading, setDagCardsLoading] = useState(false);

	// ── Resource & performance monitoring state ──
	const [resourceMetrics, setResourceMetrics] = useState<OpsResourceSummary | null>(null);
	const [performanceMetrics, setPerformanceMetrics] = useState<OpsPerformanceTrends | null>(null);
	const [resourcesLoading, setResourcesLoading] = useState(false);

	const loadResourceMetrics = useCallback(async () => {
		setResourcesLoading(true);
		try {
			const [resData, perfData] = await Promise.all([
				apiClient.get<OpsResourceSummary>({ url: "/ops/metrics/resources" }),
				apiClient.get<OpsPerformanceTrends>({ url: "/ops/metrics/performance" }),
			]);
			setResourceMetrics(resData || null);
			setPerformanceMetrics(perfData || null);
		} catch {
			// handled by global interceptor
		} finally {
			setResourcesLoading(false);
		}
	}, []);

	useEffect(() => {
		void loadResourceMetrics();
	}, [loadResourceMetrics]);

	// ── Dev-center data loading ──
	const loadData = async () => {
		const epoch = ++loadEpoch.current;
		setLoading(true);
		try {
			const [summary, alertList, metricPayload, authorization] = await Promise.all([
				opsService.overview(),
				opsService.alerts({ limit: 20 }),
				opsService.devCenterMetrics({ days, entryKey, ownerDept, planId }),
				getModelingAuthorization().catch(() => null),
			]);
			if (loadEpoch.current !== epoch) return;
			setOverview(summary as OpsOverview);
			setMetrics(metricPayload as OpsDevCenterMetrics);
			setAlerts(Array.isArray(alertList) ? (alertList as OpsAlert[]) : []);
			setDepartmentNames(
				authorization ? new Map((authorization.departments ?? []).map(({ code, name }) => [code, name])) : null,
			);
		} catch {
			// handled by global interceptor
		} finally {
			if (loadEpoch.current === epoch) setLoading(false);
		}
	};

	useEffect(() => {
		void loadData();
		return () => {
			loadEpoch.current += 1;
		};
	}, [days, entryKey, ownerDept, planId]);

	const loadDagCards = async () => {
		setDagCardsLoading(true);
		try {
			const [running, failed] = await Promise.all([
				opsService.externalRuns({ entryKey: "AIRFLOW_DAG", status: "RUNNING", limit: 10 }),
				opsService.externalRuns({ entryKey: "AIRFLOW_DAG", status: "FAILED", limit: 10 }),
			]);
			setRunningDags(Array.isArray(running) ? running : []);
			setFailedDags(Array.isArray(failed) ? failed : []);
		} catch {
			// handled by interceptor
		} finally {
			setDagCardsLoading(false);
		}
	};

	useEffect(() => {
		void loadDagCards();
	}, []);

	// ── Ingestion data loading ──
	const loadIngestionTasks = async () => {
		try {
			const result = await ingestionTaskAPI.getTasks({ size: 200 });
			setIngestionTasks(Array.isArray(result?.content) ? result.content : []);
		} catch {
			setIngestionTasks([]);
		}
	};

	const loadGovernanceOverview = async () => {
		setGovernanceLoading(true);
		try {
			const result = await ingestionTaskAPI.getGovernanceOverview({ hours: governanceHours });
			setGovernanceOverview(result);
		} catch {
			setGovernanceOverview(null);
		} finally {
			setGovernanceLoading(false);
		}
	};

	const loadObservability = async () => {
		setObservabilityLoading(true);
		try {
			const result = await ingestionTaskAPI.getExecutionsObservability({
				taskId: obsTaskId,
				sourceType: obsSourceType || undefined,
				days: obsDays,
				timeoutMinutes: obsTimeoutMinutes,
			});
			setObservability(result);
		} catch {
			setObservability(null);
		} finally {
			setObservabilityLoading(false);
		}
	};

	useEffect(() => {
		void loadIngestionTasks();
		void loadGovernanceOverview();
	}, []);

	useEffect(() => {
		void loadGovernanceOverview();
	}, [governanceHours]);

	useEffect(() => {
		void loadObservability();
	}, [obsTaskId, obsSourceType, obsDays, obsTimeoutMinutes]);

	// ── Derived data ──
	const trend = metrics?.trend ?? [];
	const topFailures = metrics?.topFailures ?? [];
	const ownerDeptOptions = (metrics?.availableOwnerDepts ?? []).map((dept) => ({
		label: formatDepartmentLabel(dept, departmentNames) || dept,
		value: dept,
	}));
	const planLabels = useMemo(
		() => formatWarehousePlanOptionLabels(metrics?.availablePlans ?? [], departmentNames),
		[metrics?.availablePlans, departmentNames],
	);
	const planOptions = (metrics?.availablePlans ?? []).map((plan) => ({
		label: planLabels.get(plan.id) || plan.name || plan.id,
		value: plan.id,
	}));
	const topFailureColumns = useMemo<ColumnsType<OpsDevCenterTopFailure>>(
		() => [
			{ title: "入口", dataIndex: "entryKey", width: 160, render: (value) => value || "-" },
			{
				title: "项目空间",
				dataIndex: "planName",
				width: 220,
				render: (value, row) => (row.planId && planLabels.get(row.planId)) || value || "-",
			},
			{ title: "作业", dataIndex: "artifactName", render: (value) => value || "-" },
			{ title: "总运行", dataIndex: "totalRuns", width: 110, align: "right" },
			{ title: "失败数", dataIndex: "failedRuns", width: 110, align: "right" },
			{
				title: "失败率",
				dataIndex: "failureRate",
				width: 120,
				align: "right",
				render: (value) => (value == null ? "-" : `${value}%`),
			},
		],
		[planLabels],
	);

	const taskOptions = ingestionTasks
		.filter((item) => typeof item.id === "number")
		.map((item) => ({ label: item.name, value: Number(item.id) }));
	const sourceTypeOptions = Array.from(
		new Set(ingestionTasks.map((item) => String(item.sourceType || "").trim()).filter(Boolean)),
	).map((item) => ({ label: item, value: item }));

	const trendOption = useMemo<EChartsOption>(
		() => ({
			color: ["#1677ff", "#52c41a", "#ff4d4f"],
			tooltip: { trigger: "axis" },
			legend: { top: 0, left: 0 },
			grid: { top: 40, right: 16, bottom: 24, left: 16, containLabel: true },
			xAxis: {
				type: "category",
				data: trend.map((item) => item.date),
				axisLine: { show: false },
				axisTick: { show: false },
			},
			yAxis: { type: "value", min: 0, splitLine: { lineStyle: { type: "dashed" } } },
			series: [
				{ name: "总运行", type: "line", smooth: true, data: trend.map((item) => item.totalRuns ?? 0) },
				{ name: "成功", type: "line", smooth: true, data: trend.map((item) => item.successRuns ?? 0) },
				{ name: "失败", type: "line", smooth: true, data: trend.map((item) => item.failedRuns ?? 0) },
			],
		}),
		[trend],
	);

	// ── Tab: 任务运行概览 (original content) ──
	const devCenterTab = (
		<div className="space-y-6">
			<Row gutter={[16, 16]} className="mb-2">
				<Col xs={24} sm={12} lg={6}>
					<Card className="rounded-xl shadow-sm">
						<Statistic title="近24小时任务总数" value={overview?.totalRuns ?? "--"} />
					</Card>
				</Col>
				<Col xs={24} sm={12} lg={6}>
					<Card className="rounded-xl shadow-sm">
						<Statistic title="成功率" value={overview?.successRate ?? "--"} suffix="%" />
					</Card>
				</Col>
				<Col xs={24} sm={12} lg={6}>
					<Card className="rounded-xl shadow-sm">
						<Statistic title="异常告警" value={overview?.alerts ?? "--"} />
					</Card>
				</Col>
				<Col xs={24} sm={12} lg={6}>
					<Card className="rounded-xl shadow-sm">
						<Statistic title="正在运行" value={overview?.running ?? "--"} />
					</Card>
				</Col>
			</Row>

			<Row gutter={[16, 16]}>
				<Col xs={24} md={12} lg={6}>
					<Card className="rounded-xl shadow-sm">
						<Statistic title="失败率" value={metrics?.summary?.failureRate ?? "--"} suffix="%" />
					</Card>
				</Col>
				<Col xs={24} md={12} lg={6}>
					<Card className="rounded-xl shadow-sm">
						<Statistic title="重试率" value={metrics?.summary?.retryRate ?? "--"} suffix="%" />
					</Card>
				</Col>
				<Col xs={24} md={12} lg={6}>
					<Card className="rounded-xl shadow-sm">
						<Statistic title="MTTR(分钟)" value={metrics?.summary?.mttrMinutes ?? "--"} />
					</Card>
				</Col>
				<Col xs={24} md={12} lg={6}>
					<Card className="rounded-xl shadow-sm">
						<Statistic title="发布成功率" value={metrics?.summary?.releaseSuccessRate ?? "--"} suffix="%" />
					</Card>
				</Col>
			</Row>

			<Card
				title="任务执行趋势（开发中心）"
				extra={
					<Space wrap>
						<Select
							style={{ width: 120 }}
							value={days}
							onChange={(value) => setDays(value)}
							options={[
								{ label: "近7天", value: 7 },
								{ label: "近14天", value: 14 },
								{ label: "近30天", value: 30 },
							]}
						/>
						<Select
							style={{ width: 160 }}
							allowClear
							placeholder="入口类型"
							value={entryKey}
							onChange={(value) => setEntryKey(value || undefined)}
							options={[
								{ label: "INGESTION_TASK", value: "INGESTION_TASK" },
								{ label: "AIRFLOW_DAG", value: "AIRFLOW_DAG" },
								{ label: "DBT_RUN", value: "DBT_RUN" },
							]}
						/>
						<Select
							style={{ width: 200 }}
							allowClear
							placeholder="所属部门"
							value={ownerDept}
							onChange={(value) => setOwnerDept(value || undefined)}
							options={ownerDeptOptions}
						/>
						<Select
							style={{ width: 260 }}
							allowClear
							showSearch
							placeholder="项目空间"
							value={planId}
							onChange={(value) => setPlanId(value || undefined)}
							options={planOptions}
							optionFilterProp="label"
						/>
					</Space>
				}
			>
				{trend.length ? (
					<Chart option={trendOption} height={320} />
				) : (
					<EmptyState title="暂无趋势数据" description="当前筛选条件下没有可用运行数据。" />
				)}
			</Card>

			<Card title="失败作业 Top 10">
				<CompactTable
					size="small"
					pagination={false}
					dataSource={topFailures}
					columns={topFailureColumns}
					rowKey={(row, idx) => `${row.entryKey || "unknown"}-${row.artifactName || "artifact"}-${idx}`}
					loading={loading}
					locale={{ emptyText: <EmptyState title="暂无失败作业" description="当前时间窗口内无失败记录。" /> }}
				/>
			</Card>

			<Card title="告警概览">
				{alerts.length ? (
					<CompactTable
						size="small"
						pagination={false}
						dataSource={alerts}
						columns={alertColumns}
						rowKey={(row, idx) => `${row.type}-${idx}`}
						loading={loading}
					/>
				) : (
					<EmptyState title="暂无告警" description="当前没有质量或任务告警。" />
				)}
			</Card>

			<Card
				title="当前运行中 DAG"
				size="small"
				loading={dagCardsLoading}
				extra={
					<Button size="small" onClick={() => void loadDagCards()}>
						刷新
					</Button>
				}
			>
				{runningDags.length > 0 ? (
					<CompactTable
						size="small"
						pagination={false}
						rowKey="id"
						dataSource={runningDags}
						columns={[
							{ title: "DAG", dataIndex: "dagId", render: (v) => v || "-" },
							{ title: "任务", dataIndex: "artifactName", render: (v) => v || "-" },
							{
								title: "开始时间",
								dataIndex: "startedAt",
								sorter: (a, b) => {
									const ta = a.startedAt ? new Date(a.startedAt as any).getTime() : 0;
									const tb = b.startedAt ? new Date(b.startedAt as any).getTime() : 0;
									return ta - tb;
								},
								render: (v) => (v ? dayjs(v).format("MM-DD HH:mm:ss") : "-"),
							},
							actionColumn<ExternalRun>(
								(r) => [
									{
										key: "log",
										label: "日志",
										hidden: !(r.dagId?.toLowerCase().includes("dbt") ?? false),
										onClick: () =>
											openLogPreview({
												entryKey: "AIRFLOW_DAG",
												dagId: r.dagId,
												dagRunId: r.externalRunId ?? undefined,
												taskId: "dbt_run",
												tryNumber: 1,
											}),
									},
								],
								{ width: 80, fixed: false },
							),
						]}
					/>
				) : (
					<div className="py-4 text-center text-gray-400 text-sm">当前没有运行中的 DAG</div>
				)}
			</Card>

			<Card title="最近失败 DAG Run" size="small" loading={dagCardsLoading}>
				{failedDags.length > 0 ? (
					<CompactTable
						size="small"
						pagination={false}
						rowKey="id"
						dataSource={failedDags}
						columns={[
							{ title: "DAG", dataIndex: "dagId", render: (v) => v || "-" },
							{ title: "任务", dataIndex: "artifactName", render: (v) => v || "-" },
							{
								title: "结束时间",
								dataIndex: "finishedAt",
								sorter: (a, b) => {
									const ta = a.finishedAt ? new Date(a.finishedAt as any).getTime() : 0;
									const tb = b.finishedAt ? new Date(b.finishedAt as any).getTime() : 0;
									return ta - tb;
								},
								render: (v) => (v ? dayjs(v).format("MM-DD HH:mm:ss") : "-"),
							},
							{
								title: "耗时",
								dataIndex: "durationMs",
								render: (v) => (v != null ? `${(v / 1000).toFixed(1)}s` : "-"),
							},
							actionColumn<ExternalRun>(
								(r) => [
									{
										key: "log",
										label: "日志",
										hidden: !(r.dagId?.toLowerCase().includes("dbt") ?? false),
										onClick: () =>
											openLogPreview({
												entryKey: "AIRFLOW_DAG",
												dagId: r.dagId,
												dagRunId: r.externalRunId ?? undefined,
												taskId: "dbt_run",
												tryNumber: 1,
											}),
									},
								],
								{ width: 80, fixed: false },
							),
						]}
					/>
				) : (
					<div className="py-4 text-center text-gray-400 text-sm">最近没有失败的 DAG 运行</div>
				)}
			</Card>
		</div>
	);

	// ── Tab: 入湖可观测性 (migrated from TransformPage) ──
	const ingestionTab = (
		<div className="space-y-6">
			<Card
				size="small"
				title="资源与配额治理"
				loading={governanceLoading}
				extra={
					<Space wrap>
						<Select
							style={{ width: 140 }}
							value={governanceHours}
							options={[
								{ label: "最近 6 小时", value: 6 },
								{ label: "最近 24 小时", value: 24 },
								{ label: "最近 72 小时", value: 72 },
								{ label: "最近 168 小时", value: 168 },
							]}
							onChange={(value) => setGovernanceHours(value)}
						/>
						<Button className="rounded-2xl" onClick={() => void loadGovernanceOverview()} loading={governanceLoading}>
							刷新治理
						</Button>
					</Space>
				}
			>
				{governanceOverview ? (
					<Space direction="vertical" size={16} style={{ width: "100%" }}>
						{governanceOverview.blockedByPolicy > 0 ? (
							<Alert
								type="warning"
								showIcon
								message={`最近窗口内发生 ${governanceOverview.blockedByPolicy} 次治理拒绝`}
								description="建议检查任务并发上限、来源并发上限和执行窗口配置，必要时拆分批次或下调调度频率。"
							/>
						) : null}
						<Row gutter={[16, 16]}>
							<Col xs={12} md={6}>
								<Statistic title="运行中" value={governanceOverview.running || 0} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="排队中" value={governanceOverview.preparing || 0} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="队列长度" value={governanceOverview.queueLength || 0} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="策略拒绝数" value={governanceOverview.blockedByPolicy || 0} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="平均耗时(秒)" value={governanceOverview.avgExecutionSeconds || 0} precision={2} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="平均排队(秒)" value={governanceOverview.avgQueueWaitSeconds || 0} precision={2} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="最长排队(秒)" value={governanceOverview.maxQueueWaitSeconds || 0} precision={2} />
							</Col>
						</Row>
						<CompactTable
							size="small"
							rowKey={(record) => `${record.sourceDataSourceId || "none"}-${record.sourceType || "unknown"}`}
							pagination={false}
							columns={sourceLoadColumns}
							dataSource={governanceOverview.sourceLoads || []}
							locale={{ emptyText: "暂无来源负载数据" }}
						/>
						<CompactTable
							size="small"
							rowKey={(record) => record.projectKey || "default"}
							pagination={false}
							columns={projectLoadColumns}
							dataSource={governanceOverview.projectLoads || []}
							locale={{ emptyText: "暂无项目负载数据" }}
						/>
					</Space>
				) : (
					<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无治理指标" />
				)}
			</Card>

			<Card
				size="small"
				title="执行可观测性"
				extra={
					<Button className="rounded-2xl" onClick={() => void loadObservability()} loading={observabilityLoading}>
						刷新指标
					</Button>
				}
			>
				<div className="mb-4 flex flex-wrap items-center gap-3">
					<Select
						allowClear
						placeholder="按任务过滤"
						style={{ width: 220 }}
						value={obsTaskId}
						options={taskOptions}
						onChange={(value) => setObsTaskId(value)}
					/>
					<Select
						allowClear
						placeholder="按来源类型过滤"
						style={{ width: 200 }}
						value={obsSourceType}
						options={sourceTypeOptions}
						onChange={(value) => setObsSourceType(value)}
					/>
					<Select
						style={{ width: 150 }}
						value={obsDays}
						options={[
							{ label: "最近 1 天", value: 1 },
							{ label: "最近 7 天", value: 7 },
							{ label: "最近 30 天", value: 30 },
							{ label: "最近 90 天", value: 90 },
						]}
						onChange={(value) => setObsDays(value)}
					/>
					<Space size={4}>
						<span>超时阈值(分钟)</span>
						<InputNumber
							min={1}
							max={1440}
							value={obsTimeoutMinutes}
							onChange={(value) => setObsTimeoutMinutes(Number(value || 10))}
						/>
					</Space>
				</div>
				{observability ? (
					<Space direction="vertical" size={16} style={{ width: "100%" }}>
						<Row gutter={[16, 16]}>
							<Col xs={12} md={6}>
								<Statistic title="总执行数" value={observability.total || 0} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="成功率" value={observability.successRate || 0} suffix="%" precision={2} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="超时率" value={observability.timeoutRate || 0} suffix="%" precision={2} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="平均耗时(秒)" value={observability.avgDurationSeconds || 0} precision={2} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="MTTR(秒)" value={observability.mttrSeconds || 0} precision={2} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="运行中" value={observability.running || 0} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="失败数" value={observability.failed || 0} />
							</Col>
							<Col xs={12} md={6}>
								<Statistic title="超时数" value={observability.timeout || 0} />
							</Col>
						</Row>
						<Row gutter={[16, 16]}>
							<Col xs={24} lg={10}>
								<Card size="small" title="失败分类 Top5">
									<Space wrap>
										{(observability.failureTop || []).length ? (
											observability.failureTop.map((item) => (
												<Tag color="error" key={item.category}>
													{item.category}: {item.count}
												</Tag>
											))
										) : (
											<Tag>暂无失败数据</Tag>
										)}
									</Space>
								</Card>
							</Col>
							<Col xs={24} lg={14}>
								<Card size="small" title="日趋势">
									{(observability.trend || []).length ? (
										<CompactTable
											size="small"
											rowKey="day"
											pagination={false}
											columns={ingestionTrendColumns}
											dataSource={observability.trend}
										/>
									) : (
										<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="当前时间窗没有执行数据" />
									)}
								</Card>
							</Col>
						</Row>
					</Space>
				) : (
					<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无运行指标" />
				)}
			</Card>
		</div>
	);

	const perfPoints = performanceMetrics?.points ?? [];
	const recentPerfPoints = useMemo(() => [...perfPoints].reverse().slice(0, 20), [perfPoints]);

	const perfChartOption = useMemo<EChartsOption>(
		() => ({
			color: ["#1677ff", "#fa8c16"],
			tooltip: { trigger: "axis" },
			legend: { top: 0, left: 0 },
			grid: { top: 36, right: 16, bottom: 24, left: 16, containLabel: true },
			xAxis: {
				type: "category",
				data: perfPoints.map((pt) => (pt.timestamp ? dayjs(pt.timestamp).format("HH:mm:ss") : "-")),
				axisLine: { show: false },
				axisTick: { show: false },
			},
			yAxis: { type: "value", min: 0, max: 100, axisLabel: { formatter: "{value}%" }, splitLine: { lineStyle: { type: "dashed" } } },
			series: [
				{ name: "JVM 堆内存 (%)", type: "line", smooth: true, data: perfPoints.map((pt) => pt.heapUsagePct ?? 0) },
				{ name: "CPU 使用率 (%)", type: "line", smooth: true, data: perfPoints.map((pt) => pt.cpuUsagePct ?? 0) },
			],
		}),
		[perfPoints],
	);

	// ── Tab: 资源与性能监控 ──
	const jvm = resourceMetrics?.jvm;
	const connPool = resourceMetrics?.connectionPool;
	const dbStats = resourceMetrics?.database;
	const peerServices = resourceMetrics?.services ?? [];
	const diskMetrics = resourceMetrics?.disk;
	const latencyMetrics = resourceMetrics?.http ?? resourceMetrics?.apiLatency ?? resourceMetrics?.latency;
	const diskUsagePct =
		diskMetrics?.diskUsagePct ??
		diskMetrics?.usagePct ??
		resourceMetrics?.diskUsagePct ??
		performanceMetrics?.latest?.diskUsagePct ??
		null;
	const diskUsedGb = diskMetrics?.usedGb ?? resourceMetrics?.usedGb ?? null;
	const diskTotalGb = diskMetrics?.totalGb ?? resourceMetrics?.totalGb ?? null;
	const avgLatencyMs =
		latencyMetrics?.avgLatencyMs ??
		resourceMetrics?.avgLatencyMs ??
		performanceMetrics?.latest?.avgLatencyMs ??
		null;
	const maxLatencyMs =
		latencyMetrics?.maxLatencyMs ??
		resourceMetrics?.maxLatencyMs ??
		performanceMetrics?.latest?.maxLatencyMs ??
		null;

	const resourcesTab = (
		<div className="space-y-6">
			<div className="flex flex-wrap items-center justify-between gap-2">
				<Typography.Text type="secondary">
					{resourceMetrics?.collectedAt
						? `最近采集时间：${dayjs(resourceMetrics.collectedAt).format("YYYY-MM-DD HH:mm:ss")}`
						: "等待采集系统资源指标"}
				</Typography.Text>
				<Button loading={resourcesLoading} onClick={() => void loadResourceMetrics()}>
					刷新监控
				</Button>
			</div>

			<Row gutter={[16, 16]}>
				<Col xs={24} sm={12} lg={6}>
					<Card className="rounded-xl shadow-sm" loading={resourcesLoading && !jvm}>
						<Statistic
							title="JVM 堆内存使用率"
							value={jvm?.heapUsagePct ?? "--"}
							suffix={jvm?.heapUsagePct != null ? "%" : undefined}
						/>
						{jvm?.heapUsagePct != null ? (
							<Progress
								percent={Math.min(100, Math.max(0, jvm.heapUsagePct))}
								size="small"
								showInfo={false}
								status={jvm.heapUsagePct >= 85 ? "exception" : "normal"}
								style={{ marginTop: 8 }}
							/>
						) : null}
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							{jvm?.heapUsedMb != null && jvm?.heapMaxMb != null ? `${jvm.heapUsedMb} MB / ${jvm.heapMaxMb} MB` : "-"}
						</Typography.Text>
					</Card>
				</Col>
				<Col xs={24} sm={12} lg={6}>
					<Card className="rounded-xl shadow-sm" loading={resourcesLoading && !jvm}>
						<Statistic
							title="CPU 使用率"
							value={jvm?.cpuUsagePct ?? "--"}
							suffix={jvm?.cpuUsagePct != null ? "%" : undefined}
						/>
						{jvm?.cpuUsagePct != null ? (
							<Progress
								percent={Math.min(100, Math.max(0, jvm.cpuUsagePct))}
								size="small"
								showInfo={false}
								status={jvm.cpuUsagePct >= 85 ? "exception" : "normal"}
								style={{ marginTop: 8 }}
							/>
						) : null}
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							{jvm?.availableProcessors != null ? `${jvm.availableProcessors} 核` : "-"}
							{jvm?.systemLoadAverage != null && jvm.systemLoadAverage >= 0
								? ` · 系统负载 ${jvm.systemLoadAverage.toFixed(2)}`
								: ""}
						</Typography.Text>
					</Card>
				</Col>
				<Col xs={24} sm={12} lg={6}>
					<Card className="rounded-xl shadow-sm" loading={resourcesLoading && !jvm}>
						<Statistic title="JVM 活跃线程" value={jvm?.liveThreads ?? "--"} />
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							dts-platform 核心进程
						</Typography.Text>
					</Card>
				</Col>
				<Col xs={24} sm={12} lg={6}>
					<Card className="rounded-xl shadow-sm" loading={resourcesLoading && !jvm}>
						<Statistic title="服务运行时长" value={formatUptime(jvm?.uptimeSeconds)} />
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							自最近一次启动累计
						</Typography.Text>
					</Card>
				</Col>
			</Row>

			<Row gutter={[16, 16]}>
				<Col xs={24} sm={12} lg={12}>
					<Card className="rounded-xl shadow-sm" loading={resourcesLoading && !resourceMetrics}>
						<Statistic
							title="磁盘使用率"
							value={diskUsagePct != null ? Number(diskUsagePct).toFixed(1) : "-"}
							suffix={diskUsagePct != null ? "%" : undefined}
						/>
						{diskUsagePct != null ? (
							<Progress
								percent={Math.min(100, Math.max(0, Number(diskUsagePct)))}
								size="small"
								showInfo={false}
								status={Number(diskUsagePct) >= 85 ? "exception" : "normal"}
								style={{ marginTop: 8 }}
							/>
						) : null}
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							磁盘容量：{diskUsedGb != null && diskTotalGb != null ? `${diskUsedGb} GB / ${diskTotalGb} GB` : "-"}
						</Typography.Text>
					</Card>
				</Col>
				<Col xs={24} sm={12} lg={12}>
					<Card className="rounded-xl shadow-sm" loading={resourcesLoading && !resourceMetrics}>
						<Row gutter={[16, 16]}>
							<Col xs={12}>
								<Statistic
									title="接口平均响应耗时"
									value={avgLatencyMs != null ? Number(avgLatencyMs).toFixed(1) : "-"}
									suffix={avgLatencyMs != null ? "ms" : undefined}
								/>
							</Col>
							<Col xs={12}>
								<Statistic
									title="接口最大响应耗时"
									value={maxLatencyMs != null ? Number(maxLatencyMs).toFixed(1) : "-"}
									suffix={maxLatencyMs != null ? "ms" : undefined}
								/>
							</Col>
						</Row>
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							来源：平台核心 HTTP 接口响应耗时统计
						</Typography.Text>
					</Card>
				</Col>
			</Row>

			<Row gutter={[16, 16]}>
				<Col xs={24} lg={12}>
					<Card size="small" title="Hikari 数据库连接池" loading={resourcesLoading && !connPool}>
						<Row gutter={[16, 16]}>
							<Col xs={12} sm={6}>
								<Statistic title="活跃连接" value={connPool?.activeConnections ?? "--"} />
							</Col>
							<Col xs={12} sm={6}>
								<Statistic title="空闲连接" value={connPool?.idleConnections ?? "--"} />
							</Col>
							<Col xs={12} sm={6}>
								<Statistic title="总连接数" value={connPool?.totalConnections ?? "--"} />
							</Col>
							<Col xs={12} sm={6}>
								<Statistic title="最大连接池" value={connPool?.maximumPoolSize ?? "--"} />
							</Col>
						</Row>
					</Card>
				</Col>
				<Col xs={24} lg={12}>
					<Card
						size="small"
						title="PostgreSQL 数据库状态"
						loading={resourcesLoading && !dbStats}
						extra={serviceStatusTag(dbStats?.status)}
					>
						<Row gutter={[16, 16]}>
							<Col xs={12}>
								<Statistic
									title="数据库容量"
									value={dbStats?.databaseSizeMb ?? "--"}
									suffix={dbStats?.databaseSizeMb != null ? "MB" : undefined}
								/>
							</Col>
							<Col xs={12}>
								<Statistic title="当前活跃会话" value={dbStats?.activeSessions ?? "--"} />
							</Col>
						</Row>
					</Card>
				</Col>
			</Row>

			<Card size="small" title="平台微服务健康与资源状态">
				<CompactTable<OpsPeerServiceMetric>
					size="small"
					pagination={false}
					rowKey="service"
					columns={peerServiceColumns}
					dataSource={peerServices}
					loading={resourcesLoading}
					locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无微服务指标" /> }}
				/>
			</Card>

			<Card
				size="small"
				title="近期性能趋势（堆内存 / CPU）"
				extra={
					performanceMetrics?.generatedAt ? (
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							共 {perfPoints.length} 个采样点
						</Typography.Text>
					) : null
				}
			>
				{perfPoints.length > 0 ? (
					<Space direction="vertical" size={16} style={{ width: "100%" }}>
						<Chart option={perfChartOption} height={260} />
						<CompactTable<OpsPerformancePoint>
							size="small"
							pagination={false}
							rowKey={(row, idx) => `${row.timestamp || "pt"}-${idx}`}
							columns={perfPointColumns}
							dataSource={recentPerfPoints}
							loading={resourcesLoading}
						/>
					</Space>
				) : (
					<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无性能采样数据" />
				)}
			</Card>
		</div>
	);

	return (
		<div className="mx-auto w-full max-w-none space-y-6 px-6 py-6">
			<PageHeader
				title="任务运行概览"
				actions={
					<Space wrap>
						<Button onClick={() => navigate("/ops/events")}>查看事件</Button>
						<Button onClick={() => navigate("/ops/audit-evidence")}>导出证据</Button>
						<Button type="primary" onClick={() => navigate("/ops/release-governance")}>
							发起发布复核
						</Button>
					</Space>
				}
			/>
			<Tabs
				defaultActiveKey="devCenter"
				items={[
					{ key: "devCenter", label: "任务运行概览", children: devCenterTab },
					{ key: "ingestion", label: "入湖可观测性", children: ingestionTab },
					{ key: "resources", label: "资源与性能监控", children: resourcesTab },
				]}
			/>
		</div>
	);
}
