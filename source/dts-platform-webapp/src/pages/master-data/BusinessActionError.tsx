import { Alert, Button } from "antd";
import { isAxiosError } from "axios";

export function BusinessActionError({
	error,
	operation,
	onRetry,
}: {
	error: Error;
	operation: string;
	onRetry?: () => void;
}) {
	const response = isAxiosError<{ detail?: string }>(error) ? error.response : undefined;
	const status = response?.status;
	const messages: Record<number, string> = {
		400: "请检查记录字段和操作说明。",
		403: "当前账号无权执行此操作。",
		404: "未找到相应记录，请刷新后重试。",
		409: "当前版本已发生变化，请刷新后重新操作。",
		503: "主数据服务暂不可用，请稍后重试。",
	};
	const detail = status && status < 500 ? response?.data?.detail : undefined;
	return (
		<Alert
			showIcon
			type={status === 403 || status === 409 ? "warning" : "error"}
			message={detail || (status ? messages[status] : undefined) || `${operation}失败，请重试。`}
			action={onRetry && status !== 403 ? <Button onClick={onRetry}>重试</Button> : undefined}
		/>
	);
}
