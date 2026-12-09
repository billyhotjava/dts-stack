import { Alert, Button } from "antd";
import { isAxiosError } from "axios";

export type BusinessProblem = { code?: string; detail?: string; field?: string };

export const readBusinessProblem = (error: Error | null) =>
	isAxiosError<BusinessProblem>(error) ? error.response?.data : undefined;

export function BusinessActionError({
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
	const response = isAxiosError<BusinessProblem>(error) ? error.response : undefined;
	const status = response?.status;
	const problem = response?.data;
	const messages: Record<number, string> = {
		400: "请检查记录字段和操作说明。",
		403: "当前账号无权执行此操作。",
		404: "记录不存在或当前账号无权查看。",
		409: "当前版本已发生变化，请刷新后重新操作。",
		503: "主数据服务暂不可用，请稍后重试。",
	};
	const byCode: Record<string, string> = {
		MDM_RECORD_CODE_EXHAUSTED: "此对象的编码流水已用尽，请联系对象管理员。",
		MDM_RECORD_DUPLICATE_KEY: "业务主键已存在，请刷新台账后检查已有记录。",
		MDM_RECORD_STATE_CONFLICT: messages[409],
		MDM_RECORD_VERSION_CONFLICT: messages[409],
		MDM_RECORD_REQUEST_CONFLICT: messages[409],
		MDM_RECORD_UNIQUE_CONFLICT: "字段值与已生效记录重复，请修改后重新提交。",
		MDM_RECORD_DEFINITION_REQUIRED: "对象定义已发生变化，请刷新后重新操作。",
		MDM_RECORD_PERMISSION_REQUIRED: messages[403],
		MDM_RECORD_NOT_FOUND: messages[404],
	};
	const uniqueConflict = status === 409 && problem?.code === "MDM_RECORD_UNIQUE_CONFLICT";
	const guidance = status === 400 || status === 422 || uniqueConflict ? problem?.detail : undefined;
	const serviceFailure = status && status >= 500 ? messages[503] : undefined;
	const refreshable = !uniqueConflict && problem?.code !== "MDM_RECORD_CODE_EXHAUSTED";
	const action = status === 409 ? (refreshable ? (onRefresh ?? onRetry) : undefined) : onRetry;
	return (
		<Alert
			showIcon
			type={status === 403 || status === 409 ? "warning" : "error"}
			message={
				guidance ||
				byCode[problem?.code ?? ""] ||
				serviceFailure ||
				(status ? messages[status] : undefined) ||
				`${operation}失败，请重试。`
			}
			action={
				action && status !== 403 ? <Button onClick={action}>{status === 409 ? "刷新" : "重试"}</Button> : undefined
			}
		/>
	);
}
