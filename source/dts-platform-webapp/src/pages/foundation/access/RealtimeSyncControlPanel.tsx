import { Alert, Button, Card, Descriptions, Input, InputNumber, Select, Space, Tag } from "antd";
import { useCallback, useEffect, useRef, useState } from "react";
import { toast } from "sonner";
import { formatShanghaiTimestamp as formatTimestamp } from "@/utils/format";
import {
	getRealtimeTaskStatus,
	type RealtimeSyncMode,
	type RealtimeTaskState,
	startRealtimeTask,
	stopRealtimeTask,
	triggerRealtimeTaskOnce,
} from "./multiSourceIngestionApi";

type Props = {
	taskId: number;
	disabled?: boolean;
};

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

export function RealtimeSyncControlPanel({ taskId, disabled = false }: Props) {
	const [state, setState] = useState<RealtimeTaskState | null>(null);
	const [loading, setLoading] = useState(false);
	const [acting, setActing] = useState<"start" | "stop" | "trigger" | null>(null);
	const [actionError, setActionError] = useState<string>("");
	const [mode, setMode] = useState<RealtimeSyncMode>("DB_MICRO_BATCH");
	const [intervalSeconds, setIntervalSeconds] = useState<number>(10);
	const [targetTable, setTargetTable] = useState("");
	const [watermarkColumn, setWatermarkColumn] = useState("");
	const [topic, setTopic] = useState("");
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
					}
					if (typeof res.intervalSeconds === "number" && res.intervalSeconds >= 2) {
						setIntervalSeconds(res.intervalSeconds);
					}
					const cfg = res.config || {};
					if (typeof cfg.targetTable === "string" && cfg.targetTable) setTargetTable(cfg.targetTable);
					if (typeof cfg.watermarkColumn === "string" && cfg.watermarkColumn) setWatermarkColumn(cfg.watermarkColumn);
					if (typeof cfg.topic === "string" && cfg.topic) setTopic(cfg.topic);
				}
			} catch {
				// 实时同步未初始化或测试环境无后端时静默保持未启动态
			} finally {
				if (!silent && mountedRef.current) setLoading(false);
			}
		},
		[taskId],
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
		if (mode === "DB_MICRO_BATCH" && watermarkColumn.trim()) {
			cfg.watermarkColumn = watermarkColumn.trim();
		}
		if (mode === "KAFKA_STREAM" && topic.trim()) {
			cfg.topic = topic.trim();
		}
		return Object.keys(cfg).length ? cfg : undefined;
	};

	const handleStart = async () => {
		setActing("start");
		setActionError("");
		try {
			const res = await startRealtimeTask(taskId, {
				mode,
				intervalSeconds: Math.max(2, Math.min(3600, Number(intervalSeconds) || 10)),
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
					) : (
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
					)}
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
