import { Alert, Button, Descriptions, Empty, Modal, Space, Spin, Tabs, Tag, Tooltip } from "antd";
import type { ColumnsType, TablePaginationConfig } from "antd/es/table";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useSearchParams } from "react-router";
import { toast } from "sonner";
import {
	type IngestionChangeLogDTO,
	type IngestionExecutionDTO,
	type IngestionTaskDTO,
	type IngestionTaskRevisionDTO,
	ingestionTaskAPI,
} from "@/api/ingestion";
import type { TaskStorageApprovalSummaryDTO } from "@/api/ingestionStorageApproval";
import { PageHeader } from "@/components/page-header";
import { CompactTable } from "@/components/table";
import { useParams, useRouter } from "@/routes/hooks";
import { formatShanghaiTimestamp as formatTimestamp } from "@/utils/format";
import { AccessQualityPanel } from "./AccessGovernancePanels";
import styles from "./AccessPlanDetailPage.module.css";
import { AccessStorageApprovalPanel } from "./AccessStorageApprovalPanel";
import ApiTaskDiagnosticsPanel from "./ApiTaskDiagnosticsPanel";
import { fileWriteModeLabel } from "./accessManagedFile";
import { type AccessPlanOperation, runAccessPlanOperation } from "./accessPlanOperations";
import { extractRealtimeTaskDefaults, inferAccessKind } from "./accessPlanPayload";
import { resolveAccessRevisionView } from "./accessRevisionView";
import {
	acquireOwnedSingleFlight,
	ownsSingleFlight,
	releaseOwnedSingleFlight,
	resetOwnedSingleFlight,
} from "./accessSingleFlight";
import { accessTargetMappings, extractOdsTemplateRef, isModelBoundAccess } from "./accessTargetSummary";
import { OdsTemplateAlignmentBanner, type OdsTemplateAlignmentOutcome } from "./OdsTemplateAlignmentBanner";
import { RealtimeSyncControlPanel } from "./RealtimeSyncControlPanel";
import { ResTaskSummary } from "./ResTaskSummary";
import AccessDataFactsPanel from "./shared/AccessDataFactsPanel";
import ExecutionHistoryTable from "./shared/ExecutionHistoryTable";
import { formatExecutorCount, rejectedRowsNotice } from "./shared/executionRowStats";
import { executionExplanation, executionStatusPresentation, isExecutionInProgress } from "./shared/executionState";
import { safeAccessPlanErrorMessage } from "./useAccessPlanWizard";

const LATEST_EXECUTION_REFRESH_MS = 15_000;

const CHANGE_TYPE_LABELS: Record<string, string> = {
	TASK_CREATE: "新建任务",
	CONN_PARAM: "连接参数变更",
	CATALOG_CHANGE: "同步范围变更",
	SCHEDULE_CHANGE: "调度配置变更",
	TASK_UPDATE: "任务信息更新",
};

const CHANGE_STATUS_LABELS: Record<string, string> = {
	DONE: "已完成",
	PENDING: "待处理",
	NEEDS_REVIEW: "需复核",
	APPROVAL: "历史审批登记",
	REJECTED: "已驳回",
};

const TASK_STATUS_LABELS: Record<string, string> = {
	active: "活跃",
	draft: "草稿",
	paused: "暂停",
	deleted: "已删除",
	failed: "异常",
};

const statusTag = (status?: string) => {
	const normalized = String(status || "")
		.trim()
		.toLowerCase();
	return (
		<Tag color={normalized === "active" ? "success" : normalized === "failed" ? "error" : undefined}>
			{TASK_STATUS_LABELS[normalized] || status || "未记录"}
		</Tag>
	);
};

const executionStatusTag = (status?: string) => {
	const presentation = executionStatusPresentation(status);
	return <Tag color={presentation.color}>{presentation.text}</Tag>;
};

const changeStatusTag = (status?: string) => {
	const normalized = String(status || "")
		.trim()
		.toUpperCase();
	const color =
		normalized === "DONE" ? "success" : normalized === "REJECTED" ? "error" : normalized ? "warning" : undefined;
	return <Tag color={color}>{CHANGE_STATUS_LABELS[normalized] || status || "未记录"}</Tag>;
};

