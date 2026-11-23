import { Button, Typography } from "antd";
import { useEffect, useState } from "react";
import { listAirflowTaskInstances } from "@/api/platformApi";
import { isModelRunDag, listModelRunTasks } from "@/api/services/opsService";
import { useLogPreview } from "@/components/log-preview/LogPreviewContext";
import { normalizeModelingRequestFailure } from "@/pages/data-modeling/prototype/services/planningProjectionService";
import { executionStepLabel, hasStartedLogStep, selectLogTask } from "./opsRunPresentation";

export function ModelRunLogButton({ dagId, runId }: { dagId: string; runId: string }) {
	const { openLogPreview } = useLogPreview();
	const [loading, setLoading] = useState(false);
	const [notice, setNotice] = useState("");
	const [awaitingStep, setAwaitingStep] = useState(false);
	useEffect(() => {
		if (!loading) return;
		let current = true;
		const request = isModelRunDag(dagId) ? listModelRunTasks(dagId, runId) : listAirflowTaskInstances(dagId, runId);
		void request
			.then(
				(result) => {
					if (!current) return;
					const task = selectLogTask((result?.task_instances ?? []).filter(hasStartedLogStep));
					if (!task) {
						setAwaitingStep(true);
						setNotice("暂无已开始的执行步骤，请稍后再次查看。");
						return;
					}
					openLogPreview({
						entryKey: "AIRFLOW_DAG",
						dagId,
						dagRunId: runId,
						taskId: task.task_id,
						tryNumber: Math.max(1, task.try_number ?? 1),
						title: `运行日志 · ${executionStepLabel(task.task_id)}`,
					});
				},
				(error: unknown) => {
					if (current) setNotice(normalizeModelingRequestFailure(error, "执行步骤读取失败，请再次查看。").message);
				},
			)
			.finally(() => {
				if (current) setLoading(false);
			});
		return () => {
			current = false;
		};
	}, [dagId, loading, openLogPreview, runId]);

	return (
		<>
			<Button
				type="link"
				size="small"
				style={{ paddingInline: 0 }}
				loading={loading}
				onClick={() => {
					setNotice("");
					setAwaitingStep(false);
					setLoading(true);
				}}
			>
				查看日志
			</Button>
			{notice ? (
				<Typography.Text
					type={awaitingStep ? "secondary" : "danger"}
					aria-live="polite"
					style={{ display: "block", fontSize: 12, whiteSpace: "normal" }}
				>
					{notice}
				</Typography.Text>
			) : null}
		</>
	);
}
