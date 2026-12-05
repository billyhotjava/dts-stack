import {
	Alert,
	Button,
	Card,
	DatePicker,
	Form,
	Input,
	Modal,
	message,
	Progress,
	Segmented,
	Select,
	Space,
	Spin,
	Tag,
	Tooltip,
	Typography,
} from "antd";
import { useEffect, useMemo, useRef, useState } from "react";
import {
	type IngestionExecutionDTO,
	type IngestionExecutionLog,
	type IngestionHistorySyncDTO,
	type IngestionIncrementalAuditDTO,
	type IngestionIncrementalStateDTO,
	type IngestionTaskDTO,
	ingestionTaskAPI,
} from "@/api/ingestion";
import { CompactTable } from "@/components/table";
import { formatShanghaiTimestamp as formatTimestamp } from "@/utils/format";
import { normalizeText } from "@/utils/textUtils";
import ExecutionNotificationCell from "./ExecutionNotificationCell";
import ExecutionFileSourceButton from "./ExecutionFileSourceButton";
import RuntimeArtifactButton from "./RuntimeArtifactButton";
import { formatExecutorCount, rejectedRowsNotice } from "./executionRowStats";
import { executionExplanation, executionStatusPresentation, isExecutionInProgress } from "./executionState";
import { resolveAsyncRunSubmitFeedback } from "./transformCreateAsyncRun.helpers";

type ExecutionProgressView = {
	status: "active" | "normal" | "success" | "exception";
	stage: string;
	detail: string;
	terminal: boolean;
};

const GOVERNANCE_FAILURE_FILTER = "GOVERNANCE_LIMIT,GOVERNANCE_QUEUE_TIMEOUT";

interface ExecutionHistoryTableProps {
	taskId: number;
}

