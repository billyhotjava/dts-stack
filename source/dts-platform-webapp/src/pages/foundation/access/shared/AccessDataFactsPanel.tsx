import { Alert, Button, Card, Descriptions, Space, Spin, Tag } from "antd";
import { useCallback, useEffect, useRef, useState } from "react";
import { getIngestionFacts, type IngestionFacts } from "@/api/ingestionFacts";
import { formatShanghaiTimestamp as formatTimestamp } from "@/utils/format";
import { executionStatusPresentation } from "./executionState";

export default function AccessDataFactsPanel({
	taskId,
	onRefreshLatestExecution,
}: {
	taskId: number;
	onRefreshLatestExecution: () => Promise<void>;
}) {
	const [facts, setFacts] = useState<IngestionFacts | null>(null);
	const [error, setError] = useState<string | null>(null);
	const [loading, setLoading] = useState(false);
	const requestSequence = useRef(0);
	const load = useCallback(async () => {
		const request = ++requestSequence.current;
		setLoading(true);
		try {
			const result = await getIngestionFacts(taskId);
			if (request !== requestSequence.current) return;
			if (result.taskId !== taskId) throw new Error("数据状态与当前任务不一致，请刷新");
			setFacts(result);
			setError(null);
		} catch (failure) {
			if (request !== requestSequence.current) return;
			setFacts(null);
			setError(failure instanceof Error ? failure.message : "数据状态暂时无法读取");
		} finally {
			if (request === requestSequence.current) setLoading(false);
		}
	}, [taskId]);
	useEffect(() => {
		void load();
		return () => {
			requestSequence.current++;
		};
	}, [load]);
	const attempt = facts?.latestAttempt;
	const committed = facts?.lastCommittedBatch;
	const worker = facts?.apiWorker;
	const workerPhase = worker?.executionId === attempt?.id ? worker?.phase : undefined;
	const display = executionStatusPresentation(attempt?.status);
	const targetChanged =
		facts?.configuredTarget.ownership === "MODEL_DEPLOYED" &&
		Boolean(facts.configuredTarget.physicalVersion && committed?.target.physicalVersion) &&
		facts.configuredTarget.physicalVersion !== committed?.target.physicalVersion;

	return (
		<Card
			title="数据状态"
			size="small"
			extra={
				<Button
					size="small"
					loading={loading}
					onClick={() => {
						void load();
						void onRefreshLatestExecution();
					}}
				>
					刷新
				</Button>
			}
		>
			<Space direction="vertical" size={12} style={{ width: "100%" }}>
				{error && <Alert type="error" showIcon message={error} />}
				{loading && !facts && <Spin />}
				{facts && (
					<>
						<Descriptions size="small" column={{ xs: 1, sm: 2 }}>
							<Descriptions.Item label="最近一次运行">
								{attempt ? <Tag color={display.color}>{display.text}</Tag> : "尚无运行记录"}
							</Descriptions.Item>
							<Descriptions.Item label="运行编号">
								{attempt?.executionId || (attempt ? `#${attempt.id}` : "—")}
							</Descriptions.Item>
							<Descriptions.Item label="最近已提交批次">
								{committed ? committed.execution.batchId || `执行 #${committed.execution.id}` : "尚无已提交批次"}
							</Descriptions.Item>
							<Descriptions.Item label="提交行数">
								{committed
									? committed.execution.rowsWritten === null
										? "未确认"
										: committed.execution.rowsWritten
									: "—"}
							</Descriptions.Item>
							<Descriptions.Item label="完成时间">
								{committed?.execution.endTime ? formatTimestamp(committed.execution.endTime) : "未记录"}
							</Descriptions.Item>
							<Descriptions.Item label="业务覆盖">{committed ? "未声明" : "—"}</Descriptions.Item>
							<Descriptions.Item label="批次目标">
								{committed?.targetTables
									.map((table) => table.qualifiedName || table.name)
									.filter(Boolean)
									.join("、") || "未记录"}
							</Descriptions.Item>
						</Descriptions>
						{attempt?.failureCategory === "API_COMMIT_PENDING" && (
							<Alert type="warning" showIcon message="本次数据提交结果正在核对，核对完成前请勿重复运行。" />
						)}
						{workerPhase === "STOP_REQUESTED" && (
							<Alert type="warning" showIcon message="本次运行正在等待底层操作停止，结束后才能再次执行。" />
						)}
						{workerPhase === "COMMITTING" && (
							<Alert type="info" showIcon message="本次运行正在确认数据提交结果，请等待完成。" />
						)}
						{committed && committed.referenceStatus !== "KNOWN" && (
							<Alert type="warning" showIcon message="历史批次的原接入配置或批次身份不完整，使用前需要核查。" />
						)}
						{targetChanged && (
							<Alert type="warning" showIcon message="最近已提交批次属于此前目标，当前目标的数据状态需要另行确认。" />
						)}
					</>
				)}
			</Space>
		</Card>
	);
}
