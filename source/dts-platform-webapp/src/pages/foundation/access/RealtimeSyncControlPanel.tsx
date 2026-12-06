import { Alert, Button, Card, Descriptions, Input, InputNumber, Select, Space, Tag } from "antd";
import { useCallback, useEffect, useRef, useState } from "react";
import { toast } from "sonner";
import { formatShanghaiTimestamp as formatTimestamp } from "@/utils/format";
import {
	getRealtimeTaskStatus,
	type RealtimeSyncMode,
	type RealtimeTaskDefaults,
	type RealtimeTaskState,
	startRealtimeTask,
	stopRealtimeTask,
	triggerRealtimeTaskOnce,
} from "./multiSourceIngestionApi";

type Props = {
	taskId: number;
	disabled?: boolean;
	defaultMode?: RealtimeSyncMode;
	taskDefaults?: RealtimeTaskDefaults;
};

const SAFE_COLUMN = /^[A-Za-z_][A-Za-z0-9_]{0,62}$/;

const PRIMARY_KEY_TYPE_OPTIONS = [
	{ value: "BIGINT", label: "整数 (BIGINT)" },
	{ value: "NUMERIC", label: "数值 (NUMERIC)" },
	{ value: "TEXT", label: "文本 (TEXT)" },
	{ value: "TIMESTAMP", label: "时间戳 (TIMESTAMP)" },
];

const REALTIME_STATUS_META: Record<string, { color: string; label: string }> = {
	RUNNING: { color: "success", label: "运行中 (RUNNING)" },
	STOPPED: { color: "default", label: "已停止 (STOPPED)" },
	IDLE: { color: "default", label: "未启动 (IDLE)" },
	ERROR: { color: "error", label: "异常 (ERROR)" },
};

const MODE_OPTIONS: Array<{ value: RealtimeSyncMode; label: string }> = [
	{ value: "DB_MICRO_BATCH", label: "数据库微批增量 (DB_MICRO_BATCH)" },
	{ value: "KAFKA_STREAM", label: "Kafka 流式微批 (KAFKA_STREAM)" },
];

const extractError = (err: unknown, fallback: string) => {
	const respMsg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
	if (typeof respMsg === "string" && respMsg.trim()) return respMsg.trim();
	if (err instanceof Error && err.message.trim()) return err.message.trim();
	return fallback;
};

const textValue = (value: unknown): string => (typeof value === "string" ? value.trim() : "");

const numberValue = (value: unknown, min: number): number | undefined => {
	if (value === null || value === undefined || value === "") return undefined;
	const parsed = Number(value);
	return Number.isFinite(parsed) && parsed >= min ? Math.floor(parsed) : undefined;
};

