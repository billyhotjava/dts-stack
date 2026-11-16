import { Alert, Button, Card, Descriptions, Drawer, message, Space, Spin, Tag, Tooltip } from "antd";
import { useCallback, useEffect, useState } from "react";
import type { IngestionExecutionDTO } from "@/api/ingestion";
import {
	getIngestionNotifications,
	type IngestionNotificationOutcome,
	type IngestionNotifications,
	retryIngestionNotification,
} from "@/api/ingestionNotifications";
import { formatTimestamp } from "@/utils/format";

const qualityStates: Record<string, { label: string; color?: string }> = {
	PENDING: { label: "质量待启动" },
	TRIGGERING: { label: "质量启动中", color: "processing" },
	RETRY_WAIT: { label: "质量待重试", color: "warning" },
	FAILED: { label: "质量启动失败", color: "error" },
	EXHAUSTED: { label: "质量重试已用尽", color: "error" },
	TRIGGERED: { label: "质量已发起", color: "blue" },
	NOT_CONFIGURED: { label: "未配置" },
	NOT_SCHEDULED: { label: "质量未发起" },
};
const lineageStates: Record<string, { label: string; color?: string }> = {
	PENDING: { label: "待登记" },
	SENDING: { label: "登记中", color: "processing" },
	RETRY_WAIT: { label: "待重试", color: "warning" },
	FAILED: { label: "登记失败", color: "error" },
	EXHAUSTED: { label: "重试次数已用尽", color: "error" },
	DELIVERED: { label: "已登记", color: "green" },
	NOT_SCHEDULED: { label: "未安排" },
};
const pendingStates = new Set(["PENDING", "SENDING", "RETRY_WAIT", "TRIGGERING"]);

export default function ExecutionNotificationCell({
	taskId,
	execution,
}: {
	taskId: number;
	execution: IngestionExecutionDTO;
}) {
	const [open, setOpen] = useState(false);
	const [loading, setLoading] = useState(false);
	const [snapshot, setSnapshot] = useState<IngestionNotifications | null>(null);
	const [error, setError] = useState<string | null>(null);
	const [retrying, setRetrying] = useState<"lineage" | "quality" | null>(null);
	const load = useCallback(async () => {
		setLoading(true);
		try {
			setSnapshot(await getIngestionNotifications(taskId, execution.id));
			setError(null);
		} catch (failure) {
			setSnapshot(null);
			setError(failure instanceof Error ? failure.message : "后续处理状态暂时无法读取");
		} finally {
			setLoading(false);
		}
	}, [taskId, execution.id]);

	useEffect(() => {
		if (open) void load();
	}, [open, load]);
	useEffect(() => {
		if (
			!open ||
			!snapshot ||
			![snapshot.lineage.status, snapshot.quality.status].some((status) => pendingStates.has(status))
		)
			return;
		const timer = window.setTimeout(() => {
			void load();
		}, 5000);
		return () => window.clearTimeout(timer);
	}, [open, snapshot, load]);

	const retry = async (kind: "lineage" | "quality") => {
		setRetrying(kind);
		let result: IngestionNotifications;
		try {
			result = await retryIngestionNotification(taskId, execution.id, kind);
		} catch (failure) {
			message.error(failure instanceof Error ? failure.message : "提交重试失败，请刷新状态");
			return;
		} finally {
			setRetrying(null);
		}
		setSnapshot(result);
		message.success("已安排后续处理重试");
	};

	const status = snapshot?.quality.status || execution.qualityWorkflowStatus;
	const qualityDisplay = status
		? qualityStates[status] || { label: "质量状态待核查" }
		: { label: execution.qualityPolicyRef ? "质量未发起" : "未配置" };
	const outcome = (kind: "lineage" | "quality", value: IngestionNotificationOutcome) => {
		const display = (kind === "lineage" ? lineageStates : qualityStates)[value.status] || { label: "状态待核查" };
		return (
			<Card
				size="small"
				title={kind === "lineage" ? "目录与血缘" : "质量流程"}
				extra={<Tag color={display.color}>{display.label}</Tag>}
			>
				<Descriptions size="small" column={1}>
					<Descriptions.Item label="累计尝试">
						{value.attemptCount} / {value.maxAttempts}
					</Descriptions.Item>
					{value.nextAttemptAt && (
						<Descriptions.Item label="下次尝试">{formatTimestamp(value.nextAttemptAt)}</Descriptions.Item>
					)}
					{value.workflowId && <Descriptions.Item label="流程编号">{value.workflowId}</Descriptions.Item>}
				</Descriptions>
				{value.error && (
					<Alert
						type="error"
						showIcon
						message={
							kind === "lineage"
								? "目录登记未完成，请检查平台连接及接入配置后重试。"
								: "质量流程未启动，请检查质量配置及平台连接后重试。"
						}
					/>
				)}
				{value.status === "TRIGGERED" && <Alert type="info" message="质量流程已发起，检测结论请查看质量工作流。" />}
				{value.canRetry && (
					<Button
						style={{ marginTop: 12 }}
						loading={retrying === kind}
						disabled={retrying !== null}
						onClick={() => {
							void retry(kind);
						}}
					>
						重试后续处理
					</Button>
				)}
			</Card>
		);
	};

	return (
		<>
			<Space direction="vertical" size={0}>
				<Tooltip
					title={
						status === "TRIGGERED"
							? "质量流程已发起，检测结论请查看质量工作流。"
							: execution.qualityWorkflowError ||
								(execution.qualityWorkflowNextRetryAt
									? `下次尝试：${formatTimestamp(execution.qualityWorkflowNextRetryAt)}`
									: undefined)
					}
				>
					<Tag color={qualityDisplay.color}>{qualityDisplay.label}</Tag>
				</Tooltip>
				<Button type="link" size="small" onClick={() => setOpen(true)}>
					后续处理
				</Button>
			</Space>
			<Drawer title="后续处理" open={open} onClose={() => setOpen(false)} width={520}>
				<Space direction="vertical" size={16} style={{ width: "100%" }}>
					<Button
						loading={loading}
						onClick={() => {
							void load();
						}}
					>
						刷新状态
					</Button>
					{error && <Alert type="error" showIcon message={error} />}
					{loading && !snapshot && <Spin />}
					{snapshot && (
						<>
							{snapshot.dataStatus !== "success" && (
								<Alert type="warning" message="接入数据尚未确认成功，暂不能重试后续处理。" />
							)}
							{outcome("lineage", snapshot.lineage)}
							{outcome("quality", snapshot.quality)}
						</>
					)}
				</Space>
			</Drawer>
		</>
	);
}