const riskTag = (risk?: string) => {
	const normalized = String(risk || "")
		.trim()
		.toUpperCase();
	if (normalized === "H") return <Tag color="error">高</Tag>;
	if (normalized === "M") return <Tag color="warning">中</Tag>;
	if (normalized === "L") return <Tag color="success">低</Tag>;
	return <Tag>未评估</Tag>;
};

const syncModeLabel = (mode?: string) => {
	const normalized = String(mode || "").toLowerCase();
	if (normalized.includes("incremental")) return "增量同步";
	if (normalized.includes("full")) return "全量同步";
	return mode || "未记录";
};

type TableMappingRow = {
	key: string;
	source: string;
	target: string;
};

const WRITE_MODE_LABELS: Record<string, string> = {
	append: "追加写入",
	insert: "追加写入",
	overwrite: "覆盖写入",
	replace: "覆盖写入",
	truncate: "覆盖写入",
	update: "更新写入",
	upsert: "更新或插入",
};

const writeStrategyLabel = (task: IngestionTaskDTO) => {
	const fileMode = inferAccessKind(task) === "file" ? fileWriteModeLabel(task, isModelBoundAccess(task)) : null;
	if (fileMode) return fileMode;
	if (isModelBoundAccess(task)) return "兼容写入目标表（不清空、不重建）";
	const writeMode = String(task.syncConfig?.writeMode || task.syncConfig?.replaceMode || "")
		.trim()
		.toLowerCase();
	return WRITE_MODE_LABELS[writeMode] || syncModeLabel(task.syncMode);
};

const targetTableSummary = (mappings: TableMappingRow[]) => {
	const targets = [
		...new Set(mappings.map((mapping) => mapping.target).filter((target) => target && target !== "未记录")),
	];
	if (!targets.length) return "未记录，请先核对任务配置";
	const visible = targets.slice(0, 5).join("、");
	return targets.length > 5 ? `${visible} 等 ${targets.length} 张表` : visible;
};

const resolveDetailTab = (value: string | null) =>
	value && ["overview", "history", "quality", "diagnosis", "changes"].includes(value) ? value : "overview";