export function RealtimeSyncControlPanel({ taskId, disabled = false, defaultMode, taskDefaults }: Props) {
	const [state, setState] = useState<RealtimeTaskState | null>(null);
	const [loading, setLoading] = useState(false);
	const [acting, setActing] = useState<"start" | "stop" | "trigger" | null>(null);
	const [actionError, setActionError] = useState<string>("");
	const [mode, setMode] = useState<RealtimeSyncMode>(defaultMode || taskDefaults?.mode || "DB_MICRO_BATCH");
	const [intervalSeconds, setIntervalSeconds] = useState<number>(10);
	const [targetTable, setTargetTable] = useState(taskDefaults?.targetTable || "");
	const [watermarkColumn, setWatermarkColumn] = useState(taskDefaults?.watermarkColumn || "");
	const [primaryKeyColumn, setPrimaryKeyColumn] = useState(taskDefaults?.primaryKeyColumn || "");
	const [primaryKeyColumnType, setPrimaryKeyColumnType] = useState<string | undefined>(undefined);
	const [lookbackSeconds, setLookbackSeconds] = useState<number | undefined>(taskDefaults?.lookbackSeconds);
	const [numericLookback, setNumericLookback] = useState(taskDefaults?.numericLookback || "");
	const [keylessMaxBatchSize, setKeylessMaxBatchSize] = useState<number | undefined>(undefined);
	const [initialCheckpoint, setInitialCheckpoint] = useState("");
	const [topic, setTopic] = useState(taskDefaults?.topic || "");
	const mountedRef = useRef(true);

	const loadStatus = useCallback(
		async (silent = false) => {
			if (!taskId || taskId <= 0) return;
			if (!silent) setLoading(true);
			try {
				const res = await getRealtimeTaskStatus(taskId);
				if (!mountedRef.current) return;
				if (res && typeof res === "object") {
					setState(res);
					if (res.mode === "KAFKA_STREAM" || res.mode === "DB_MICRO_BATCH") {
						setMode(res.mode);
					} else if (defaultMode || taskDefaults?.mode) {
						setMode(defaultMode || taskDefaults?.mode || "DB_MICRO_BATCH");
					}
					if (typeof res.intervalSeconds === "number" && res.intervalSeconds >= 2) {
						setIntervalSeconds(res.intervalSeconds);
					}
					const cfg = res.config || {};
					const isIdle = String(res.status || "IDLE").toUpperCase() === "IDLE" || Object.keys(cfg).length === 0;
					const fallback = isIdle ? taskDefaults : undefined;

					const nextTargetTable =
						textValue(cfg.targetTable) || textValue(cfg.odsTable) || fallback?.targetTable || "";
					const nextWatermark =
						textValue(cfg.watermarkColumn) ||
						textValue(cfg.incrementalColumn) ||
						textValue(cfg.cursorColumn) ||
						fallback?.watermarkColumn ||
						"";
					const nextPk =
						textValue(cfg.primaryKeyColumn) ||
						textValue(cfg.primaryKey) ||
						textValue(cfg.pkColumn) ||
						textValue(cfg.tieBreakerColumn) ||
						(Array.isArray(cfg.primaryKeyColumns)
							? cfg.primaryKeyColumns.map((v) => String(v ?? "").trim()).filter(Boolean).join(",")
							: textValue(cfg.primaryKeyColumns)) ||
						fallback?.primaryKeyColumn ||
						"";
					const nextPkType =
						textValue(cfg.primaryKeyColumnType) || textValue(cfg.pkColumnType) || textValue(cfg.tieBreakerType) || "";
					const nextLookback =
						numberValue(cfg.lookbackSeconds, 0) ??
						numberValue(cfg.watermarkLookbackSeconds, 0) ??
						fallback?.lookbackSeconds;
					const nextNumericLookback =
						textValue(cfg.numericLookback) ||
						(typeof cfg.numericLookback === "number" ? String(cfg.numericLookback) : "") ||
						fallback?.numericLookback ||
						"";
					const nextMaxBatch =
						numberValue(cfg.keylessMaxBatchSize, 1) ?? numberValue(cfg.maxBatchSize, 1);
					const nextTopic = textValue(cfg.topic) || textValue(cfg.topicName) || fallback?.topic || "";

					if (nextTargetTable) setTargetTable(nextTargetTable);
					if (nextWatermark) setWatermarkColumn(nextWatermark);
					if (nextPk) setPrimaryKeyColumn(nextPk);
					if (nextPkType) setPrimaryKeyColumnType(nextPkType);
					if (nextLookback !== undefined) setLookbackSeconds(nextLookback);
					if (nextNumericLookback) setNumericLookback(nextNumericLookback);
					if (nextMaxBatch !== undefined) setKeylessMaxBatchSize(nextMaxBatch);
					if (nextTopic) setTopic(nextTopic);
				}
			} catch {
				// 实时同步未初始化或测试环境无后端时静默保持未启动态
			} finally {
				if (!silent && mountedRef.current) setLoading(false);
			}
		},
		[defaultMode, taskDefaults, taskId],
	);

	useEffect(() => {
		mountedRef.current = true;
		void loadStatus(true);
		return () => {
			mountedRef.current = false;
		};
	}, [loadStatus]);

	const isRunning = String(state?.status || "").toUpperCase() === "RUNNING";

	useEffect(() => {
		if (!isRunning || !taskId) return;
		const timer = window.setInterval(() => {
			void loadStatus(true);
		}, 10_000);
		return () => window.clearInterval(timer);
	}, [isRunning, loadStatus, taskId]);

	const buildConfig = () => {
		const cfg: Record<string, unknown> = {};
		if (targetTable.trim()) cfg.targetTable = targetTable.trim();
		if (mode === "DB_MICRO_BATCH") {
			if (watermarkColumn.trim()) cfg.watermarkColumn = watermarkColumn.trim();
			if (primaryKeyColumn.trim()) cfg.primaryKeyColumn = primaryKeyColumn.trim();
			if (primaryKeyColumnType?.trim()) cfg.primaryKeyColumnType = primaryKeyColumnType.trim();
			if (typeof lookbackSeconds === "number" && Number.isFinite(lookbackSeconds) && lookbackSeconds >= 0) {
				cfg.lookbackSeconds = Math.floor(lookbackSeconds);
			}
			if (numericLookback.trim()) cfg.numericLookback = numericLookback.trim();
			if (
				typeof keylessMaxBatchSize === "number" &&
				Number.isFinite(keylessMaxBatchSize) &&
				keylessMaxBatchSize >= 1
			) {
				cfg.keylessMaxBatchSize = Math.floor(keylessMaxBatchSize);
			}
		} else if (mode === "KAFKA_STREAM") {
			if (topic.trim()) cfg.topic = topic.trim();
			if (primaryKeyColumn.trim()) {
				cfg.primaryKeyColumn = primaryKeyColumn.trim();
				const cols = primaryKeyColumn
					.split(/[,;]+/)
					.map((item) => item.trim())
					.filter(Boolean);
				if (cols.length > 0) cfg.primaryKeyColumns = cols;
			}
			if (
				typeof keylessMaxBatchSize === "number" &&
				Number.isFinite(keylessMaxBatchSize) &&
				keylessMaxBatchSize >= 1
			) {
				cfg.maxBatchSize = Math.floor(keylessMaxBatchSize);
			}
		}
		return Object.keys(cfg).length ? cfg : undefined;
	};

	const handleStart = async () => {
		if (mode === "DB_MICRO_BATCH" && primaryKeyColumn.trim() && !SAFE_COLUMN.test(primaryKeyColumn.trim())) {
			const msg = "主键列名仅支持字母、数字和下划线，且须以字母或下划线开头";
			setActionError(msg);
			toast.error(msg);
			return;
		}
		if (mode === "DB_MICRO_BATCH" && numericLookback.trim()) {
			const parsedNumeric = Number(numericLookback.trim());
			if (!Number.isFinite(parsedNumeric) || parsedNumeric <= 0) {
				const msg = "数值回看须为大于 0 的数字";
				setActionError(msg);
				toast.error(msg);
				return;
			}
		}
		setActing("start");
		setActionError("");
		try {
			const res = await startRealtimeTask(taskId, {
				mode,
				intervalSeconds: Math.max(2, Math.min(3600, Number(intervalSeconds) || 10)),
				...(initialCheckpoint.trim() ? { initialCheckpoint: initialCheckpoint.trim() } : {}),
				config: buildConfig(),
			});
			setState(res);
			toast.success("实时微批同步已启动");
		} catch (err) {
			const msg = extractError(err, "启动实时同步失败");
			setActionError(msg);
			toast.error(msg);
		} finally {
			setActing(null);
		}
	};

	const handleStop = async () => {
		setActing("stop");
		setActionError("");
		try {
			const res = await stopRealtimeTask(taskId);
			setState(res);
			toast.success("实时微批同步已停止");
		} catch (err) {
			const msg = extractError(err, "停止实时同步失败");
			setActionError(msg);
			toast.error(msg);
		} finally {
			setActing(null);
		}
	};

	const handleTriggerOnce = async () => {
		setActing("trigger");
		setActionError("");
		try {
			const res = await triggerRealtimeTaskOnce(taskId);
			setState(res);
			toast.success("已触发一次实时微批同步");
		} catch (err) {
			const msg = extractError(err, "单次触发失败");
			setActionError(msg);
			toast.error(msg);
		} finally {
			setActing(null);
		}
	};

	const statusKey = String(state?.status || "IDLE").toUpperCase();
	const statusInfo = REALTIME_STATUS_META[statusKey] || { color: "default", label: statusKey || "未启动" };

	return (
		<Card
			size="small"
			title={
				<Space size={8}>
					<span>实时同步控制</span>
					<Tag color={statusInfo.color}>{statusInfo.label}</Tag>
				</Space>
			}
			extra={
				<Space wrap>
					<Button
						size="small"
						type="primary"
						loading={acting === "start"}
						disabled={disabled || isRunning || acting !== null}
						onClick={() => void handleStart()}
					>
						启动
					</Button>
					<Button
						size="small"
						danger
						loading={acting === "stop"}
						disabled={disabled || !isRunning || acting !== null}
						onClick={() => void handleStop()}
					>
						停止
					</Button>
					<Button
						size="small"
						loading={acting === "trigger"}
						disabled={disabled || acting !== null}
						onClick={() => void handleTriggerOnce()}
					>
						单次触发
					</Button>
					<Button size="small" loading={loading} disabled={acting !== null} onClick={() => void loadStatus(false)}>
						刷新状态
					</Button>
				</Space>
			}
		>
			<div className="space-y-3">
				<div className="flex flex-wrap items-center gap-3">
					<Space size={6}>
						<span className="text-xs text-text-secondary">同步模式</span>
						<Select
							size="small"
							value={mode}
							onChange={(value: RealtimeSyncMode) => setMode(value)}
							options={MODE_OPTIONS}
							style={{ width: 250 }}
							disabled={disabled || isRunning}
						/>
					</Space>
					<Space size={6}>
						<span className="text-xs text-text-secondary">轮询间隔(秒)</span>
						<InputNumber
							size="small"
							min={2}
							max={3600}
							value={intervalSeconds}
							onChange={(value) => setIntervalSeconds(Number(value) || 10)}
							style={{ width: 90 }}
							disabled={disabled || isRunning}
						/>
					</Space>
					<Space size={6}>
						<span className="text-xs text-text-secondary">目标表(可选)</span>
						<Input
							size="small"
							placeholder="默认沿用任务目标表"
							value={targetTable}
							onChange={(e) => setTargetTable(e.target.value)}
							style={{ width: 170 }}
							disabled={disabled || isRunning}
						/>
					</Space>
					{mode === "DB_MICRO_BATCH" ? (
						<>
							<Space size={6}>
								<span className="text-xs text-text-secondary">水位列(可选)</span>
								<Input
									size="small"
									placeholder="如 updated_at"
									value={watermarkColumn}
									onChange={(e) => setWatermarkColumn(e.target.value)}
									style={{ width: 140 }}
									disabled={disabled || isRunning}
								/>
							</Space>
							<Space size={6}>
								<span className="text-xs text-text-secondary">主键列(可选)</span>
								<Input
									size="small"
									placeholder="如 id"
									value={primaryKeyColumn}
									onChange={(e) => setPrimaryKeyColumn(e.target.value)}
									style={{ width: 120 }}
									disabled={disabled || isRunning}
								/>
							</Space>
							<Space size={6}>
								<span className="text-xs text-text-secondary">主键类型(可选)</span>
								<Select
									size="small"
									allowClear
									placeholder="自动识别"
									value={primaryKeyColumnType}
									onChange={(value) => setPrimaryKeyColumnType(value)}
									options={PRIMARY_KEY_TYPE_OPTIONS}
									style={{ width: 150 }}
									disabled={disabled || isRunning}
								/>
							</Space>
							<Space size={6}>
								<span className="text-xs text-text-secondary">回看秒数(可选)</span>
								<InputNumber
									size="small"
									min={0}
									max={2592000}
									precision={0}
									placeholder="默认 5"
									value={lookbackSeconds}
									onChange={(value) => setLookbackSeconds(typeof value === "number" ? value : undefined)}
									style={{ width: 100 }}
									disabled={disabled || isRunning}
								/>
							</Space>
							<Space size={6}>
								<span className="text-xs text-text-secondary">数值回看(可选)</span>
								<Input
									size="small"
									placeholder="仅数值水位"
									value={numericLookback}
									onChange={(e) => setNumericLookback(e.target.value)}
									style={{ width: 110 }}
									disabled={disabled || isRunning}
								/>
							</Space>
							<Space size={6}>
								<span className="text-xs text-text-secondary">无主键单批上限</span>
								<InputNumber
									size="small"
									min={1}
									max={100000}
									precision={0}
									placeholder="默认 10000"
									value={keylessMaxBatchSize}
									onChange={(value) => setKeylessMaxBatchSize(typeof value === "number" ? value : undefined)}
									style={{ width: 110 }}
									disabled={disabled || isRunning}
								/>
							</Space>
						</>
					) : (
						<>
							<Space size={6}>
								<span className="text-xs text-text-secondary">Topic(可选)</span>
								<Input
									size="small"
									placeholder="Kafka Topic"
									value={topic}
									onChange={(e) => setTopic(e.target.value)}
									style={{ width: 150 }}
									disabled={disabled || isRunning}
								/>
							</Space>
							<Space size={6}>
								<span className="text-xs text-text-secondary">主键列(可选)</span>
								<Input
									size="small"
									placeholder="多列逗号分隔"
									value={primaryKeyColumn}
									onChange={(e) => setPrimaryKeyColumn(e.target.value)}
									style={{ width: 150 }}
									disabled={disabled || isRunning}
								/>
							</Space>
							<Space size={6}>
								<span className="text-xs text-text-secondary">单批上限</span>
								<InputNumber
									size="small"
									min={1}
									max={100000}
									precision={0}
									placeholder="默认 500"
									value={keylessMaxBatchSize}
									onChange={(value) => setKeylessMaxBatchSize(typeof value === "number" ? value : undefined)}
									style={{ width: 110 }}
									disabled={disabled || isRunning}
								/>
							</Space>
						</>
					)}
					<Space size={6}>
						<span className="text-xs text-text-secondary">初始位点(可选)</span>
						<Input
							size="small"
							placeholder="留空沿用当前断点"
							value={initialCheckpoint}
							onChange={(e) => setInitialCheckpoint(e.target.value)}
							style={{ width: 170 }}
							disabled={disabled || isRunning}
						/>
					</Space>
				</div>

				<Descriptions size="small" column={{ xs: 1, sm: 2, xl: 3 }}>
					<Descriptions.Item label="运行状态">
						<Tag color={statusInfo.color}>{statusInfo.label}</Tag>
					</Descriptions.Item>
					<Descriptions.Item label="实时模式">{state?.mode || mode}</Descriptions.Item>
					<Descriptions.Item label="当前位点 (Checkpoint)">{state?.checkpointValue || "-"}</Descriptions.Item>
					<Descriptions.Item label="累计处理行数">
						{typeof state?.processedRows === "number" ? state.processedRows : 0}
					</Descriptions.Item>
					<Descriptions.Item label="最近同步时间">
						{state?.lastSyncAt ? formatTimestamp(state.lastSyncAt) : "-"}
					</Descriptions.Item>
					<Descriptions.Item label="轮询间隔">
						{state?.intervalSeconds ? `${state.intervalSeconds} 秒` : `${intervalSeconds} 秒`}
					</Descriptions.Item>
				</Descriptions>

				{actionError ? <Alert type="error" showIcon message={actionError} /> : null}
				{state?.lastError ? (
					<Alert type="warning" showIcon message="最近同步异常" description={state.lastError} />
				) : null}
			</div>
		</Card>
	);
}