export default function ExecutionHistoryTable({ taskId }: ExecutionHistoryTableProps) {
	const [task, setTask] = useState<IngestionTaskDTO | null>(null);
	const [executions, setExecutions] = useState<IngestionExecutionDTO[]>([]);
	const [loading, setLoading] = useState(false);
	const [historySync, setHistorySync] = useState<IngestionHistorySyncDTO | null>(null);
	const [historySyncUnavailable, setHistorySyncUnavailable] = useState(false);
	const [pagination, setPagination] = useState({ current: 1, pageSize: 10, total: 0 });
	const [statusFilter, setStatusFilter] = useState<string | undefined>(undefined);
	const [failureCategoryFilter, setFailureCategoryFilter] = useState<string | undefined>(undefined);
	const [failureQuickFilter, setFailureQuickFilter] = useState<"all" | "governance">("all");
	const [logVisible, setLogVisible] = useState(false);
	const [logLoading, setLogLoading] = useState(false);
	const [logContent, setLogContent] = useState("");
	const [logMeta, setLogMeta] = useState<IngestionExecutionLog | null>(null);
	const [activeExecution, setActiveExecution] = useState<IngestionExecutionDTO | null>(null);
	const [logKeyword, setLogKeyword] = useState("");
	const [logScope, setLogScope] = useState<"single" | "all">("single");
	const [executeSubmitting, setExecuteSubmitting] = useState(false);
	const [cancellingExecutionId, setCancellingExecutionId] = useState<number | null>(null);
	const [executeProgressOpen, setExecuteProgressOpen] = useState(false);
	const [executeProgress, setExecuteProgress] = useState<ExecutionProgressView>({
		status: "active",
		stage: "等待提交",
		detail: "",
		terminal: false,
	});
	const [latestExecution, setLatestExecution] = useState<IngestionExecutionDTO | null>(null);
	const [incrementalStates, setIncrementalStates] = useState<IngestionIncrementalStateDTO[]>([]);
	const [incrementalStatesLoading, setIncrementalStatesLoading] = useState(false);
	const [incrementalAudits, setIncrementalAudits] = useState<IngestionIncrementalAuditDTO[]>([]);
	const [incrementalAuditsLoading, setIncrementalAuditsLoading] = useState(false);
	const [auditDetailVisible, setAuditDetailVisible] = useState(false);
	const [auditDetailLoading, setAuditDetailLoading] = useState(false);
	const [auditDetailRows, setAuditDetailRows] = useState<IngestionIncrementalAuditDTO[]>([]);
	const [auditDetailExecution, setAuditDetailExecution] = useState<IngestionExecutionDTO | null>(null);
	const [auditFrom, setAuditFrom] = useState<string | undefined>();
	const [auditTo, setAuditTo] = useState<string | undefined>();
	const [backfillOpen, setBackfillOpen] = useState(false);
	const [backfillSubmitting, setBackfillSubmitting] = useState(false);
	const [backfillForm] = Form.useForm();
	const executePollTimerRef = useRef<number | null>(null);
	const executePollGenerationRef = useRef(0);
	const executionsRequestRef = useRef(0);
	const currentTaskIdRef = useRef(taskId);
	currentTaskIdRef.current = taskId;

	useEffect(() => {
		if (taskId) {
			loadTask();
			loadExecutions();
		}
	}, [taskId, pagination.current, pagination.pageSize, statusFilter, failureCategoryFilter]);

	useEffect(() => {
		if (!task?.id) {
			setIncrementalStates([]);
			setIncrementalAudits([]);
			return;
		}
		if (normalizeText(task.syncMode).toLowerCase() !== "incremental") {
			setIncrementalStates([]);
			setIncrementalAudits([]);
			return;
		}
		void loadIncrementalStates(Number(task.id));
		const executionIds = executions.map((it) => it.id).filter((it): it is number => typeof it === "number");
		void loadIncrementalAudits(Number(task.id), undefined, true, executionIds);
	}, [task?.id, task?.syncMode, executions, auditFrom, auditTo]);

	useEffect(() => {
		setExecuteProgressOpen(false);
		setLatestExecution(null);
		return () => {
			executePollGenerationRef.current++;
			executionsRequestRef.current++;
			if (executePollTimerRef.current !== null) {
				window.clearTimeout(executePollTimerRef.current);
				executePollTimerRef.current = null;
			}
		};
	}, [taskId]);

	const loadHistorySync = async () => {
		try {
			const fact = await ingestionTaskAPI.getHistorySync(taskId);
			if (currentTaskIdRef.current !== taskId) return;
			if (!fact || typeof fact.status !== "string" || typeof fact.message !== "string")
				throw new Error("HISTORY_SYNC_RESPONSE_INVALID");
			setHistorySync(fact);
			setHistorySyncUnavailable(false);
		} catch {
			// A status-read failure must remain visible while the saved execution page stays usable.
			if (currentTaskIdRef.current === taskId) setHistorySyncUnavailable(true);
		}
	};

	const loadTask = async () => {
		try {
			const result = await ingestionTaskAPI.getTask(taskId);
			if (currentTaskIdRef.current === taskId) setTask(result);
		} catch (error: any) {
			message.error("加载任务信息失败: " + (error.message || "未知错误"));
		}
	};

	const loadExecutions = async () => {
		const request = ++executionsRequestRef.current;
		setLoading(true);
		void loadHistorySync();
		try {
			const result = await ingestionTaskAPI.getExecutions(taskId, {
				page: pagination.current - 1,
				size: pagination.pageSize,
				sort: "createdAt,desc",
				status: statusFilter,
				failureCategory: failureCategoryFilter,
			});
			if (request !== executionsRequestRef.current || currentTaskIdRef.current !== taskId) return;
			if (
				!result ||
				!Array.isArray(result.content) ||
				!Number.isInteger(result.totalElements) ||
				result.totalElements < 0
			)
				throw new Error("运行历史暂时无法读取，请稍后重试。");
			setExecutions(result.content);
			setPagination((prev) => ({ ...prev, total: result.totalElements }));
		} catch (error: any) {
			if (request === executionsRequestRef.current) message.error("加载执行历史失败: " + (error.message || "未知错误"));
		} finally {
			if (request === executionsRequestRef.current) setLoading(false);
		}
	};

	const hasActiveExecutions = executions.some((execution) => isExecutionInProgress(execution.status));
	const hasCancellingExecutions = executions.some(
		(execution) => normalizeText(execution.status).toLowerCase() === "cancel_requested",
	);
	useEffect(() => {
		if (!hasActiveExecutions) return;
		let active = true;
		let timer: number;
		const refresh = async () => {
			await loadExecutions();
			if (active) timer = window.setTimeout(refresh, hasCancellingExecutions ? 5000 : 15000);
		};
		timer = window.setTimeout(refresh, hasCancellingExecutions ? 5000 : 15000);
		return () => {
			active = false;
			window.clearTimeout(timer);
		};
	}, [
		taskId,
		hasActiveExecutions,
		hasCancellingExecutions,
		pagination.current,
		pagination.pageSize,
		statusFilter,
		failureCategoryFilter,
	]);

	const handleCancelExecution = (record: IngestionExecutionDTO) => {
		const pending = normalizeText(record.status).toLowerCase() === "cancel_requested";
		Modal.confirm({
			title: pending ? "重新请求取消本次运行？" : "取消本次运行？",
			content: "系统将请求停止本次运行。停止确认前仍显示取消中，已写入的数据按本次接入方式保留。",
			okText: pending ? "重新请求取消" : "取消运行",
			cancelText: "返回",
			onOk: async () => {
				let result: IngestionExecutionDTO;
				setCancellingExecutionId(record.id);
				try {
					result = await ingestionTaskAPI.cancelExecution(taskId, record.id);
				} catch (error: any) {
					message.error("提交取消请求失败：" + (error.message || "请稍后重试"));
					throw error; // Keep the confirmation dialog open after a rejected command.
				} finally {
					setCancellingExecutionId(null);
				}
				setExecutions((rows) => rows.map((row) => (row.id === result.id ? result : row)));
				const status = normalizeText(result.status).toLowerCase();
				if (status === "cancelled") message.success("本次运行已取消，写入已停止");
				else if (status === "cancel_requested") message.info("取消请求已提交，等待写入停止确认");
				else message.info("运行状态已更新，请查看执行记录");
				// Refresh failures are presented by loadExecutions; they do not change the command outcome.
				void loadExecutions();
			},
		});
	};

	const loadIncrementalStates = async (tid: number, silent?: boolean) => {
		try {
			if (!silent) {
				setIncrementalStatesLoading(true);
			}
			const states = await ingestionTaskAPI.getIncrementalStates(tid);
			setIncrementalStates(Array.isArray(states) ? states : []);
		} catch (error: any) {
			setIncrementalStates([]);
			message.error("加载增量检查点失败: " + (error.message || "未知错误"));
		} finally {
			if (!silent) {
				setIncrementalStatesLoading(false);
			}
		}
	};

	const loadIncrementalAudits = async (
		tid: number,
		executionId?: number,
		silent?: boolean,
		executionIds?: number[],
	) => {
		try {
			if (!silent) {
				setIncrementalAuditsLoading(true);
			}
			if (!executionId && (!executionIds || !executionIds.length)) {
				setIncrementalAudits([]);
				return;
			}
			const result = await ingestionTaskAPI.getIncrementalAuditsPage(tid, {
				executionId,
				executionIds,
				from: auditFrom,
				to: auditTo,
				page: 0,
				size: 2000,
				sort: "createdAt,desc",
			});
			const content = Array.isArray(result?.content) ? result.content : [];
			setIncrementalAudits(content);
		} catch (error: any) {
			setIncrementalAudits([]);
			message.error("加载增量审计失败: " + (error.message || "未知错误"));
		} finally {
			if (!silent) {
				setIncrementalAuditsLoading(false);
			}
		}
	};

	/** Adaptive polling: starts fast, slows down over time. Never hard-stops. */
	const adaptivePollDelay = (elapsedMs: number): number => {
		if (elapsedMs < 30_000) return 3_000; // first 30s: every 3s
		if (elapsedMs < 120_000) return 5_000; // 30s-2min: every 5s
		if (elapsedMs < 300_000) return 10_000; // 2-5min: every 10s
		return 30_000; // >5min: every 30s
	};

	const stopExecutePolling = () => {
		executePollGenerationRef.current++;
		if (executePollTimerRef.current !== null) {
			window.clearTimeout(executePollTimerRef.current);
			executePollTimerRef.current = null;
		}
	};

	const mapExecutionProgress = (execution: IngestionExecutionDTO | null): ExecutionProgressView => {
		if (!execution) {
			return {
				status: "active",
				stage: "等待执行记录",
				detail: "任务已提交，正在读取本次执行状态。",
				terminal: false,
			};
		}
		const normalized = normalizeText(execution.status).toLowerCase();
		if (normalized === "success") {
			return {
				status: "success",
				stage: "执行成功",
				detail: "任务已执行完成。",
				terminal: true,
			};
		}
		if (normalized === "failed" || normalized === "error" || normalized === "timeout") {
			return {
				status: "exception",
				stage: "执行失败",
				detail: executionExplanation(execution.errorMessage) || "执行失败，请查看日志。",
				terminal: true,
			};
		}
		if (
			normalized === "running" &&
			["COMMIT_UNCONFIRMED", "API_COMMIT_PENDING"].includes(execution.failureCategory || "")
		) {
			return {
				status: "active",
				stage: "批次待核查",
				detail: executionExplanation(execution.errorMessage) || "正在核对本批次是否已生效，请勿重复运行。",
				terminal: false,
			};
		}
		if (normalized === "running" && execution.errorMessage?.startsWith("RUNTIME_WRITER_STOP_PENDING")) {
			return {
				status: "active",
				stage: "正在确认写入停止",
				detail: executionExplanation(execution.errorMessage),
				terminal: false,
			};
		}
		if (normalized === "cancel_requested") {
			return {
				status: "active",
				stage: "取消中",
				detail: executionExplanation(execution.errorMessage) || "取消请求已提交，等待写入停止确认。",
				terminal: false,
			};
		}
		if (normalized === "cancelled" || normalized === "canceled") {
			return {
				status: "normal",
				stage: "已取消",
				detail: "本次运行已取消，写入已停止。",
				terminal: true,
			};
		}
		if (normalized === "preparing") {
			if (execution.resourceReserved === false)
				return {
					status: "active",
					stage: "等待可用资源",
					detail: executionExplanation(execution.errorMessage) || "本次运行正在等待资源，尚未开始准备作业。",
					terminal: false,
				};
			if (execution.resourceReserved === true && !execution.preparationStartedAt)
				return {
					status: "active",
					stage: "等待准备作业",
					detail: "已取得运行资源，正在等待准备线程。",
					terminal: false,
				};
			return {
				status: "active",
				stage: "准备执行",
				detail: executionExplanation(execution.errorMessage) || "正在校验来源与目标并准备采集作业。",
				terminal: false,
			};
		}
		if (normalized === "pending" || normalized === "queued")
			return {
				status: "active",
				stage: "等待执行",
				detail: executionExplanation(execution.errorMessage) || "本次运行尚未开始。",
				terminal: false,
			};
		return {
			status: "active",
			stage: normalized === "running" ? "执行中" : "等待状态确认",
			detail:
				normalized === "running" ? "已提交执行，正在同步本次运行状态。" : "当前状态尚未识别，请查看本次执行记录。",
			terminal: false,
		};
	};

	const startExecuteProgressPolling = (tid: number, executionId: number | undefined, pollIntervalMs?: number) => {
		stopExecutePolling();
		if (!Number.isSafeInteger(executionId) || Number(executionId) <= 0) {
			message.warning("本次提交未返回执行编号，请刷新执行列表核查，避免重复提交。");
			void loadExecutions();
			return;
		}
		const submittedExecutionId = Number(executionId);
		const generation = executePollGenerationRef.current;
		const startTime = Date.now();
		setExecuteProgressOpen(true);
		setLatestExecution(null);
		setExecuteProgress({
			status: "active",
			stage: "任务已提交",
			detail: "正在后台触发执行。",
			terminal: false,
		});
		let slowNotified = false;

		const pollOnce = async () => {
			if (generation !== executePollGenerationRef.current) return;
			const elapsed = Date.now() - startTime;
			if (elapsed > 5 * 60 * 1000 && !slowNotified) {
				slowNotified = true;
				message.info("执行时间较长，已切换为低频刷新");
			}
			try {
				const execution = await ingestionTaskAPI.getExecution(tid, submittedExecutionId);
				if (generation !== executePollGenerationRef.current) return;
				if (execution.id !== submittedExecutionId || execution.taskId !== tid)
					throw new Error("执行记录与本次提交不一致");
				setLatestExecution(execution);
				const next = mapExecutionProgress(execution);
				setExecuteProgress(next);
				if (next.terminal) {
					stopExecutePolling();
					void loadTask();
					void loadExecutions();
					if (task?.id && normalizeText(task.syncMode).toLowerCase() === "incremental") {
						void loadIncrementalStates(Number(task.id), true);
						const executionIds = executions.map((it) => it.id).filter((it): it is number => typeof it === "number");
						void loadIncrementalAudits(Number(task.id), undefined, true, executionIds);
					}
					return;
				}
			} catch {
				if (generation !== executePollGenerationRef.current) return;
				setExecuteProgress((prev) => ({ ...prev, detail: "暂时无法读取本次执行状态，稍后继续同步；请勿重复提交。" }));
			}
			if (generation !== executePollGenerationRef.current) return;
			const elapsed2 = Date.now() - startTime;
			const hint = Number.isFinite(pollIntervalMs) ? Math.max(1000, Math.min(30000, Number(pollIntervalMs))) : 0;
			executePollTimerRef.current = window.setTimeout(pollOnce, Math.max(hint, adaptivePollDelay(elapsed2)));
		};

		void pollOnce();
	};

	const handleExecute = async () => {
		if (!task?.id) return;
		setExecuteSubmitting(true);
		try {
			const submit = await ingestionTaskAPI.executeTaskAsync(Number(task.id));
			message.success("任务已提交，后台正在触发执行");
			startExecuteProgressPolling(Number(task.id), submit.executionId, submit.pollIntervalMs);
		} catch (error: any) {
			const feedback = resolveAsyncRunSubmitFeedback(error, "execute");
			if (feedback.level === "warning") {
				message.warning(feedback.message);
				return;
			}
			message.error(feedback.message);
		} finally {
			setExecuteSubmitting(false);
		}
	};

	const submitRetry = async (record: IngestionExecutionDTO, mode: "FAILED_ONLY" | "FULL_RERUN") => {
		try {
			const submit = await ingestionTaskAPI.retryExecutionAsync(taskId, record.id, { mode });
			message.success(mode === "FULL_RERUN" ? "已提交整批重跑任务" : "已提交失败重试任务");
			startExecuteProgressPolling(taskId, submit.retryExecutionId, submit.pollIntervalMs);
		} catch (error: any) {
			const feedback = resolveAsyncRunSubmitFeedback(error, "retry");
			if (feedback.level === "warning") {
				message.warning(feedback.message);
				return;
			}
			message.error(feedback.message);
		}
	};

	const handleFullRerun = (record: IngestionExecutionDTO) => {
		Modal.confirm({
			title: "确认整批重跑",
			content: "将按当前生效的接入配置重新执行全部数据，确认继续？",
			okText: "确认重跑",
			onOk: () => submitRetry(record, "FULL_RERUN"),
		});
	};

	const parseSyncConfig = (): Record<string, any> => {
		const config = (task?.syncConfig ?? {}) as any;
		if (typeof config === "string") {
			try {
				return JSON.parse(config) || {};
			} catch {
				return {};
			}
		}
		return config && typeof config === "object" ? config : {};
	};

	const resolveDefaultBackfillColumn = (): string => {
		const syncConfig = parseSyncConfig();
		return (
			normalizeText(syncConfig.incrementalColumn) ||
			normalizeText(syncConfig.reader?.incrementalColumn) ||
			normalizeText(syncConfig.backfillColumn)
		);
	};

	const isTimeWindowBackfillSupported = (): boolean => {
		if (normalizeText(task?.syncMode).toLowerCase() !== "incremental") {
			return false;
		}
		const syncConfig = parseSyncConfig();
		const type = normalizeText(syncConfig.incrementalType).toLowerCase();
		return !["number", "numeric", "integer", "bigint", "long", "int"].includes(type);
	};

	const openBackfillModal = () => {
		if (!isTimeWindowBackfillSupported()) {
			message.warning("主键/数值增量暂不支持时间窗口回填，请使用整批重跑");
			return;
		}
		backfillForm.setFieldsValue({ column: resolveDefaultBackfillColumn() || undefined, window: undefined });
		setBackfillOpen(true);
	};

	const submitBackfill = async () => {
		if (!task?.id) return;
		try {
			const values = await backfillForm.validateFields();
			const [windowStart, windowEnd] = values.window || [];
			const start = windowStart?.toISOString?.();
			const end = windowEnd?.toISOString?.();
			if (!start || !end) {
				message.warning("请选择有效的回填窗口");
				return;
			}
			setBackfillSubmitting(true);
			const submit = await ingestionTaskAPI.backfillTask(Number(task.id), {
				windowStart: start,
				windowEnd: end,
				column: normalizeText(values.column) || undefined,
			});
			message.success("窗口回填已提交");
			setBackfillOpen(false);
			startExecuteProgressPolling(Number(task.id), submit.executionId, submit.pollIntervalMs);
			void loadExecutions();
		} catch (error: any) {
			if (error?.errorFields) return;
			const feedback = resolveAsyncRunSubmitFeedback(error, "backfill");
			if (feedback.level === "warning") {
				message.warning(feedback.message);
				return;
			}
			message.error(feedback.message);
		} finally {
			setBackfillSubmitting(false);
		}
	};

	const loadLog = async (record: IngestionExecutionDTO, opts?: { silent?: boolean }) => {
		try {
			if (!opts?.silent) {
				setLogVisible(true);
			}
			setActiveExecution(record);
			setLogLoading(true);
			const result = await ingestionTaskAPI.getExecutionLog(taskId, record.id, {
				tryNumber: 1,
				keyword: normalizeText(logKeyword) || undefined,
				scope: logScope,
			});
			setLogMeta(result);
			const logText = String(result?.log || "");
			const fallbackError = [result?.errorMessage, result?.failureAdvice].filter(Boolean).join("\n");
			const content = logText || fallbackError || String(result?.message || "");
			setLogContent(content);
		} catch (error: any) {
			if (!opts?.silent) {
				message.error("获取日志失败: " + (error.message || "未知错误"));
			}
			setLogMeta(null);
			setLogContent("");
		} finally {
			setLogLoading(false);
		}
	};

	const renderStatus = (status: string) => {
		const config = executionStatusPresentation(status);
		return <Tag color={config.color}>{config.text}</Tag>;
	};

	const renderTriggerMode = (mode?: string) => {
		const normalized = normalizeText(mode).toUpperCase();
		if (normalized === "SCHEDULED") return <Tag color="blue">定时执行</Tag>;
		if (normalized === "FAILED_ONLY") {
			return <Tag color="gold">失败重试</Tag>;
		}
		if (normalized === "FULL_RERUN") {
			return <Tag color="purple">整批重跑</Tag>;
		}
		if (normalized === "BACKFILL_RANGE") {
			return <Tag color="cyan">窗口回填</Tag>;
		}
		return <Tag>手动执行</Tag>;
	};

	const calculateDuration = (start?: string, end?: string) => {
		if (!start) return "-";
		if (!end) return "进行中";

		const duration = new Date(end).getTime() - new Date(start).getTime();
		const seconds = Math.floor(duration / 1000);
		const minutes = Math.floor(seconds / 60);
		const hours = Math.floor(minutes / 60);

		if (hours > 0) {
			return `${hours}小时${minutes % 60}分${seconds % 60}秒`;
		}
		if (minutes > 0) {
			return `${minutes}分${seconds % 60}秒`;
		}
		return `${seconds}秒`;
	};

	const formatQueueWait = (seconds?: number) => {
		if (seconds === undefined || seconds === null) {
			return "-";
		}
		const safe = Math.max(0, Math.floor(seconds));
		if (safe < 60) {
			return `${safe}秒`;
		}
		const minutes = Math.floor(safe / 60);
		const remain = safe % 60;
		return `${minutes}分${remain}秒`;
	};

	const arrayRecords = (value: unknown): Record<string, any>[] => {
		if (!Array.isArray(value)) {
			return [];
		}
		return value.filter(
			(item): item is Record<string, any> => Boolean(item) && typeof item === "object" && !Array.isArray(item),
		);
	};

	const apiResourceRows = (record: IngestionExecutionDTO) =>
		arrayRecords(record.sourceTables).filter((item) => {
			const sourceType = normalizeText(item.sourceType).toLowerCase();
			const namespace = normalizeText(item.namespace).toLowerCase();
			return sourceType === "api" || namespace.startsWith("api");
		});

	const renderApiResources = (record: IngestionExecutionDTO) => {
		const rows = apiResourceRows(record);
		if (!rows.length) {
			return "-";
		}
		return (
			<Space direction="vertical" size={2}>
				{rows.slice(0, 3).map((item, index) => {
					const name = normalizeText(item.name || item.resourceId || item.qualifiedName) || `resource-${index + 1}`;
					const pageCount = item.pageCount ?? "-";
					const rowsRead = item.rowsRead ?? "-";
					const cursorValue = normalizeText(item.cursorValue);
					const status = normalizeText(item.status) || "SUCCESS";
					const tooltip = [
						`资源：${name}`,
						`页数：${pageCount}`,
						`读取：${rowsRead}`,
						cursorValue ? `游标：${cursorValue}` : null,
						item.httpStatus ? `HTTP：${item.httpStatus}` : null,
						item.endpoint ? `端点：${item.endpoint}` : null,
					]
						.filter(Boolean)
						.join("\n");
					return (
						<Tooltip key={`${name}-${index}`} title={<span className="whitespace-pre-line">{tooltip}</span>}>
							<Tag color={status.toUpperCase() === "SUCCESS" ? "success" : "error"}>
								{name} · {pageCount}页 · {rowsRead}行{cursorValue ? ` · ${cursorValue}` : ""}
							</Tag>
						</Tooltip>
					);
				})}
				{rows.length > 3 ? <Typography.Text type="secondary">+{rows.length - 3} 个资源</Typography.Text> : null}
			</Space>
		);
	};

	const auditSummaryByExecution = useMemo(() => {
		const summary = new Map<number, { total: number; advanced: number; unchanged: number }>();
		for (const audit of incrementalAudits) {
			const executionId = Number(audit.executionId || 0);
			if (!executionId) {
				continue;
			}
			const item = summary.get(executionId) || { total: 0, advanced: 0, unchanged: 0 };
			item.total += 1;
			if (audit.advanced) {
				item.advanced += 1;
			} else {
				item.unchanged += 1;
			}
			summary.set(executionId, item);
		}
		return summary;
	}, [incrementalAudits]);

	const auditTablesByExecution = useMemo(() => {
		const map = new Map<number, { advanced: string[]; unchanged: string[] }>();
		for (const audit of incrementalAudits) {
			const executionId = Number(audit.executionId || 0);
			if (!executionId) {
				continue;
			}
			const sourceTable = normalizeText(audit.sourceTable) || "-";
			const item = map.get(executionId) || { advanced: [], unchanged: [] };
			const list = audit.advanced ? item.advanced : item.unchanged;
			if (!list.includes(sourceTable)) {
				list.push(sourceTable);
			}
			map.set(executionId, item);
		}
		return map;
	}, [incrementalAudits]);

	const openAuditDetail = async (record: IngestionExecutionDTO) => {
		if (!task?.id) {
			return;
		}
		setAuditDetailExecution(record);
		setAuditDetailVisible(true);
		setAuditDetailLoading(true);
		try {
			const result = await ingestionTaskAPI.getIncrementalAuditsPage(Number(task.id), {
				executionId: record.id,
				page: 0,
				size: 1000,
				sort: "createdAt,desc",
			});
			const rows = Array.isArray(result?.content) ? result.content : [];
			setAuditDetailRows(rows);
		} catch (error: any) {
			setAuditDetailRows([]);
			message.error("加载执行水位详情失败: " + (error.message || "未知错误"));
		} finally {
			setAuditDetailLoading(false);
		}
	};

	const auditDetailSummary = useMemo(() => {
		const total = auditDetailRows.length;
		const advanced = auditDetailRows.filter((it) => Boolean(it.advanced)).length;
		const unchanged = Math.max(0, total - advanced);
		const rate = total > 0 ? Math.round((advanced * 100) / total) : 0;
		return { total, advanced, unchanged, rate };
	}, [auditDetailRows]);

	const columns = [
		{
			title: "执行ID",
			dataIndex: "executionId",
			sorter: (a: IngestionExecutionDTO, b: IngestionExecutionDTO) =>
				(a.executionId || "").localeCompare(b.executionId || ""),
			key: "executionId",
			width: 200,
		},
		{
			title: "触发方式",
			dataIndex: "triggerMode",
			key: "triggerMode",
			width: 120,
			render: (value: string) => renderTriggerMode(value),
		},
		{
			title: "回填窗口",
			key: "backfillWindow",
			width: 280,
			render: (_: any, record: IngestionExecutionDTO) => {
				if (!record.backfillWindowStart && !record.backfillWindowEnd && !record.backfillColumn) {
					return "-";
				}
				return (
					<Space size={6}>
						<Tooltip title="不推进检查点">
							<Tag color="cyan">{record.backfillColumn || "默认增量列"}</Tag>
						</Tooltip>
						<Typography.Text type="secondary">
							{record.backfillWindowStart ? formatTimestamp(record.backfillWindowStart) : "-"} ~{" "}
							{record.backfillWindowEnd ? formatTimestamp(record.backfillWindowEnd) : "-"}
						</Typography.Text>
					</Space>
				);
			},
		},
		{
			title: "状态",
			dataIndex: "status",
			key: "status",
			width: 100,
			render: (status: string, record: IngestionExecutionDTO) =>
				normalizeText(status).toLowerCase() === "preparing" && record.resourceReserved === false ? (
					<Tag color="processing">资源等待</Tag>
				) : (
					renderStatus(status)
				),
		},
		{
			title: "质量流程",
			key: "qualityWorkflow",
			width: 180,
			render: (_: unknown, record: IngestionExecutionDTO) => <ExecutionNotificationCell execution={record} />,
		},
		{
			title: "开始时间",
			dataIndex: "startTime",
			sorter: (a: IngestionExecutionDTO, b: IngestionExecutionDTO) => {
				const ta = a.startTime ? new Date(a.startTime as any).getTime() : 0;
				const tb = b.startTime ? new Date(b.startTime as any).getTime() : 0;
				return ta - tb;
			},
			key: "startTime",
			width: 180,
			render: formatTimestamp,
		},
		{
			title: "结束时间",
			dataIndex: "endTime",
			sorter: (a: IngestionExecutionDTO, b: IngestionExecutionDTO) => {
				const ta = a.endTime ? new Date(a.endTime as any).getTime() : 0;
				const tb = b.endTime ? new Date(b.endTime as any).getTime() : 0;
				return ta - tb;
			},
			key: "endTime",
			width: 180,
			render: formatTimestamp,
		},
		{
			title: "执行时长",
			key: "duration",
			width: 150,
			render: (_: any, record: IngestionExecutionDTO) => calculateDuration(record.startTime, record.endTime),
		},
		{
			title: "排队等待",
			dataIndex: "queueWaitSeconds",
			key: "queueWaitSeconds",
			width: 130,
			render: (value: number) => formatQueueWait(value),
		},
		{
			title: "读取行数",
			dataIndex: "rowsRead",
			key: "rowsRead",
			width: 120,
			render: (value: number | null) => formatExecutorCount(value),
		},
		{
			title: "写入行数",
			dataIndex: "rowsWritten",
			key: "rowsWritten",
			width: 120,
			render: (value: number | null) => formatExecutorCount(value),
		},
		{
			title: "错误行数",
			dataIndex: "rowsFailed",
			key: "rowsFailed",
			width: 120,
			render: (value: number | null, record: IngestionExecutionDTO) => {
				const notice = rejectedRowsNotice(record);
				return notice ? (
					<Tooltip title={notice}>
						<Tag color="error">{formatExecutorCount(value)}</Tag>
					</Tooltip>
				) : (
					formatExecutorCount(value)
				);
			},
		},
		{
			title: "API资源",
			key: "apiResources",
			width: 260,
			render: (_: any, record: IngestionExecutionDTO) => renderApiResources(record),
		},
		{
			title: "水位推进",
			key: "checkpointUpdated",
			width: 180,
			render: (_: any, record: IngestionExecutionDTO) => {
				const summary = auditSummaryByExecution.get(record.id);
				const tables = auditTablesByExecution.get(record.id);
				if (!summary) {
					return "-";
				}
				const tooltipTitle = (
					<div style={{ maxWidth: 420 }}>
						<div>推进表：{tables?.advanced?.length ? tables.advanced.join(", ") : "无"}</div>
						<div>未推进表：{tables?.unchanged?.length ? tables.unchanged.join(", ") : "无"}</div>
					</div>
				);
				return (
					<Space size={4}>
						<Tooltip title={tooltipTitle}>
							{summary.advanced > 0 ? (
								<Tag color="success">
									推进 {summary.advanced}/{summary.total} ({Math.round((summary.advanced * 100) / summary.total)}%)
								</Tag>
							) : (
								<Tag color="warning">未推进</Tag>
							)}
						</Tooltip>
						<Button type="link" size="small" onClick={() => openAuditDetail(record)}>
							详情
						</Button>
					</Space>
				);
			},
		},
		{
			title: "失败分类",
			dataIndex: "failureCategory",
			key: "failureCategory",
			width: 150,
			render: (_: string, record: IngestionExecutionDTO) => {
				if (!normalizeText(record.failureCategory)) {
					return "-";
				}
				const normalized = normalizeText(record.failureCategory).toUpperCase();
				const color = normalized.startsWith("GOVERNANCE") || normalized === "COMMIT_UNCONFIRMED" ? "warning" : "error";
				return (
					<Tooltip title={normalizeText(record.failureAdvice) || undefined}>
						<Tag color={color}>{normalized === "COMMIT_UNCONFIRMED" ? "批次待核查" : record.failureCategory}</Tag>
					</Tooltip>
				);
			},
		},
		{
			title: "运行说明",
			dataIndex: "errorMessage",
			key: "errorMessage",
			ellipsis: true,
			render: (text: string) => executionExplanation(text) || "-",
		},
		{
			title: "操作",
			key: "log",
			width: 460,
			render: (_: any, record: IngestionExecutionDTO) => (
				<Space size={4}>
					<Button
						size="small"
						onClick={() => loadLog(record)}
						disabled={normalizeText(record.status).toLowerCase() === "preparing"}
					>
						查看日志
					</Button>
					<RuntimeArtifactButton taskId={taskId} executionId={record.id} />
					{record.fileSource ? <ExecutionFileSourceButton taskId={taskId} executionId={record.id} /> : null}
					{isExecutionInProgress(record.status) ? (
						<Button
							size="small"
							loading={cancellingExecutionId === record.id}
							onClick={() => handleCancelExecution(record)}
						>
							{normalizeText(record.status).toLowerCase() === "cancel_requested" ? "重新请求取消" : "取消运行"}
						</Button>
					) : null}
					{normalizeText(record.status).toLowerCase() === "failed" ? (
						<Button size="small" onClick={() => submitRetry(record, "FAILED_ONLY")}>
							失败重试
						</Button>
					) : null}
					{!isExecutionInProgress(record.status) ? (
						<Button size="small" onClick={() => handleFullRerun(record)}>
							整批重跑
						</Button>
					) : null}
				</Space>
			),
		},
	];

	const failureCategoryOptions = [
		{ label: "连接错误", value: "CONNECTION_ERROR" },
		{ label: "权限错误", value: "PERMISSION_ERROR" },
		{ label: "DDL 错误", value: "DDL_ERROR" },
		{ label: "DML 错误", value: "DML_ERROR" },
		{ label: "数据质量", value: "DATA_QUALITY_ERROR" },
		{ label: "治理拒绝", value: "GOVERNANCE_LIMIT" },
		{ label: "治理队列超时", value: "GOVERNANCE_QUEUE_TIMEOUT" },
		{ label: "运行时错误", value: "RUNTIME_ERROR" },
		{ label: "批次待核查", value: "COMMIT_UNCONFIRMED,API_COMMIT_PENDING" },
	];

	if (!task || task.id !== taskId) {
		return (
			<div className="flex justify-center items-center h-96">
				<Spin size="large" />
			</div>
		);
	}

	return (
		<div className="space-y-6">
			<Card
				title={`${task.name} - 执行历史`}
				extra={
					<Space wrap>
						<Button
							type="primary"
							onClick={handleExecute}
							loading={executeSubmitting}
							disabled={
								task?.status === "deleted" ||
								["preparing", "running"].includes((task?.lastExecutionStatus || "").toLowerCase())
							}
						>
							{(task?.lastExecutionStatus || "").toLowerCase() === "preparing"
								? "准备中"
								: (task?.lastExecutionStatus || "").toLowerCase() === "running"
									? "执行中"
									: "执行任务"}
						</Button>
						{isTimeWindowBackfillSupported() ? (
							<Button
								onClick={openBackfillModal}
								disabled={
									task?.status === "deleted" ||
									["preparing", "running"].includes((task?.lastExecutionStatus || "").toLowerCase())
								}
							>
								窗口回填
							</Button>
						) : null}
						<Button onClick={loadExecutions} loading={loading}>
							刷新
						</Button>
					</Space>
				}
			>
				<Alert
					showIcon
					type={
						historySyncUnavailable ||
						["FAILED", "NOT_CONFIGURED", "RUNTIME_BINDING_REQUIRED", "DISABLED", "SOURCE_DISABLED"].includes(
							historySync?.status || "",
						)
							? "warning"
							: "info"
					}
					message={
						historySyncUnavailable
							? "历史补齐状态暂时无法读取，当前显示已保存的运行记录。"
							: historySync?.message || "后台将定期补齐历史，当前显示已保存的运行记录。"
					}
					description={historySync?.checkedAt ? `上次检查：${formatTimestamp(historySync.checkedAt)}` : undefined}
					style={{ marginBottom: 16 }}
				/>
				<Space wrap style={{ marginBottom: 16 }}>
					<Select
						allowClear
						placeholder="执行状态"
						style={{ width: 140 }}
						value={statusFilter}
						options={[
							{ label: "准备中", value: "preparing" },
							{ label: "运行中", value: "running" },
							{ label: "取消中", value: "cancel_requested" },
							{ label: "已取消", value: "cancelled" },
							{ label: "成功", value: "success" },
							{ label: "失败", value: "failed" },
							{ label: "错误", value: "error" },
						]}
						onChange={(value) => {
							setStatusFilter(value);
							setPagination((prev) => ({ ...prev, current: 1 }));
						}}
					/>
					<Select
						allowClear
						placeholder="失败分类"
						style={{ width: 180 }}
						value={failureQuickFilter === "governance" ? undefined : failureCategoryFilter}
						options={failureCategoryOptions}
						onChange={(value) => {
							setFailureCategoryFilter(value);
							setFailureQuickFilter("all");
							setPagination((prev) => ({ ...prev, current: 1 }));
						}}
					/>
					<Segmented
						options={[
							{ label: "全部失败", value: "all" },
							{ label: "仅治理失败", value: "governance" },
						]}
						value={failureQuickFilter}
						onChange={(value) => {
							const next = String(value) === "governance" ? "governance" : "all";
							setFailureQuickFilter(next);
							setFailureCategoryFilter(next === "governance" ? GOVERNANCE_FAILURE_FILTER : undefined);
							setPagination((prev) => ({ ...prev, current: 1 }));
						}}
					/>
					{normalizeText(task.syncMode).toLowerCase() === "incremental" ? (
						<DatePicker.RangePicker
							showTime
							allowClear
							placeholder={["审计开始时间", "审计结束时间"]}
							onChange={(values: any) => {
								const from = values?.[0]?.toISOString?.();
								const to = values?.[1]?.toISOString?.();
								setAuditFrom(from || undefined);
								setAuditTo(to || undefined);
							}}
						/>
					) : null}
					{normalizeText(task.syncMode).toLowerCase() === "incremental" ? (
						<Button
							onClick={() => {
								if (!task?.id) return;
								const executionIds = executions.map((it) => it.id).filter((it): it is number => typeof it === "number");
								void loadIncrementalAudits(Number(task.id), undefined, false, executionIds);
							}}
							loading={incrementalAuditsLoading}
						>
							刷新审计
						</Button>
					) : null}
				</Space>
			</Card>

			<Card title="执行记录" extra={<Tag color="blue">{pagination.total} 条记录</Tag>}>
				<CompactTable
					columns={columns}
					dataSource={executions}
					rowKey="id"
					loading={loading}
					scroll={{ x: 2340 }}
					pagination={{
						current: pagination.current,
						pageSize: pagination.pageSize,
						total: pagination.total,
						showSizeChanger: true,
						showQuickJumper: true,
						showTotal: (total) => `共 ${total} 条执行记录`,
						onChange: (page, pageSize) => {
							setPagination((prev) => ({
								...prev,
								current: pageSize !== prev.pageSize ? 1 : page,
								pageSize: pageSize || 10,
							}));
						},
					}}
				/>
			</Card>

			{normalizeText(task.syncMode).toLowerCase() === "incremental" ? (
				<Card
					title="增量检查点（当前）"
					extra={
						<Space>
							{auditFrom || auditTo ? <Tag color="processing">审计范围已生效</Tag> : <Tag>审计范围：全部</Tag>}
							<Button
								loading={incrementalStatesLoading}
								onClick={() => task?.id && loadIncrementalStates(Number(task.id))}
							>
								刷新检查点
							</Button>
						</Space>
					}
				>
					<CompactTable<IngestionIncrementalStateDTO>
						rowKey={(record) => `${record.taskId}-${record.sourceTable}`}
						size="small"
						loading={incrementalStatesLoading}
						pagination={false}
						dataSource={incrementalStates}
						locale={{ emptyText: "暂无检查点（首次增量成功后写入）" }}
						columns={[
							{
								title: "源表",
								dataIndex: "sourceTable",
								key: "sourceTable",
								render: (value: string) => <Typography.Text code>{value || "-"}</Typography.Text>,
							},
							{
								title: "最新水位",
								dataIndex: "lastSuccessWatermark",
								key: "lastSuccessWatermark",
								render: (value?: string) => value || "-",
							},
							{
								title: "最近运行ID",
								dataIndex: "lastRunId",
								key: "lastRunId",
								render: (value?: string) => value || "-",
							},
							{
								title: "更新时间",
								dataIndex: "updatedAt",
								sorter: (a, b) => {
									const ta = a.updatedAt ? new Date(a.updatedAt as any).getTime() : 0;
									const tb = b.updatedAt ? new Date(b.updatedAt as any).getTime() : 0;
									return ta - tb;
								},
								key: "updatedAt",
								render: (value?: string) => (value ? formatTimestamp(value) : "-"),
							},
						]}
					/>
				</Card>
			) : null}
			<Modal
				title="窗口回填"
				open={backfillOpen}
				onCancel={() => setBackfillOpen(false)}
				onOk={submitBackfill}
				confirmLoading={backfillSubmitting}
				okText="提交回填"
				destroyOnClose
				width={620}
			>
				<Space direction="vertical" size="middle" className="w-full">
					<Form form={backfillForm} layout="vertical">
						<Form.Item label="回填窗口" name="window" rules={[{ required: true, message: "请选择回填窗口" }]}>
							<DatePicker.RangePicker showTime className="w-full" />
						</Form.Item>
						<Form.Item label="增量列" name="column">
							<Input placeholder="默认使用任务配置中的增量列" allowClear />
						</Form.Item>
					</Form>
				</Space>
			</Modal>
			<Modal
				title="执行进度"
				open={executeProgressOpen}
				maskClosable={false}
				onCancel={() => {
					stopExecutePolling();
					setExecuteProgressOpen(false);
				}}
				footer={
					<Space>
						<Button
							onClick={() => {
								stopExecutePolling();
								setExecuteProgressOpen(false);
								void loadExecutions();
							}}
						>
							刷新列表
						</Button>
						<Button
							type="primary"
							onClick={() => {
								stopExecutePolling();
								setExecuteProgressOpen(false);
							}}
						>
							{executeProgress.terminal ? "关闭" : "最小化"}
						</Button>
					</Space>
				}
				width={620}
			>
				<Space direction="vertical" size="middle" className="w-full">
					<Typography.Text>任务：{task?.name || "-"}</Typography.Text>
					{executeProgress.terminal ? (
						<Progress percent={100} status={executeProgress.status} />
					) : (
						<Spin tip="正在同步本次运行状态">
							<div style={{ minHeight: 40 }} />
						</Spin>
					)}
					<Alert
						showIcon
						type={
							executeProgress.status === "success"
								? "success"
								: executeProgress.status === "exception"
									? "error"
									: "info"
						}
						message={executeProgress.stage}
						description={executeProgress.detail}
					/>
					{latestExecution ? (
						<Typography.Text type="secondary">
							执行ID：{latestExecution.executionId || latestExecution.id}，状态：{latestExecution.status}
						</Typography.Text>
					) : null}
				</Space>
			</Modal>
			{logVisible ? (
				<Card
					className="mt-4"
					size="small"
					data-testid="execution-log-panel"
					title="执行日志"
					extra={
						<Space wrap>
							<Segmented
								size="small"
								value={logScope}
								options={[
									{ label: "单节点", value: "single" },
									{ label: "全节点", value: "all" },
								]}
								onChange={(value) => setLogScope((value as "single" | "all") || "single")}
							/>
							<Input
								size="small"
								placeholder="关键字过滤"
								value={logKeyword}
								onChange={(event) => setLogKeyword(event.target.value)}
								style={{ width: 180 }}
							/>
							<Button size="small" loading={logLoading} onClick={() => activeExecution && loadLog(activeExecution, { silent: true })}>
								刷新
							</Button>
							<Button size="small" onClick={() => setLogVisible(false)}>
								收起日志
							</Button>
						</Space>
					}
				>
					{activeExecution ? (
						<Space direction="vertical" size="small" className="w-full">
							<Typography.Text type="secondary">
								执行ID：{activeExecution.executionId || activeExecution.id}
								{logMeta?.dagId ? ` · DAG: ${logMeta.dagId}` : ""}
								{logMeta?.failureCategory ? ` · ${logMeta.failureCategory}` : ""}
							</Typography.Text>
							{logMeta?.failureAdvice ? (
								<Typography.Text type="warning">建议：{logMeta.failureAdvice}</Typography.Text>
							) : null}
							<div className="rounded-md bg-muted p-3 text-xs whitespace-pre-wrap overflow-auto max-h-[60vh]">
								{logLoading ? "日志加载中..." : logContent || "暂无日志"}
							</div>
						</Space>
					) : (
						<Typography.Text type="secondary">请选择执行记录查看日志。</Typography.Text>
					)}
				</Card>
			) : null}
			{auditDetailVisible ? (
				<Card
					className="mt-4"
					size="small"
					data-testid="execution-watermark-panel"
					title="执行水位详情"
					extra={
						<Space>
							<Button
								size="small"
								loading={auditDetailLoading}
								onClick={() => auditDetailExecution && openAuditDetail(auditDetailExecution)}
							>
								刷新
							</Button>
							<Button size="small" onClick={() => setAuditDetailVisible(false)}>
								收起详情
							</Button>
						</Space>
					}
				>
				<Space direction="vertical" size="small" className="w-full">
					<Typography.Text type="secondary">
						执行ID：{auditDetailExecution?.executionId || auditDetailExecution?.id || "-"}
					</Typography.Text>
					<Typography.Text type="secondary">
						推进率：{auditDetailSummary.advanced}/{auditDetailSummary.total} ({auditDetailSummary.rate}%)， 未推进：
						{auditDetailSummary.unchanged}
					</Typography.Text>
					<CompactTable<IngestionIncrementalAuditDTO>
						rowKey={(record) => String(record.id)}
						size="small"
						loading={auditDetailLoading}
						pagination={false}
						locale={{ emptyText: "该次执行没有生成增量水位审计" }}
						dataSource={auditDetailRows}
						columns={[
							{
								title: "源表",
								dataIndex: "sourceTable",
								key: "sourceTable",
								render: (value: string) => <Typography.Text code>{value || "-"}</Typography.Text>,
							},
							{
								title: "增量列",
								dataIndex: "incrementalColumn",
								key: "incrementalColumn",
								render: (value?: string) => value || "-",
							},
							{
								title: "执行前水位",
								dataIndex: "beforeWatermark",
								key: "beforeWatermark",
								render: (value?: string) => value || "-",
							},
							{
								title: "执行后水位",
								dataIndex: "afterWatermark",
								key: "afterWatermark",
								render: (value?: string) => value || "-",
							},
							{
								title: "是否推进",
								dataIndex: "advanced",
								key: "advanced",
								width: 110,
								render: (value?: boolean) => (value ? <Tag color="success">是</Tag> : <Tag color="warning">否</Tag>),
							},
							{
								title: "记录时间",
								dataIndex: "createdAt",
								sorter: (a, b) => {
									const ta = a.createdAt ? new Date(a.createdAt as any).getTime() : 0;
									const tb = b.createdAt ? new Date(b.createdAt as any).getTime() : 0;
									return ta - tb;
								},
								key: "createdAt",
								render: (value?: string) => (value ? formatTimestamp(value) : "-"),
							},
						]}
					/>
				</Space>
				</Card>
			) : null}
		</div>
	);
}
