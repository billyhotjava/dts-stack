import { Button } from "./PrototypePrimitives";
import type {
	OrchestrationPlan,
	OrchestrationStageExecutionResult,
	PipelineOrchestrationExecuteResult,
} from "./services/modelTransformPipeline";

const stageKindLabels: Record<string, string> = {
	SQL_MODEL: "SQL 模型阶段",
	SCRIPT_REF: "脚本沙箱阶段",
	BULK_LOAD_REF: "批量加载阶段",
};
const stageStatusLabels: Record<string, string> = {
	PENDING: "待执行",
	RUNNING: "执行中",
	WAITING: "等待任务完成",
	SUCCESS: "成功",
	EXECUTED: "执行成功",
	PREVIEWED: "预览完成",
	FAILED: "失败",
	SKIPPED: "已跳过",
	PARTIAL: "部分失败",
	DRY_RUN: "预演通过",
	PLANNED: "已生成计划",
	DISPATCHED: "已提交",
	BLOCKED: "已阻塞",
	INCOMPLETE: "执行未完成",
};

const finishedStages = new Set(["SUCCESS", "EXECUTED", "PREVIEWED", "FAILED", "SKIPPED"]);

export function ModelTransformOrchestrationPlan({ plan }: { plan: OrchestrationPlan }) {
	return (
		<details open className="rounded border border-slate-200 bg-slate-50/70 p-3">
			<summary>
				编排编译预览通过：共 {plan.stages.length} 个阶段、
				{plan.targetArtifacts.length} 个输出目标、
				{plan.sharedStagingCtes.length} 个共享暂存 CTE（尚未执行）
			</summary>
			<ol className="mt-2 space-y-2 text-xs">
				{plan.stages.map((stage, idx) => (
					<li key={stage.stageId} className="rounded border border-slate-200 bg-white p-2">
						<div className="font-medium">
							#{idx + 1} {stage.stageId} · {stageKindLabels[stage.stageKind] || stage.stageKind}
							{stage.branchKey ? `（分支：${stage.branchKey}）` : ""}
							{stage.upstreamStageIds.length ? ` · 上游：${stage.upstreamStageIds.join("、")}` : ""}
						</div>
						{stage.scriptRef ? (
							<div className="mt-1 text-slate-600">
								脚本引用：{stage.scriptRef.scriptId} (v{stage.scriptRef.versionNo}, {stage.scriptRef.scriptType}
								{stage.scriptRef.timeoutSeconds ? `, 超时 ${stage.scriptRef.timeoutSeconds}s` : ""})
							</div>
						) : null}
						{stage.bulkLoadRef ? (
							<div className="mt-1 text-slate-600">
								批量加载：任务 {stage.bulkLoadRef.ingestionTaskId} → {stage.bulkLoadRef.targetSchema}.
								{stage.bulkLoadRef.targetTable} ({stage.bulkLoadRef.loadMode})
							</div>
						) : null}
						{stage.sql ? (
							<details className="mt-1">
								<summary>查看阶段编译语句</summary>
								<pre className="mt-1 max-h-48 overflow-auto rounded bg-slate-950 p-2 text-xs text-slate-100">
									{stage.sql}
								</pre>
							</details>
						) : null}
					</li>
				))}
			</ol>
			{plan.targetArtifacts.length > 0 ? (
				<div className="mt-2 space-y-1 text-xs">
					<strong>多目标产出清单</strong>
					<ul>
						{plan.targetArtifacts.map((target) => (
							<li key={target.targetNodeId}>
								{target.targetNodeId} → {target.targetName}
								{target.branchKey ? ` [${target.branchKey}]` : ""}（{target.fields.join(", ")}）
							</li>
						))}
					</ul>
				</div>
			) : null}
		</details>
	);
}

type RunResultProps = {
	value: PipelineOrchestrationExecuteResult;
	draftChanged: boolean;
	pollingError?: string;
	onResume: () => void;
};