export default function AccessPlanDetailPage() {
	const { taskId: taskIdParam } = useParams();
	const router = useRouter();
	const [searchParams] = useSearchParams();
	const parsedTaskId = Number(taskIdParam);
	const validTaskId = Number.isSafeInteger(parsedTaskId) && parsedTaskId > 0;
	const taskId = validTaskId ? parsedTaskId : 0;
	const [task, setTask] = useState<IngestionTaskDTO | null>(null);
	const [templateAlignment, setTemplateAlignment] = useState<OdsTemplateAlignmentOutcome | null>(null);
	const [latestExecution, setLatestExecution] = useState<IngestionExecutionDTO | null>(null);
	const [revisions, setRevisions] = useState<IngestionTaskRevisionDTO[]>([]);
	const [loading, setLoading] = useState(false);
	const [loadError, setLoadError] = useState<string>();
	const [latestError, setLatestError] = useState(false);
	const [revisionsError, setRevisionsError] = useState(false);
	const requestedTab = resolveDetailTab(searchParams.get("tab"));
	const [activeTab, setActiveTab] = useState(requestedTab);
	const [changes, setChanges] = useState<IngestionChangeLogDTO[]>([]);
	const [changesLoading, setChangesLoading] = useState(false);
	const [changesError, setChangesError] = useState(false);
	const [changesLoaded, setChangesLoaded] = useState(false);
	const [changesPagination, setChangesPagination] = useState({ current: 1, pageSize: 10, total: 0 });
	const [operation, setOperation] = useState<AccessPlanOperation | null>(null);
	const [storageApprovalSummary, setStorageApprovalSummary] = useState<TaskStorageApprovalSummaryDTO | null>(null);
	const detailRequestIdRef = useRef(0);
	const latestRequestIdRef = useRef(0);
	const changesRequestIdRef = useRef(0);
	const routeTaskIdRef = useRef(taskId);
	const operationLockRef = useRef<symbol | null>(null);
	const confirmExecutePromptedRef = useRef<number | null>(null);
	routeTaskIdRef.current = taskId;

	const loadLatestExecution = useCallback(async () => {
		if (!validTaskId) return;
		const requestId = ++latestRequestIdRef.current;
		try {
			const latest = await ingestionTaskAPI.getLatestExecution(taskId);
			if (latestRequestIdRef.current !== requestId || routeTaskIdRef.current !== taskId) return;
			if (latest && Number(latest.taskId) !== taskId) {
				setLatestError(true);
				return;
			}
			setLatestExecution(latest);
			setLatestError(false);
		} catch {
			if (latestRequestIdRef.current === requestId && routeTaskIdRef.current === taskId) {
				setLatestError(true);
			}
		}
	}, [taskId, validTaskId]);

	const loadDetail = useCallback(async () => {
		const requestId = ++detailRequestIdRef.current;
		changesRequestIdRef.current += 1;
		setTask(null);
		setLatestExecution(null);
		setRevisions([]);
		setLoadError(undefined);
		setLatestError(false);
		setRevisionsError(false);
		setChanges([]);
		setChangesLoaded(false);
		setChangesError(false);
		setChangesPagination({ current: 1, pageSize: 10, total: 0 });
		if (!validTaskId) {
			if (detailRequestIdRef.current === requestId) {
				setLoading(false);
				setLoadError("接入任务编号无效，无法加载详情。");
			}
			return;
		}

		setLoading(true);
		try {
			const [taskResult, revisionsResult] = await Promise.allSettled([
				ingestionTaskAPI.getTask(taskId),
				ingestionTaskAPI.getTaskRevisions(taskId),
				loadLatestExecution(),
			]);
			if (detailRequestIdRef.current !== requestId) return;
			if (taskResult.status === "rejected") {
				setTask(null);
				setLoadError("接入任务加载失败，请稍后重试。");
				return;
			}
			setTask(taskResult.value);
			if (revisionsResult.status === "fulfilled") {
				setRevisions(revisionsResult.value);
			} else {
				setRevisions([]);
				setRevisionsError(true);
			}
		} finally {
			if (detailRequestIdRef.current === requestId) {
				setLoading(false);
			}
		}
	}, [loadLatestExecution, taskId, validTaskId]);

	useEffect(() => {
		void loadDetail();
		return () => {
			detailRequestIdRef.current += 1;
			latestRequestIdRef.current += 1;
			changesRequestIdRef.current += 1;
		};
	}, [loadDetail]);

	const latestExecutionActive = isExecutionInProgress(latestExecution?.status);
	useEffect(() => {
		if (loading || !task || !latestExecutionActive) return;
		let active = true;
		let timer: number;
		const refresh = async () => {
			await loadLatestExecution();
			if (active) timer = window.setTimeout(refresh, LATEST_EXECUTION_REFRESH_MS);
		};
		timer = window.setTimeout(refresh, LATEST_EXECUTION_REFRESH_MS);
		return () => {
			active = false;
			window.clearTimeout(timer);
		};
	}, [latestExecutionActive, loadLatestExecution, loading, task]);

	// biome-ignore lint/correctness/useExhaustiveDependencies: changing the route task must reapply the requested tab even when the tab query is unchanged.
	useEffect(() => {
		setActiveTab(requestedTab);
	}, [requestedTab, taskId]);

	// biome-ignore lint/correctness/useExhaustiveDependencies: route task changes must clear an in-flight operation state.
	useEffect(() => {
		setOperation(null);
		setTemplateAlignment(null);
		setStorageApprovalSummary(null);
		resetOwnedSingleFlight(operationLockRef);
	}, [taskId]);

	useEffect(() => {
		if (task && searchParams.get("mode") === "edit") {
			router.replace(`/foundation/data-sources/access/new?kind=${inferAccessKind(task)}&editId=${task.id || taskId}`);
		}
	}, [router, searchParams, task, taskId]);

	const loadChanges = useCallback(
		async (page: number, pageSize: number) => {
			if (!validTaskId) return;
			const requestId = ++changesRequestIdRef.current;
			setChangesLoading(true);
			setChangesError(false);
			try {
				const result = await ingestionTaskAPI.getChangeLogs({
					taskId,
					page: page - 1,
					size: pageSize,
					sort: "createdDate,desc",
				});
				if (changesRequestIdRef.current !== requestId) return;
				const content = Array.isArray(result?.content) ? result.content : [];
				setChanges(content);
				setChangesPagination({
					current: typeof result?.number === "number" ? result.number + 1 : page,
					pageSize: typeof result?.size === "number" ? result.size : pageSize,
					total: typeof result?.totalElements === "number" ? result.totalElements : content.length,
				});
				setChangesLoaded(true);
			} catch {
				if (changesRequestIdRef.current !== requestId) return;
				setChanges([]);
				setChangesError(true);
				setChangesLoaded(true);
			} finally {
				if (changesRequestIdRef.current === requestId) {
					setChangesLoading(false);
				}
			}
		},
		[taskId, validTaskId],
	);

	useEffect(() => {
		if (activeTab === "changes" && task && !changesLoaded) {
			void loadChanges(1, 10);
		}
	}, [activeTab, changesLoaded, loadChanges, task]);

	const tableMappings = useMemo<TableMappingRow[]>(() => accessTargetMappings(task), [task]);

	const mappingColumns: ColumnsType<TableMappingRow> = [
		{ title: "源表 / 资源", dataIndex: "source", key: "source" },
		{ title: "目标表", dataIndex: "target", key: "target" },
	];

	const changeColumns: ColumnsType<IngestionChangeLogDTO> = [
		{
			title: "发生时间",
			dataIndex: "createdDate",
			key: "createdDate",
			width: 180,
			render: (value) => formatTimestamp(value) || "-",
		},
		{
			title: "变更类型",
			dataIndex: "changeType",
			key: "changeType",
			width: 150,
			render: (value) => CHANGE_TYPE_LABELS[String(value || "")] || value || "未记录",
		},
		{ title: "摘要", dataIndex: "summary", key: "summary", ellipsis: true },
		{ title: "风险", dataIndex: "riskLevel", key: "riskLevel", width: 100, render: riskTag },
		{ title: "状态", dataIndex: "status", key: "status", width: 110, render: changeStatusTag },
		{ title: "记录人", dataIndex: "createdBy", key: "createdBy", width: 130, render: (value) => value || "-" },
	];

	const onChangesTableChange = (pagination: TablePaginationConfig) => {
		const nextPageSize = pagination.pageSize || 10;
		const nextPage = nextPageSize === changesPagination.pageSize ? pagination.current || 1 : 1;
		void loadChanges(nextPage, nextPageSize);
	};

	const resTask = task?.sourceConfig?._fileType === "res";
	const taskDeleted = String(task?.status || "").toLowerCase() === "deleted";
	const {
		activeRevisionNumber,
		hasDraftRevision,
		canExecuteActiveRevision: activeReady,
		executeReason,
	} = resolveAccessRevisionView(task, revisions, revisionsError);
	const registeredResDraft = Boolean(
		resTask &&
			task?.sourceConfig?._resCase?.revisionId &&
			task.status === "draft" &&
			hasDraftRevision &&
			!revisionsError,
	);
	const canExecuteActiveRevision = activeReady || registeredResDraft;
	const storageApprovalBlocked = Boolean(
		!resTask &&
			storageApprovalSummary?.strictMode &&
			!storageApprovalSummary.autoApproval &&
			!storageApprovalSummary.allApproved,
	);
	const storageApprovalHint =
		storageApprovalSummary?.blockingReason || "生产入湖存储审批未通过，请先完成逐表存储审批后再执行。";
	const effectiveExecuteReason = registeredResDraft
		? "继续执行已登记的 RES 文件"
		: storageApprovalBlocked && activeReady
			? storageApprovalHint
			: executeReason;
	const taskBelongsToRoute = !task || task.id === undefined || Number(task.id) === taskId;

	const handleExecute = () => {
		if (!task || !canExecuteActiveRevision) {
			toast.error(executeReason);
			return;
		}
		if (storageApprovalBlocked) {
			toast.error(storageApprovalHint);
			return;
		}
		const operationTaskId = taskId;
		const operationOwner = Symbol("access-plan-execute");
		if (!acquireOwnedSingleFlight(operationLockRef, operationOwner)) return;
		const taskName = task.name || `任务 #${operationTaskId}`;
		const executingDifferentRevision = !resTask && hasDraftRevision && task.revisionNumber !== activeRevisionNumber;
		const targetTables = executingDifferentRevision
			? "以当前有效配置的冻结映射为准"
			: targetTableSummary(tableMappings);
		const writeStrategy = executingDifferentRevision ? "以当前有效配置的冻结策略为准" : writeStrategyLabel(task);
		Modal.confirm({
			title: "确认立即执行",
			width: 620,
			okText: "执行",
			cancelText: "取消",
			content: (
				<Space direction="vertical" size={12} className="w-full">
					<Alert
						type="warning"
						showIcon
						message="任务将按当前有效配置写入目标数据湖"
						description={
							executingDifferentRevision
								? "尚未完成文件预检的新配置不会参与本次执行。"
								: "请核对任务、目标表和写入策略；提交后可在运行历史查看进度。"
						}
					/>
					<Descriptions size="small" column={1}>
						<Descriptions.Item label="任务">{taskName}</Descriptions.Item>
						<Descriptions.Item label="任务编号">#{operationTaskId}</Descriptions.Item>
						<Descriptions.Item label="目标表">{targetTables}</Descriptions.Item>
						<Descriptions.Item label="写入策略">{writeStrategy}</Descriptions.Item>
						<Descriptions.Item label="目标类型">{task.destinationType || "未记录"}</Descriptions.Item>
					</Descriptions>
				</Space>
			),
			onOk: async () => {
				if (routeTaskIdRef.current !== operationTaskId || !ownsSingleFlight(operationLockRef, operationOwner)) {
					releaseOwnedSingleFlight(operationLockRef, operationOwner);
					return;
				}
				setOperation("execute");
				try {
					if (resTask) {
						await ingestionTaskAPI.executeTaskAsync(
							operationTaskId,
							`res-${operationTaskId}-${task.sourceConfig._fileId}`,
						);
					} else await runAccessPlanOperation("execute", operationTaskId, ingestionTaskAPI);
					if (routeTaskIdRef.current !== operationTaskId || !ownsSingleFlight(operationLockRef, operationOwner)) return;
					toast.success("任务已提交，后台正在触发执行");
					setActiveTab("history");
					await loadDetail();
				} catch (err) {
					if (routeTaskIdRef.current === operationTaskId && ownsSingleFlight(operationLockRef, operationOwner)) {
						toast.error(safeAccessPlanErrorMessage(err, "任务提交失败，请稍后重试"));
					}
				} finally {
					const released = releaseOwnedSingleFlight(operationLockRef, operationOwner);
					if (released && routeTaskIdRef.current === operationTaskId) setOperation(null);
				}
			},
			onCancel: () => releaseOwnedSingleFlight(operationLockRef, operationOwner),
		});
	};

	// A new file period saved from the wizard comes back with confirm=execute: open the same confirmation once.
	useEffect(() => {
		if (searchParams.get("confirm") !== "execute" || loading || !task || !taskBelongsToRoute) return;
		if (confirmExecutePromptedRef.current === taskId) return;
		confirmExecutePromptedRef.current = taskId;
		router.replace(`/foundation/data-sources/access/${taskId}`);
		handleExecute();
	});

	const handleDelete = () => {
		if (!task || taskDeleted) return;
		const operationTaskId = taskId;
		const operationOwner = Symbol("access-plan-delete");
		if (!acquireOwnedSingleFlight(operationLockRef, operationOwner)) return;
		Modal.confirm({
			title: "确认删除接入计划",
			width: 620,
			okText: "删除",
			okButtonProps: { danger: true },
			cancelText: "取消",
			content: (
				<Space direction="vertical" size={12} className="w-full">
					<Alert
						type="warning"
						showIcon
						message={`将删除计划“${task.name || `任务 #${operationTaskId}`}”并停止后续调度`}
						description="正在运行的计划不能删除；删除后不能再编辑或执行，已落地的 ODS 数据不会被清空，运行历史、变更记录和审计证据仍会保留。"
					/>
					<Descriptions size="small" column={1}>
						<Descriptions.Item label="任务编号">#{operationTaskId}</Descriptions.Item>
						<Descriptions.Item label="当前状态">{statusTag(task.status)}</Descriptions.Item>
					</Descriptions>
				</Space>
			),
			onOk: async () => {
				if (routeTaskIdRef.current !== operationTaskId || !ownsSingleFlight(operationLockRef, operationOwner)) {
					releaseOwnedSingleFlight(operationLockRef, operationOwner);
					return;
				}
				setOperation("delete");
				try {
					await runAccessPlanOperation("delete", operationTaskId, ingestionTaskAPI);
					if (routeTaskIdRef.current !== operationTaskId || !ownsSingleFlight(operationLockRef, operationOwner)) return;
					toast.success("接入计划已删除，历史证据已保留");
					router.push("/foundation/data-sources");
				} catch {
					if (routeTaskIdRef.current === operationTaskId && ownsSingleFlight(operationLockRef, operationOwner)) {
						toast.error("删除失败；如任务正在运行，请等待执行结束后重试");
					}
				} finally {
					const released = releaseOwnedSingleFlight(operationLockRef, operationOwner);
					if (released && routeTaskIdRef.current === operationTaskId) setOperation(null);
				}
			},
			onCancel: () => releaseOwnedSingleFlight(operationLockRef, operationOwner),
		});
	};

	const returnToFiles = taskBelongsToRoute && task && inferAccessKind(task) === "file";
	const returnPath = returnToFiles ? "/foundation/data-sources/files" : "/foundation/data-sources";
	const returnLabel = "返回";
	const realtimeDefaults = useMemo(
		() => (taskBelongsToRoute && task ? extractRealtimeTaskDefaults(task) : undefined),
		[task, taskBelongsToRoute],
	);

	if ((loading && !task) || !taskBelongsToRoute) {
		return (
			<div className={styles.centerState}>
				<Spin tip="正在加载接入任务" />
			</div>
		);
	}

	if (!task) {
		return (
			<div className={styles.page}>
				<PageHeader
					title="接入任务详情"
					actions={<Button onClick={() => router.push(returnPath)}>{returnLabel}</Button>}
				/>
				<Alert
					type="error"
					showIcon
					message="无法展示接入任务"
					description={loadError || "接入任务不存在或不可访问。"}
				/>
			</div>
		);
	}

	const odsTemplateRef = extractOdsTemplateRef(task);
	const kind = inferAccessKind(task);
	const editPath = `/foundation/data-sources/access/new?kind=${kind}&editId=${task.id || taskId}`;
	const latestFailure =
		latestExecution?.status?.trim().toLowerCase() === "failed"
			? executionExplanation(latestExecution.errorMessage).trim()
			: "";

	const overview = (
		<div className={styles.tabStack}>
			{resTask && <ResTaskSummary key={taskId} task={task} latest={latestExecution} />}
			<OdsTemplateAlignmentBanner
				taskId={taskId}
				task={task}
				odsTemplateRef={odsTemplateRef}
				disabled={taskDeleted || operation !== null}
				result={templateAlignment}
				onAligned={(result) => {
					if (routeTaskIdRef.current !== result.taskId) return;
					setTemplateAlignment(result);
					void loadDetail();
				}}
				onEdit={kind === "file" && !resTask && !isModelBoundAccess(task) ? () => router.push(editPath) : undefined}
			/>
			<AccessDataFactsPanel
				taskId={taskId}
				key={`${taskId}:${latestExecution?.id || ""}:${latestExecution?.status || ""}:${task.lastModifiedDate || ""}`}
				onRefreshLatestExecution={loadLatestExecution}
			/>
			{latestError ? (
				<Alert type="error" showIcon message="最新运行状态加载失败" description="请稍后刷新重试。" />
			) : null}
			{revisionsError ? (
				<Alert
					type="error"
					showIcon
					message="有效配置状态加载失败"
					description="无法确认当前生效版本，请刷新后重试。"
				/>
			) : null}
			<section className={styles.section}>
				<div className={styles.sectionHeading}>
					<h2>接入配置摘要</h2>
				</div>
				<Descriptions size="small" column={{ xs: 1, sm: 2, xl: 3 }}>
					<Descriptions.Item label="任务编号">#{task.id || taskId}</Descriptions.Item>
					<Descriptions.Item label="接入方式">{task.sourceType || "未记录"}</Descriptions.Item>
					<Descriptions.Item label="写入方式">{writeStrategyLabel(task)}</Descriptions.Item>
					<Descriptions.Item label="源数据源">{task.sourceDataSourceId || "未关联"}</Descriptions.Item>
					<Descriptions.Item label="目标类型">{task.destinationType || "未记录"}</Descriptions.Item>
					<Descriptions.Item label="调度表达式">{task.syncSchedule || "手动触发"}</Descriptions.Item>
					<Descriptions.Item label="创建人">{task.createdBy || "未记录"}</Descriptions.Item>
					<Descriptions.Item label="最近修改">{formatTimestamp(task.lastModifiedDate) || "未记录"}</Descriptions.Item>
					<Descriptions.Item label="默认策略版本">
						{task.defaultPolicyVersion ? `v${task.defaultPolicyVersion}` : "未记录"}
					</Descriptions.Item>
					<Descriptions.Item label="有效配置校验">
						{task.effectiveConfigChecksum ? task.effectiveConfigChecksum.slice(0, 12) : "未记录"}
					</Descriptions.Item>
				</Descriptions>
			</section>

			<section className={styles.section}>
				<div className={styles.sectionHeading}>
					<h2>最近运行</h2>
				</div>
				{latestExecution ? (
					<>
						<div className={styles.runStrip}>
							<div>
								<span>状态</span>
								{executionStatusTag(latestExecution.status)}
							</div>
							<div>
								<span>执行编号</span>
								<strong>{latestExecution.executionId || latestExecution.id}</strong>
							</div>
							<div>
								<span>开始时间</span>
								<strong>{formatTimestamp(latestExecution.startTime) || "-"}</strong>
							</div>
							<div>
								<span>写入行数</span>
								<strong>{formatExecutorCount(latestExecution.rowsWritten)}</strong>
							</div>
							<div>
								<span>错误行数</span>
								<strong>{formatExecutorCount(latestExecution.rowsFailed)}</strong>
							</div>
						</div>
						{latestFailure ? <Alert type="error" showIcon message={latestFailure} /> : null}
						{rejectedRowsNotice(latestExecution) ? (
							<Alert type="error" showIcon message={rejectedRowsNotice(latestExecution)} />
						) : null}
					</>
				) : (
					<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="尚无运行记录" />
				)}
			</section>

			<section className={styles.section}>
				<div className={styles.sectionHeading}>
					<h2>同步范围</h2>
				</div>
				<CompactTable<TableMappingRow>
					rowKey="key"
					columns={mappingColumns}
					dataSource={tableMappings}
					pagination={tableMappings.length > 10 ? { pageSize: 10 } : false}
					locale={{ emptyText: "任务未记录表级映射" }}
				/>
			</section>

			{!resTask && (
				<AccessStorageApprovalPanel
					taskId={taskId}
					disabled={taskDeleted || operation !== null}
					revisionKey={`${task.lastModifiedDate || ""}:${task.effectiveConfigChecksum || ""}:${latestExecution?.id || ""}`}
					onSummaryChange={setStorageApprovalSummary}
				/>
			)}

			{kind === "database" || kind === "kafka" ? (
				<RealtimeSyncControlPanel
					taskId={taskId}
					disabled={taskDeleted}
					defaultMode={kind === "kafka" ? "KAFKA_STREAM" : "DB_MICRO_BATCH"}
					taskDefaults={realtimeDefaults}
				/>
			) : null}
		</div>
	);

	const changeLog = (
		<div className={styles.tabStack}>
			{changesError ? <Alert type="error" showIcon message="变更记录加载失败" description="请刷新后重试。" /> : null}
			<section className={styles.section}>
				<div className={styles.sectionHeading}>
					<h2>接入变更记录</h2>
					<Button disabled={changesLoading} onClick={() => void loadChanges(1, changesPagination.pageSize)}>
						刷新
					</Button>
				</div>
				<CompactTable<IngestionChangeLogDTO>
					rowKey={(row) => row.id || `${row.createdDate || "change"}-${row.changeType}`}
					columns={changeColumns}
					dataSource={changes}
					loading={changesLoading}
					pagination={{
						current: changesPagination.current,
						pageSize: changesPagination.pageSize,
						total: changesPagination.total,
					}}
					onChange={onChangesTableChange}
					locale={{ emptyText: changesLoaded ? "暂无变更记录" : "正在读取变更记录" }}
				/>
			</section>
		</div>
	);

	const effectiveActiveTab = activeTab === "diagnosis" && kind !== "api" ? "overview" : activeTab;

	return (
		<div className={styles.page}>
			<PageHeader
				title={task.name || "接入任务详情"}
				actions={
					<Space wrap>
						<Button onClick={() => router.push(returnPath)}>{returnLabel}</Button>
						<Button
							disabled={resTask || taskDeleted || operation !== null}
							title={resTask ? "已确认的 RES 修订不能修改" : undefined}
							onClick={() => router.push(editPath)}
						>
							编辑
						</Button>
						{kind === "file" ? (
							<Tooltip title={`换一个文件后执行，写入方式：${writeStrategyLabel(task)}`}>
								<Button
									disabled={taskDeleted || operation !== null}
									onClick={() =>
										router.push(
											resTask
												? "/foundation/data-sources/access/new?kind=file&format=res"
												: `/foundation/data-sources/access/new?kind=file&editId=${task.id || taskId}&next=execute`,
										)
									}
									data-testid="platform-access-new-file-period"
								>
									上传新文件
								</Button>
							</Tooltip>
						) : null}
						<Tooltip title={effectiveExecuteReason}>
							<Button
								type="primary"
								loading={operation === "execute"}
								disabled={
									taskDeleted ||
									!canExecuteActiveRevision ||
									storageApprovalBlocked ||
									operation !== null ||
									(resTask && latestExecution?.status?.toLowerCase() === "success")
								}
								onClick={() => void handleExecute()}
								data-testid="platform-access-execute"
							>
								执行
							</Button>
						</Tooltip>
						<Button
							danger
							loading={operation === "delete"}
							disabled={taskDeleted || operation !== null}
							onClick={handleDelete}
							data-testid="platform-access-delete"
						>
							删除
						</Button>
						<Button
							onClick={() => {
								setTemplateAlignment(null);
								void loadDetail();
							}}
							disabled={loading || operation !== null}
						>
							刷新
						</Button>
					</Space>
				}
			/>

			<section className={styles.identityBar}>
				<div className={styles.identityMain}>
					<span className={styles.eyebrow}>接入任务 #{task.id || taskId}</span>
					{task.description ? <p>{task.description}</p> : null}
				</div>
				<div className={styles.identityTags}>{statusTag(task.status)}</div>
			</section>

			<Tabs
				className={styles.tabs}
				activeKey={effectiveActiveTab}
				onChange={setActiveTab}
				items={[
					{ key: "overview", label: "概览", children: overview },
					{ key: "history", label: "运行历史", children: <ExecutionHistoryTable taskId={taskId} /> },
					{
						key: "quality",
						label: inferAccessKind(task) === "file" ? "文件预检" : "异常数据",
						children: (
							<AccessQualityPanel task={task} latestExecution={latestExecution} onTaskChanged={() => loadDetail()} />
						),
					},
					...(kind === "api"
						? [
								{
									key: "diagnosis",
									label: "接口诊断",
									children: <ApiTaskDiagnosticsPanel key={task.id || taskId} task={task} disabled={taskDeleted} />,
								},
							]
						: []),
					{ key: "changes", label: "变更记录", children: changeLog },
				]}
			/>
		</div>
	);
}
