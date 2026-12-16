import { Alert, Button, Collapse, Descriptions, Space, Typography } from "antd";
import { useState } from "react";
import { type IngestionExecutionDTO, type IngestionTaskDTO, ingestionTaskAPI } from "@/api/ingestion";
import { ResAnalysisPanel } from "./ResAnalysisPanel";
import { ResBatchProgress } from "./ResBatchProgress";
import { ResCaseHistory } from "./ResCaseHistory";
import { ResQualityPanel } from "./ResQualityPanel";
import { safeAccessPlanErrorMessage } from "./useAccessPlanWizard";

type Props = {
	task: IngestionTaskDTO;
	latest: IngestionExecutionDTO | null;
	onAdmitted: () => Promise<void>;
};

export function ResTaskSummary({ task, latest, onAdmitted }: Props) {
	const [pending, setPending] = useState(false);
	const [error, setError] = useState("");
	const source = task.sourceConfig;
	const spec = source._resCase;
	if (!spec?.coverage || !spec.revisionId)
		return <Alert type="warning" message="未读取到 RES 修订登记，请核对原任务。" />;
	const { startTimeS, endTimeS, expectedRows } = spec.coverage;
	const draft = task.status === "draft";
	const verified = !spec.batchId && latest?.status.toLowerCase() === "success" && latest.rowsWritten === expectedRows;

	async function admit() {
		if (!task.id || pending) return;
		setError("");
		setPending(true);
		try {
			await ingestionTaskAPI.admitTask(task.id);
		} catch (err) {
			setError(safeAccessPlanErrorMessage(err, "准入未通过，请核对文件封存和目标权限。"));
			return;
		} finally {
			setPending(false);
		}
		await onAdmitted();
	}

	return (
		<Space direction="vertical" className="w-full">
			<Descriptions title="RES 算例与入库修订" size="small" bordered column={{ xs: 1, sm: 1, md: 2 }}>
				<Descriptions.Item label="算例标识">{spec.caseKey}</Descriptions.Item>
				{spec.projectName && <Descriptions.Item label="目标数据模型">{spec.projectName}</Descriptions.Item>}
				{spec.revisionNo && <Descriptions.Item label="本任务版本">V{spec.revisionNo}</Descriptions.Item>}
				<Descriptions.Item label="原始文件">{source._originalName}</Descriptions.Item>
				<Descriptions.Item label="模板与字典">
					{spec.templateVersion} · {spec.dictionaryVersion}
				</Descriptions.Item>
				<Descriptions.Item label="目标表">{source._fileLanding?.targetTable}</Descriptions.Item>
				<Descriptions.Item label="工况说明">{spec.review?.condition || "未填写"}</Descriptions.Item>
				<Descriptions.Item label="确认范围">
					{startTimeS}～{endTimeS} 秒 · {expectedRows} 行
				</Descriptions.Item>
				<Descriptions.Item label="修订编号">{spec.revisionId}</Descriptions.Item>
				<Descriptions.Item label="最近执行">
					{latest ? `#${latest.id} · ${verified ? "已核验入库" : "详见运行历史"}` : "暂无记录"}
				</Descriptions.Item>
				<Descriptions.Item label="文件摘要">
					<Typography.Text style={{ wordBreak: "break-all" }}>{source._fileHash}</Typography.Text>
				</Descriptions.Item>
			</Descriptions>
			{spec.caseId && source._fileLanding?.targetDataSourceId && source._fileLanding.targetTable && (
				<ResCaseHistory
					key={spec.caseId}
					source={source._fileLanding.targetDataSourceId}
					table={source._fileLanding.targetTable}
					caseId={spec.caseId}
				/>
			)}
			{spec.batchId && <ResBatchProgress key={spec.batchId} batchId={spec.batchId} />}
			<Collapse
				key={spec.revisionId}
				items={[
					{ key: "quality", label: "质量报告、复核与原始行追溯", children: <ResQualityPanel task={task} /> },
					{ key: "analysis", label: "模型有效算例分析与导出", children: <ResAnalysisPanel task={task} /> },
				]}
			/>
			{draft && (
				<Alert
					type={error ? "error" : "info"}
					message={error || "已登记，尚未准入。继续准入后可核对存储审批并执行。"}
					action={
						<Button loading={pending} onClick={() => void admit()}>
							继续准入
						</Button>
					}
				/>
			)}
		</Space>
	);
}