export function ModelTransformOrchestrationRunResult({ value, draftChanged, pollingError, onResume }: RunResultProps) {
	const { execution, modelRevision } = value;
	const { dryRun, overallStatus, runId } = execution;
	const targetArtifactsById = new Map(execution.plan.targetArtifacts.map((target) => [target.targetNodeId, target]));
	const resultsById = new Map(execution.stages.map((stage) => [stage.stageId, stage]));
	const stages: OrchestrationStageExecutionResult[] = execution.plan.stages.map(
		(stage) => resultsById.get(stage.stageId) ?? { ...stage, status: "PENDING" },
	);
	const plannedIds = new Set(execution.plan.stages.map(({ stageId }) => stageId));
	stages.push(...execution.stages.filter(({ stageId }) => !plannedIds.has(stageId)));
	const finished = stages.filter(({ status }) => finishedStages.has(status)).length;

	return (
		<details open className="rounded border border-slate-200 bg-slate-50 p-3">
			<summary>
				{dryRun ? "编排预演结果" : runId ? "编排运行状态" : "编排执行结果"}：
				{stageStatusLabels[overallStatus] ?? overallStatus}（{dryRun ? "预演模式 DRY_RUN" : "真实执行"}，共{" "}
				{stages.length} 个阶段）
			</summary>
			{!dryRun ? (
				<div className="mt-2 space-y-1 text-xs">
					{runId ? (
						<p>
							编排运行编号 <span className="break-all font-mono">{runId}</span>
						</p>
					) : null}
					{draftChanged ? <p>本次运行对应模型版本 {modelRevision} 提交时的配置。</p> : null}
					{stages.length ? (
						<output className="block">
							<span>
								已处理 {finished} / {stages.length} 个阶段
							</span>
							<progress aria-label="编排阶段进度" className="ml-2 align-middle" max={stages.length} value={finished} />
						</output>
					) : null}
				</div>
			) : null}
			{pollingError ? (
				<div className="mt-2 flex flex-wrap items-center gap-2 text-xs">
					<p role="alert">运行状态跟踪已暂停。{pollingError}</p>
					<Button onClick={onResume}>重新查询运行状态</Button>
				</div>
			) : null}
			<ol aria-label="编排阶段执行结果" className="mt-2 space-y-2 text-xs">
				{stages.map((stage, idx) => (
					<li key={stage.stageId} className="rounded border border-slate-200 bg-white p-2">
						<div className="font-medium">
							#{idx + 1} {stage.stageId} · {stageKindLabels[stage.stageKind] || stage.stageKind} ({stage.stageKind}) ·
							状态：{stageStatusLabels[stage.status] ?? stage.status}
							{stage.branchKey ? `（分支：${stage.branchKey}）` : ""}
							{stage.upstreamStageIds.length ? ` · 上游：${stage.upstreamStageIds.join("、")}` : ""}
						</div>
						{stage.summary ? <div className="mt-1 text-slate-600">{stage.summary}</div> : null}
						{stage.previewRowCount != null ? (
							<div className="mt-1 text-slate-700">返回预览行数：{stage.previewRowCount}</div>
						) : null}
						{stage.scriptExecution ? (
							<div className="mt-1 text-slate-700">
								脚本执行：{stage.scriptExecution.scriptId} (v{stage.scriptExecution.versionNo},{" "}
								{stage.scriptExecution.scriptType})
								{stage.scriptExecution.runId ? ` · runId=${stage.scriptExecution.runId}` : ""}
								{stage.scriptExecution.executionId ? ` · executionId=${stage.scriptExecution.executionId}` : ""}
								{stage.scriptExecution.isolationMode ? ` · isolationMode=${stage.scriptExecution.isolationMode}` : ""}
								{stage.scriptExecution.runStatus ? ` · runStatus=${stage.scriptExecution.runStatus}` : ""}
								{stage.scriptExecution.exitCode != null ? ` · exitCode=${stage.scriptExecution.exitCode}` : ""}
							</div>
						) : null}
						{stage.bulkLoadPlan ? (
							<div className="mt-1 text-slate-700">
								批量加载：任务 {stage.bulkLoadPlan.ingestionTaskId} → {stage.bulkLoadPlan.qualifiedTarget} (
								{stage.bulkLoadPlan.loadMode})
								{stage.bulkLoadPlan.runId != null ? ` · 加载任务运行编号 ${stage.bulkLoadPlan.runId}` : ""}
								{stage.bulkLoadPlan.runStatus ? ` · ${stage.bulkLoadPlan.runStatus}` : ""}
							</div>
						) : null}
						{stage.targetWrites && stage.targetWrites.length > 0 ? (
							<div className="mt-1 space-y-0.5 text-slate-700">
								{stage.targetWrites.map((write) => {
									const artifact = targetArtifactsById.get(stage.stageId);
									return (
										<div key={`${stage.stageId}:${write.datasetId}`}>
											目标写入：{artifact ? `${artifact.targetName} · ` : ""}资产 {write.datasetId} · 写入{" "}
											{write.rowsWritten} 行
										</div>
									);
								})}
							</div>
						) : null}
						{stage.errorMessage ? (
							<div role="alert" className="mt-1 text-red-700">
								执行错误：{stage.errorMessage}
							</div>
						) : null}
					</li>
				))}
			</ol>
		</details>
	);
}
