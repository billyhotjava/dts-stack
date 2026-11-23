import { Tag, Tooltip } from "antd";
import type { IngestionExecutionDTO } from "@/api/ingestion";
import { formatShanghaiTimestamp as formatTimestamp } from "@/utils/format";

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

export default function ExecutionNotificationCell({ execution }: { execution: IngestionExecutionDTO }) {
	const status = execution.qualityWorkflowStatus;
	const qualityDisplay = status
		? qualityStates[status] || { label: "质量状态待核查" }
		: { label: execution.qualityPolicyRef ? "质量未发起" : "未配置" };

	return (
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
	);
}
