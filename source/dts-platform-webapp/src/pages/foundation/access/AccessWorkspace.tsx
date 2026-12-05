import { DatabaseOutlined, DownOutlined, FileTextOutlined, LinkOutlined } from "@ant-design/icons";
import type { MenuProps } from "antd";
import { Alert, Button, Dropdown, Input, Select, Space, Tag, Tooltip, Typography } from "antd";
import type { ColumnsType, TablePaginationConfig } from "antd/es/table";
import type { FilterValue, SorterResult } from "antd/es/table/interface";
import { useCallback, useEffect, useRef, useState } from "react";
import { useLocation, useNavigate } from "react-router";
import { toast } from "sonner";
import { ClassificationTag } from "@/analytics/pages/screens/components/ClassificationTag";
import { ingestionTaskAPI } from "@/api/ingestion";
import dataSourcesService from "@/api/services/dataSourcesService";
import { JourneyContextBar } from "@/components/journey";
import { PageHeader } from "@/components/page-header";
import { actionColumn, CompactTable, toSpringSort } from "@/components/table";
import { formatShanghaiTimestamp as formatTimestamp } from "@/utils/format";
import styles from "./AccessWorkspace.module.css";
import { runAccessPlanOperation } from "./accessPlanOperations";
import {
	type AccessHealth,
	type AccessKind,
	type AccessLifecycle,
	type AccessSourceKind,
	type AccessWorkspaceRow,
	parseAccessKind,
	toAccessWorkspaceRows,
} from "./accessWorkspaceAdapter";
import { executionStatusPresentation, isExecutionInProgress } from "./shared/executionState";
import { BatchTemplateImportModal } from "./BatchTemplateImportModal";
import { KafkaMqAccessModal } from "./KafkaMqAccessModal";

const { Text } = Typography;

const KIND_META: Record<AccessKind, { label: string }> = {
	overview: { label: "接入概览" },
	database: { label: "数据库接入" },
	api: { label: "API 接入" },
	file: { label: "离线文件接入" },
	kafka: { label: "Kafka MQ 接入" },
};

const LIFECYCLE_OPTIONS = [
	{ value: "all", label: "全部生命周期" },
	{ value: "active", label: "活跃" },
	{ value: "draft", label: "草稿" },
	{ value: "paused", label: "暂停" },
	{ value: "deleted", label: "已删除" },
	{ value: "unknown", label: "状态未识别" },
];

// 按最近一次运行结果筛选，取值沿用后端 health 参数。
const RUN_RESULT_OPTIONS = [
	{ value: "all", label: "全部运行结果" },
	{ value: "healthy", label: "成功" },
	{ value: "running", label: "运行中" },
	{ value: "attention", label: "失败或取消" },
	{ value: "not_evaluated", label: "尚未运行" },
];

const OVERVIEW_CREATE_ITEMS: MenuProps["items"] = [
	{ key: "database", icon: <DatabaseOutlined aria-hidden />, label: "数据库接入" },
	{ key: "api", icon: <LinkOutlined aria-hidden />, label: "API 接入" },
	{ key: "file", icon: <FileTextOutlined aria-hidden />, label: "离线文件接入" },
];

const renderLifecycleTag = (value: AccessLifecycle) => {
	const meta: Record<AccessLifecycle, { color?: string; label: string }> = {
		active: { color: "success", label: "活跃" },
		draft: { label: "草稿" },
		paused: { color: "warning", label: "暂停" },
		deleted: { color: "error", label: "已删除" },
		unknown: { label: "未识别" },
	};
	return <Tag color={meta[value].color}>{meta[value].label}</Tag>;
};

const renderRunResult = (status?: string) => {
	if (!status) return <Text type="secondary">尚未运行</Text>;
	const presentation = executionStatusPresentation(status);
	return <Tag color={presentation.color}>{presentation.text}</Tag>;
};

const syncModeLabel = (value: string) => {
	const normalized = String(value || "").toLowerCase();
	if (normalized.includes("kafka") || normalized.includes("realtime")) return "实时微批";
	if (normalized.includes("incremental")) return "增量同步";
	if (normalized.includes("full")) return "全量同步";
	return value || "未记录";
};

export const accessKeywordFromSearch = (search: string) => (new URLSearchParams(search).get("keyword") || "").trim();

export const accessPrefillFromSearch = (search: string) => {
	const params = new URLSearchParams(search);
	return {
		prefillSourceId: (params.get("prefillSourceId") || "").trim(),
		prefillTable: (params.get("prefillTable") || "").trim(),
	};
};

/** 列表默认排序，同时也是用户取消表头排序后的回退值。 */
const DEFAULT_SORT = "lastModifiedDate,desc";

