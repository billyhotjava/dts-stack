import { formatNumber } from "@/utils/format";

export const EXECUTOR_COUNT_MISSING = "执行器未提供";

type ExecutionRowCounts = {
	status?: string | null;
	rowsRead?: number | null;
	rowsWritten?: number | null;
	rowsFailed?: number | null;
};

/** Row counts come only from executor statistics; never infer them from task status or file size. */
export const formatExecutorCount = (value: number | null | undefined): string =>
	value == null ? EXECUTOR_COUNT_MISSING : formatNumber(value);

/** S10DC-168: a run that rejected rows is never a plain success; surface the rejected count. */
export const rejectedRowsNotice = (execution: ExecutionRowCounts | null | undefined): string | null => {
	const rejected = execution?.rowsFailed;
	if (rejected == null || rejected <= 0) return null;
	const read = execution?.rowsRead == null ? EXECUTOR_COUNT_MISSING : formatNumber(execution.rowsRead);
	const written = execution?.rowsWritten == null ? EXECUTOR_COUNT_MISSING : formatNumber(execution.rowsWritten);
	return `执行器拒绝 ${formatNumber(rejected)} 行脏数据（读取 ${read} 行，写入 ${written} 行），被拒记录未写入目标表；原因见执行日志中的 “The dirty data” 记录。`;
};
