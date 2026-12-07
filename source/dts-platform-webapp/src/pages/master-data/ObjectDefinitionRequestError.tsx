import { Alert, Button } from "antd";
import { isAxiosError } from "axios";

type DefinitionProblem = { code?: string; detail?: string; field?: string; fields?: string[] };

export function ObjectDefinitionRequestError({
	error,
	operation,
	onRetry,
	onRefresh,
}: {
	error: Error;
	operation: string;
	onRetry?: () => void;
	onRefresh?: () => void;
}) {
	const response = isAxiosError<DefinitionProblem>(error) ? error.response : undefined;
	const status = response?.status;
	const problem = response?.data;
	const byStatus: Record<number, string> = {
		400: "请检查对象定义和字段配置。",
		403: "当前账号无权执行此操作，请联系管理员。",
		404: "未找到相应对象或版本，请刷新后重试。",
		409: "对象定义已发生变化，请刷新后重新操作。",
		503: "主数据服务暂不可用，请稍后重试。",
	};
	const byCode: Record<string, string> = {
		MDM_OBJECT_INVALID_DEFINITION: "对象定义未通过校验，请检查字段、角色和规则。",
		MDM_OBJECT_CODE_CONFLICT: "该对象编码已使用，请修改编码或查看已有对象。",
		MDM_OBJECT_INVALID_STATE: "当前版本状态无法执行此操作，请刷新版本。",
		MDM_OBJECT_SELF_REVIEW: "请由其他有审核权限的人员处理此版本。",
		MDM_OBJECT_INCOMPATIBLE_DEFINITION: "本次变更与正式版本不兼容。",
	};
	const fields = problem?.fields ?? (problem?.field ? [problem.field] : []);
	const fieldDetails = fields.length ? `涉及配置：${fields.join("、")}` : undefined;
	const details = problem?.code === "MDM_OBJECT_INCOMPATIBLE_DEFINITION" ? (fieldDetails ?? problem.detail) : undefined;
	const action = status === 409 ? (onRefresh ?? onRetry) : onRetry;
	return (
		<Alert
			showIcon
			type={status === 403 || status === 409 ? "warning" : "error"}
			message={byCode[problem?.code ?? ""] ?? byStatus[status ?? 0] ?? `${operation}失败，请重试。`}
			description={details}
			action={
				action && status !== 403 ? <Button onClick={action}>{status === 409 ? "刷新" : "重试"}</Button> : undefined
			}
		/>
	);
}