/**
 * 表头列 key → IngestionTask 实体字段。
 * 服务端分页下只有当前页数据，排序必须由后端完成，因此仅暴露实体上真实存在的字段；
 * 「来源」「负责人 / 密级」由前端拼装派生、「运行结果」是状态分组，无法在后端排序，故不开放。
 */
export const ACCESS_SORT_FIELDS: Record<string, string> = {
	name: "name",
	syncMode: "syncMode",
	lifecycle: "status",
	lastRun: "lastExecutedAt",
};

export default function AccessWorkspace() {
	const navigate = useNavigate();
	const location = useLocation();
	const pathSegments = location.pathname.split("/").filter(Boolean);
	const kind = parseAccessKind(pathSegments[pathSegments.length - 1]);
	const initialKeyword = accessKeywordFromSearch(location.search);
	const [rows, setRows] = useState<AccessWorkspaceRow[]>([]);
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState<string>();
	const [queryInput, setQueryInput] = useState(initialKeyword);
	const [query, setQuery] = useState(initialKeyword);
	const [lifecycle, setLifecycle] = useState<AccessLifecycle | "all">("all");
	const [health, setHealth] = useState<AccessHealth | "all">("all");
	const [pagination, setPagination] = useState({ current: 1, pageSize: 10, total: 0 });
	const [sort, setSort] = useState(DEFAULT_SORT);
	const loadRequestIdRef = useRef(0);
	const [deletingKey, setDeletingKey] = useState<string>();
	const [batchModalOpen, setBatchModalOpen] = useState(false);
	const [mqModalOpen, setMqModalOpen] = useState(false);

	const load = useCallback(async () => {
		const requestId = ++loadRequestIdRef.current;
		setLoading(true);
		setError(undefined);
		try {
			const status = lifecycle !== "all" ? lifecycle : undefined;
			const [sourceSelections, taskPage] = await Promise.all([
				dataSourcesService.selections({ capability: "INGESTION_SOURCE" }),
				ingestionTaskAPI.getTasks({
					page: pagination.current - 1,
					size: pagination.pageSize,
					sort,
					status,
					sourceKind: kind === "overview" ? undefined : kind,
					query: query.trim() || undefined,
					health: health === "all" ? undefined : health,
				}),
			]);
			if (loadRequestIdRef.current !== requestId) return;
			const tasks = Array.isArray(taskPage.content) ? taskPage.content : [];
			const sources = Array.isArray(sourceSelections?.items) ? sourceSelections.items : [];
			setRows(toAccessWorkspaceRows(tasks, sources));
			setPagination((previous) => ({
				...previous,
				total: Number.isFinite(taskPage.totalElements) ? taskPage.totalElements : tasks.length,
			}));
		} catch {
			if (loadRequestIdRef.current !== requestId) return;
			setRows([]);
			setPagination((previous) => ({ ...previous, total: 0 }));
			setError("数据接入概览加载失败");
		} finally {
			if (loadRequestIdRef.current === requestId) setLoading(false);
		}
	}, [health, kind, lifecycle, pagination.current, pagination.pageSize, query, sort]);

	// biome-ignore lint/correctness/useExhaustiveDependencies: changing the route access kind must restart that workspace at page one.
	useEffect(() => {
		setPagination((previous) => ({ ...previous, current: 1 }));
	}, [kind]);

	useEffect(() => {
		const { prefillSourceId, prefillTable } = accessPrefillFromSearch(location.search);
		if (!prefillSourceId && !prefillTable) return;
		const nextParams = new URLSearchParams();
		nextParams.set("kind", "database");
		if (prefillSourceId) nextParams.set("prefillSourceId", prefillSourceId);
		if (prefillTable) nextParams.set("prefillTable", prefillTable);
		navigate(`/foundation/data-sources/access/new?${nextParams.toString()}`, { replace: true });
	}, [location.search, navigate]);

	useEffect(() => {
		const keyword = accessKeywordFromSearch(location.search);
		setQueryInput(keyword);
		setQuery(keyword);
		setPagination((previous) => ({ ...previous, current: 1 }));
	}, [location.search]);

	useEffect(() => {
		void load();
		return () => {
			loadRequestIdRef.current += 1;
		};
	}, [load]);

	const openCreate = (sourceKind: AccessSourceKind) => {
		navigate(`/foundation/data-sources/access/new?kind=${sourceKind}`);
	};

	const openDetail = (row: AccessWorkspaceRow) => {
		if (row.taskId != null) navigate(`/foundation/data-sources/access/${row.taskId}`);
	};

	const openDiagnosis = (row: AccessWorkspaceRow) => {
		if (row.taskId != null) navigate(`/foundation/data-sources/access/${row.taskId}?tab=diagnosis`);
	};

	const deleteRow = async (row: AccessWorkspaceRow) => {
		if (row.taskId == null) return;
		setDeletingKey(row.key);
		try {
			await runAccessPlanOperation("delete", row.taskId, ingestionTaskAPI);
		} catch {
			toast.error("删除失败；如任务正在运行，请等待执行结束后重试");
			return;
		} finally {
			setDeletingKey(undefined);
		}
		toast.success("接入计划已删除，历史证据已保留");
		// 删掉当前页最后一条时退回上一页，避免停在空页。
		if (rows.length === 1 && pagination.current > 1) {
			setPagination((previous) => ({ ...previous, current: previous.current - 1 }));
		} else {
			void load();
		}
	};

	const deleteBlockedReason = (row: AccessWorkspaceRow) => {
		if (row.taskId == null) return "缺少任务编号，不能删除";
		if (row.lifecycle === "deleted") return "已删除";
		if (isExecutionInProgress(row.lastExecutionStatus)) return "正在运行的计划不能删除，请等待执行结束";
		return undefined;
	};

	const syncKeyword = (value: string) => {
		const keyword = value.trim();
		setQueryInput(keyword);
		setQuery(keyword);
		setPagination((previous) => ({ ...previous, current: 1 }));
		const params = new URLSearchParams(location.search);
		if (keyword) params.set("keyword", keyword);
		else params.delete("keyword");
		navigate({ pathname: location.pathname, search: params.toString() }, { replace: true });
	};

	const columns: ColumnsType<AccessWorkspaceRow> = [
		{
			title: "接入名称",
			dataIndex: "name",
			key: "name",
			width: 180,
			sorter: true,
			render: (_, row) => (
				<Button
					className={styles.nameButton}
					type="link"
					onClick={() => openDetail(row)}
					disabled={row.taskId == null}
					title={row.taskId == null ? undefined : `任务 #${row.taskId}`}
				>
					{row.name}
				</Button>
			),
		},
		// 子页面（数据库 / API / 离线文件）每行接入方式相同，只在概览里显示该列。
		...(kind === "overview"
			? [
					{
						title: "接入方式",
						dataIndex: "kind",
						key: "kind",
						width: 90,
						render: (value: AccessSourceKind) => KIND_META[value].label.replace(/\s*接入$/, ""),
					},
				]
			: []),
		{
			// 一列只显示一种来源：数据库 / API 显示连接名，离线文件显示文件名；表数量、API 路径放在悬浮提示里。
			title: "来源",
			key: "source",
			width: 180,
			ellipsis: true,
			render: (_, row) =>
				row.sourceName ? (
					<Space size={6}>
						<Tooltip title={`${row.sourceType} · ${row.resourceSummary}`}>
							<Text>{row.sourceName}</Text>
						</Tooltip>
						{row.sourceAlert ? <Tag color="error">{row.sourceAlert}</Tag> : null}
					</Space>
				) : (
					<Text>{row.resourceSummary}</Text>
				),
		},
		{
			title: "同步模式",
			dataIndex: "syncMode",
			key: "syncMode",
			width: 100,
			sorter: true,
			render: syncModeLabel,
		},
		{
			title: "生命周期",
			dataIndex: "lifecycle",
			key: "lifecycle",
			width: 105,
			sorter: true,
			render: renderLifecycleTag,
		},
		{
			title: "运行结果",
			key: "lastResult",
			width: 90,
			render: (_, row) => renderRunResult(row.lastExecutionStatus),
		},
		{
			title: "最近运行时间",
			key: "lastRun",
			width: 160,
			sorter: true,
			defaultSortOrder: "descend",
			render: (_, row) => (row.lastExecutedAt ? formatTimestamp(row.lastExecutedAt) : "-"),
		},
		{
			title: "负责人 / 密级",
			key: "owner",
			width: 150,
			responsive: ["xxl"],
			render: (_, row) => (
				<Space size={6}>
					<Text>{row.owner}</Text>
					{row.classification ? (
						<ClassificationTag value={row.classification} size="small" />
					) : (
						<Text type="secondary">普通流程</Text>
					)}
				</Space>
			),
		},
		actionColumn<AccessWorkspaceRow>(
			(row) => {
				const blocked = deleteBlockedReason(row);
				return [
					{ key: "detail", label: "详情", disabled: row.taskId == null, onClick: () => openDetail(row) },
					...(row.kind === "api" && row.lifecycle !== "deleted"
						? [
								{
									key: "diagnose",
									label: "诊断",
									disabled: row.taskId == null,
									onClick: () => openDiagnosis(row),
									testId: "platform-access-row-diagnose",
								},
							]
						: []),
					{
						key: "delete",
						label: "删除",
						danger: true,
						disabled: blocked != null || (deletingKey != null && deletingKey !== row.key),
						loading: deletingKey === row.key,
						tooltip: blocked,
						confirm: `删除“${row.name}”？删除后停止调度，不能再编辑或执行；已落地的 ODS 数据、运行历史和审计记录会保留。`,
						confirmOkText: "删除",
						onClick: () => void deleteRow(row),
						testId: "platform-access-row-delete",
					},
				];
			},
			{ maxActions: 3 },
		),
	];

	const onTableChange = (
		next: TablePaginationConfig,
		_filters: Record<string, FilterValue | null>,
		sorter: SorterResult<AccessWorkspaceRow> | SorterResult<AccessWorkspaceRow>[],
	) => {
		// 服务端分页：表头排序必须转成 Spring Data 的 sort 参数交给后端，
		// 否则只会把当前页的 10 条重新排列。
		const nextSort = toSpringSort(sorter, ACCESS_SORT_FIELDS, DEFAULT_SORT) ?? DEFAULT_SORT;
		const nextPageSize = next.pageSize || 10;
		// 换页长度或换排序都要回到第一页，否则会停在一个不存在的页码上。
		const keepPage = nextPageSize === pagination.pageSize && nextSort === sort;
		setSort(nextSort);
		setPagination({
			current: keepPage ? next.current || 1 : 1,
			pageSize: nextPageSize,
			total: pagination.total,
		});
	};

	const createAction = (
		<Space wrap>
			<Button onClick={() => navigate("/foundation/connections")}>连接管理</Button>
			{kind === "overview" ? (
				<Button onClick={() => setMqModalOpen(true)}>Kafka MQ 接入</Button>
			) : null}
			{kind === "overview" || kind === "file" ? (
				<Button onClick={() => setBatchModalOpen(true)}>按模板批量接入</Button>
			) : null}
			{kind === "overview" ? (
				<Dropdown
					trigger={["click"]}
					menu={{
						items: OVERVIEW_CREATE_ITEMS,
						onClick: ({ key }) => openCreate(key as AccessSourceKind),
					}}
				>
					<Button type="primary">
						新建接入 <DownOutlined aria-hidden />
					</Button>
				</Dropdown>
			) : (
				<Button type="primary" onClick={() => openCreate(kind)}>
					{`新建${KIND_META[kind].label}`}
				</Button>
			)}
		</Space>
	);

	return (
		<div className={styles.workspace}>
			<PageHeader title={KIND_META[kind].label} actions={createAction} />
			<JourneyContextBar stage="integration" />

			<section className={styles.tableShell}>
				{error ? <Alert className="mb-3" type="error" showIcon message="接入任务加载失败" description={error} /> : null}
				<div className={styles.toolbar}>
					<Input.Search
						className={styles.search}
						allowClear
						value={queryInput}
						onChange={(event) => {
							const next = event.target.value;
							setQueryInput(next);
							if (!next) syncKeyword("");
						}}
						onSearch={syncKeyword}
						placeholder="搜索任务名称、目标表名、描述、接入类型或负责人"
					/>
					<Select
						className={styles.select}
						value={lifecycle}
						onChange={(value: AccessLifecycle | "all") => {
							setLifecycle(value);
							setPagination((previous) => ({ ...previous, current: 1 }));
						}}
						options={LIFECYCLE_OPTIONS}
					/>
					<Select
						className={styles.select}
						value={health}
						onChange={(value: AccessHealth | "all") => {
							setHealth(value);
							setPagination((previous) => ({ ...previous, current: 1 }));
						}}
						options={RUN_RESULT_OPTIONS}
					/>
					<span className={styles.toolbarSpacer} />
					<Button onClick={() => void load()} disabled={loading}>
						刷新
					</Button>
				</div>
				<CompactTable<AccessWorkspaceRow>
					rowKey="key"
					columns={columns}
					dataSource={rows}
					loading={loading}
					pagination={{
						current: pagination.current,
						pageSize: pagination.pageSize,
						total: pagination.total,
					}}
					onChange={onTableChange}
				/>
			</section>
			<BatchTemplateImportModal
				open={batchModalOpen}
				onClose={() => setBatchModalOpen(false)}
				onCreated={() => void load()}
			/>
			<KafkaMqAccessModal open={mqModalOpen} onClose={() => setMqModalOpen(false)} onTaskSaved={() => void load()} />
		</div>
	);
}
