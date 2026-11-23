import type { AirflowTaskInstance } from "@/api/platformApi";
import type { OpsInstance } from "@/api/services/opsService";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { isFailedInstanceStatus } from "./opsInstanceActions";

export const isManagedModelDag = (dagId?: string | null) =>
	Boolean(dagId && /^(dts_release_build_|dts_plan_)/.test(dagId));

const ACTIVE_PLATFORM_RUN_STATES = new Set([
	"PENDING",
	"CLAIMED",
	"QUEUED",
	"SUBMITTED",
	"SCHEDULED",
	"RUNNING",
	"CANCEL_REQUESTED",
]);
const STARTED_STEP_STATES = new Set(["SUCCESS", "FAILED", "RUNNING", "UP_FOR_RETRY", "UP_FOR_RESCHEDULE", "DEFERRED"]);

export function isModelRunDataResultPending(status?: string, platformStatus?: string) {
	const actual = status?.toUpperCase();
	const platform = platformStatus?.toUpperCase();
	return (
		platform === "UNKNOWN" ||
		((actual === "SUCCESS" || actual === "FAILED") && !!platform && ACTIVE_PLATFORM_RUN_STATES.has(platform))
	);
}

export function hasStartedLogStep(step: AirflowTaskInstance) {
	const state = step.state?.toUpperCase();
	return !!step.start_date || (state ? STARTED_STEP_STATES.has(state) : (step.try_number ?? 0) > 0);
}

export function instanceTypeLabel(entryKey?: string) {
	return (
		({ INGESTION_TASK: "数据接入", DBT_RUN: "模型加工", AIRFLOW_DAG: "调度任务" } as Record<string, string>)[
			entryKey || ""
		] || "其他任务"
	);
}

export function instanceTaskName(record: OpsInstance) {
	if (!record.artifactName || record.artifactName === record.dagId) {
		if (record.dagId?.startsWith("dts_release_build_")) return "模型发布构建";
		if (record.dagId?.startsWith("dts_plan_")) return "已发布模型加工";
	}
	return record.artifactName || record.dagId || "未命名任务";
}

export function instanceStatusLabel(status?: string | null) {
	const value = String(status || "").toUpperCase();
	const labels: Record<string, string> = {
		SUBMITTED: "已提交",
		CLAIMED: "正在准备",
		UP_FOR_RETRY: "等待重试",
		UP_FOR_RESCHEDULE: "等待继续",
		UPSTREAM_FAILED: "上游失败",
		DEFERRED: "等待条件满足",
		REMOVED: "已移除",
		TIMED_OUT: "超时",
		TIMEOUT: "超时",
		WARN: "有告警",
		TRIAL_SUCCEEDED: "试算成功",
		TRIAL_FAILED: "试算失败",
		CANCEL_REQUESTED: "正在停止",
	};
	return labels[value] || statusLabel(value, "待确认");
}

export function instanceStatusColor(status?: string | null) {
	const value = String(status || "").toUpperCase();
	if (value === "TRIAL_FAILED") return "red";
	if (value === "TRIAL_SUCCEEDED") return "green";
	if (isFailedInstanceStatus(value)) return "red";
	if (["SUCCESS", "SUCCEEDED", "FINISHED", "PASSED", "PASS"].includes(value)) return "green";
	if (["RUNNING", "BUILDING"].includes(value)) return "blue";
	if (["QUEUED", "PENDING", "SUBMITTED", "SCHEDULED", "UP_FOR_RETRY", "WARN"].includes(value)) return "orange";
	return "default";
}

export function formatRunDuration(value?: number | null) {
	if (value == null || !Number.isFinite(value) || value < 0) return "—";
	if (value < 1000) return `${Math.round(value)} 毫秒`;
	if (value < 60000) return `${(value / 1000).toFixed(1)} 秒`;
	const seconds = Math.floor(value / 1000);
	if (seconds < 3600) return `${Math.floor(seconds / 60)} 分 ${seconds % 60} 秒`;
	return `${Math.floor(seconds / 3600)} 小时 ${Math.floor((seconds % 3600) / 60)} 分`;
}

export function executionStepLabel(taskId: string) {
	return (
		(
			{
				prepare_runtime: "准备执行环境",
				dbt_build: "执行模型加工",
				sync_manifest_and_probe: "同步结果与核验",
				finalize_run: "结束本次运行",
				dbt_run: "执行加工任务",
			} as Record<string, string>
		)[taskId] || taskId
	);
}

export function selectLogTask(instances: AirflowTaskInstance[]) {
	return (
		instances.find((item) => isFailedInstanceStatus(item.state)) ||
		instances.find((item) => String(item.state).toLowerCase() === "running") ||
		instances.find((item) => item.task_id === "dbt_build") ||
		instances[0]
	);
}
