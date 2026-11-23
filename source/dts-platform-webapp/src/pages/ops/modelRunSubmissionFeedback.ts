import type { PlanOperationalRunResult } from "@/api/modelSpecApi";

export function modelRunSubmissionFeedback(result: Pick<PlanOperationalRunResult, "status" | "replayed">): {
	type: "success" | "error" | "warning" | "info";
	message: string;
} {
	const subject = result.replayed ? "已核对原运行。" : "";
	switch (result.status.toUpperCase()) {
		case "COMPLETED":
			return { type: "success", message: `${subject}本次运行已完成。` };
		case "FAILED":
		case "BLOCKED":
			return { type: "error", message: `${subject}本次运行已失败，请查看实例中的失败原因。` };
		case "CANCELLED":
		case "CANCELED":
			return { type: "warning", message: `${subject}本次运行已停止。` };
		case "UNKNOWN":
			return { type: "warning", message: `${subject}本次运行结果待确认，请查看实例中的状态。` };
		case "CANCEL_REQUESTED":
			return { type: "info", message: `${subject}正在停止本次运行。` };
		case "RUNNING":
			return { type: "info", message: `${subject}本次运行正在执行，可在任务实例查看进度。` };
		default:
			return { type: "info", message: `${subject}运行已提交，可在任务实例查看进度和结果。` };
	}
}
