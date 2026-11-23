// @vitest-environment jsdom
import React, { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const fixture = vi.hoisted(() => ({
	rows: [] as any[],
	history: vi.fn(),
	list: vi.fn(),
	confirm: undefined as any,
	cancel: vi.fn(),
	execute: vi.fn(),
	retry: vi.fn(),
	execution: vi.fn(),
	latest: vi.fn(),
	success: vi.fn(),
	info: vi.fn(),
	error: vi.fn(),
}));
vi.mock("@/api/ingestion", () => ({
	ingestionTaskAPI: {
		getTask: vi.fn(async () => ({ id: 13, name: "订单接入", status: "active", syncMode: "full_refresh" })),
		getExecutions: fixture.list,
		getHistorySync: fixture.history,
		cancelExecution: fixture.cancel,
		executeTaskAsync: fixture.execute,
		retryExecutionAsync: fixture.retry,
		getExecution: fixture.execution,
		getLatestExecution: fixture.latest,
	},
}));
vi.mock("@/components/table", () => ({
	CompactTable: ({ columns, dataSource }: any) => (
		<table>
			<tbody>
				{dataSource.map((row: any) => (
					<tr key={row.id}>
						{columns.map((column: any, index: number) => (
							<td key={column.key || index}>
								{column.render ? column.render(row[column.dataIndex], row) : String(row[column.dataIndex] ?? "")}
							</td>
						))}
					</tr>
				))}
			</tbody>
		</table>
	),
}));
vi.mock("antd", () => {
	const Box = ({ children }: any) => <div>{children}</div>;
	const Input: any = ({ value, onChange }: any) => <input value={value || ""} onChange={onChange} />;
	Input.Search = Input;
	const Form: any = Box;
	Form.useForm = () => [{ resetFields: vi.fn() }];
	Form.Item = Box;
	return {
		Alert: ({ message, description }: any) => (
			<div>
				{message}
				{description}
			</div>
		),
		Button: ({ children, onClick, disabled, loading }: any) => (
			<button disabled={disabled || loading} onClick={onClick}>
				{children}
			</button>
		),
		Card: ({ title, extra, children }: any) => (
			<div>
				{title}
				{extra}
				{children}
			</div>
		),
		DatePicker: { RangePicker: Box },
		Drawer: ({ open, children }: any) => (open ? <div>{children}</div> : null),
		Form,
		Input,
		Modal: Object.assign(
			({ open, children, footer }: any) =>
				open ? (
					<div>
						{children}
						{footer}
					</div>
				) : null,
			{
				confirm: (options: any) => {
					fixture.confirm = options;
				},
			},
		),
		message: { success: fixture.success, info: fixture.info, error: fixture.error, warning: vi.fn() },
		Progress: ({ percent }: any) => <div role="progressbar">{percent}%</div>,
		Segmented: Box,
		Select: Box,
		Space: Box,
		Spin: Box,
		Tag: Box,
		Tooltip: Box,
		Typography: { Text: Box, Paragraph: Box, Title: Box },
	};
});
import ExecutionHistoryTable from "./ExecutionHistoryTable";

describe("execution cancellation", () => {
	let host: HTMLDivElement;
	let root: Root;
	const row = (status: string) => ({
		id: 90,
		executionId: "ingestion_execution_90",
		taskId: 13,
		status,
		triggerMode: "MANUAL",
	});
	const buttons = (text: string) =>
		Array.from(host.querySelectorAll("button")).filter((button) => button.textContent === text);
	const render = async (status = "running") => {
		fixture.rows = [row(status)];
		await act(async () => {
			root.render(<ExecutionHistoryTable taskId={13} />);
		});
	};
	beforeEach(() => {
		vi.clearAllMocks();
		fixture.confirm = undefined;
		fixture.cancel.mockReset();
		fixture.execute.mockReset().mockResolvedValue({ executionId: 91, pollIntervalMs: 1000 });
		fixture.retry.mockReset().mockResolvedValue({ retryExecutionId: 92, pollIntervalMs: 1000 });
		fixture.execution.mockReset();
		fixture.history.mockReset().mockResolvedValue({
			status: "PENDING",
			checkedAt: null,
			message: "后台正在补齐历史，当前显示已保存的运行记录。",
		});
		fixture.list
			.mockReset()
			.mockImplementation(async () => ({ content: fixture.rows, totalElements: fixture.rows.length }));
		host = document.createElement("div");
		document.body.append(host);
		root = createRoot(host);
		(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
	});
	afterEach(async () => {
		await act(async () => root.unmount());
		host.remove();
		vi.useRealTimers();
	});
	it("renders run history in Beijing time regardless of the browser time zone", async () => {
		fixture.rows = [{ ...row("failed"), startTime: "2026-11-23T22:50:29Z", endTime: "2026-11-24T06:50:44+08:00" }];
		await act(async () => root.render(<ExecutionHistoryTable taskId={13} />));
		expect(host.textContent).toContain("2026/11/24 06:50:29");
		expect(host.textContent).toContain("2026/11/24 06:50:44");
		expect(host.textContent).toContain("15秒");
	});
	it("polls the submitted execution identity and shows resource waiting without invented progress", async () => {
		fixture.execution.mockResolvedValue({ ...row("preparing"), id: 91, resourceReserved: false });
		await render("success");
		await act(async () => buttons("执行任务")[0].click());
		expect(fixture.execution).toHaveBeenCalledWith(13, 91);
		expect(fixture.latest).not.toHaveBeenCalled();
		expect(host.querySelector('[role="progressbar"]')).toBeNull();
		expect(host.textContent).toContain("资源");
	});
	it("polls the retry child instead of the failed parent", async () => {
		fixture.execution.mockResolvedValue({ ...row("running"), id: 92 });
		await render("failed");
		await act(async () => buttons("失败重试")[0].click());
		expect(fixture.retry).toHaveBeenCalledWith(13, 90, { mode: "FAILED_ONLY" });
		expect(fixture.execution).toHaveBeenCalledWith(13, 92);
		expect(fixture.latest).not.toHaveBeenCalled();
	});
	it("ignores an in-flight status response after the progress dialog closes", async () => {
		vi.useFakeTimers();
		let resolve!: (value: any) => void;
		fixture.execution.mockImplementation(
			() =>
				new Promise((done) => {
					resolve = done;
				}),
		);
		await render("success");
		await act(async () => buttons("执行任务")[0].click());
		await act(async () => buttons("最小化")[0].click());
		await act(async () => {
			resolve({ ...row("success"), id: 91 });
			await vi.advanceTimersByTimeAsync(6000);
		});
		expect(fixture.execution).toHaveBeenCalledTimes(1);
		expect(host.querySelector('[role="progressbar"]')).toBeNull();
		expect(host.textContent).not.toContain("执行成功");
	});
	it("does not accept a success response belonging to another execution", async () => {
		fixture.execution.mockResolvedValue({ ...row("success"), id: 999 });
		await render("success");
		await act(async () => buttons("执行任务")[0].click());
		expect(host.textContent).toContain("暂时无法读取本次执行状态");
		expect(host.querySelector('[role="progressbar"]')).toBeNull();
	});
	it("submits an owned execution only after confirmation and keeps pending distinct from stopped", async () => {
		await render();
		expect(buttons("取消运行")).toHaveLength(1);
		await act(async () => buttons("取消运行")[0].click());
		expect(fixture.cancel).not.toHaveBeenCalled();
		fixture.cancel.mockImplementation(async () => {
			const result = {
				...row("cancel_requested"),
				errorMessage: "CANCEL_WAITING_FOR_RUNTIME_STOP：等待所有写入进程停止。",
			};
			fixture.rows = [result];
			return result;
		});
		await act(async () => fixture.confirm.onOk());
		expect(fixture.cancel).toHaveBeenCalledWith(13, 90);
		expect(host.textContent).toContain("取消中");
		expect(host.textContent).toContain("等待所有写入进程停止");
		expect(host.textContent).not.toContain("CANCEL_WAITING");
		expect(buttons("整批重跑")).toHaveLength(0);
		expect(fixture.success).not.toHaveBeenCalled();
		expect(fixture.info).toHaveBeenCalledWith(expect.stringContaining("等待"));
	});
	it("announces completion only when the backend confirms cancelled", async () => {
		await render();
		fixture.cancel.mockImplementation(async () => {
			fixture.rows = [row("cancelled")];
			return fixture.rows[0];
		});
		await act(async () => buttons("取消运行")[0].click());
		await act(async () => fixture.confirm.onOk());
		expect(host.textContent).toContain("已取消");
		expect(buttons("取消运行")).toHaveLength(0);
		expect(buttons("整批重跑")).toHaveLength(1);
		expect(fixture.success).toHaveBeenCalledWith("本次运行已取消，写入已停止");
	});
	it("keeps a rejected command visible and does not misreport successful cancellation", async () => {
		await render();
		fixture.cancel.mockRejectedValue(new Error("没有取消权限"));
		await act(async () => buttons("取消运行")[0].click());
		await act(async () => {
			await expect(fixture.confirm.onOk()).rejects.toThrow("没有取消权限");
		});
		expect(host.textContent).toContain("运行中");
		expect(fixture.error).toHaveBeenCalledWith(expect.stringContaining("没有取消权限"));
		expect(fixture.success).not.toHaveBeenCalled();
	});
	it("lets an unconfirmed cancellation be requested again and prevents rerun", async () => {
		await render("cancel_requested");
		expect(buttons("重新请求取消")).toHaveLength(1);
		expect(buttons("整批重跑")).toHaveLength(0);
		expect(buttons("失败重试")).toHaveLength(0);
	});
	it("does not call a concurrent success a successful cancellation", async () => {
		await render();
		fixture.cancel.mockImplementation(async () => {
			fixture.rows = [row("success")];
			return fixture.rows[0];
		});
		await act(async () => buttons("取消运行")[0].click());
		await act(async () => fixture.confirm.onOk());
		expect(host.textContent).toContain("成功");
		expect(fixture.success).not.toHaveBeenCalled();
		expect(fixture.info).toHaveBeenCalledWith("运行状态已更新，请查看执行记录");
	});

	it("shows an unconfirmed target batch as a readable diagnostic without allowing rerun", async () => {
		fixture.rows = [
			{
				...row("running"),
				failureCategory: "COMMIT_UNCONFIRMED",
				errorMessage: "MODEL_REFRESH_COMMIT_UNCONFIRMED：本批次是否已生效尚未确认，请保留暂存记录。",
			},
		];
		await act(async () => {
			root.render(<ExecutionHistoryTable taskId={13} />);
		});
		expect(host.textContent).toContain("批次待核查");
		expect(host.textContent).toContain("本批次是否已生效尚未确认");
		expect(host.textContent).not.toContain("COMMIT_UNCONFIRMED");
		expect(buttons("整批重跑")).toHaveLength(0);
	});
	it.each([
		["RETRY_WAIT", "质量待重试"],
		["FAILED", "质量启动失败"],
		["EXHAUSTED", "质量重试已用尽"],
		["TRIGGERED", "质量已发起"],
		[undefined, "未配置"],
	])("keeps data success separate from quality workflow %s", async (status, label) => {
		fixture.rows = [
			{
				...row("success"),
				qualityPolicyRef: status ? "dataset:00000000-0000-0000-0000-000000000021" : undefined,
				qualityWorkflowStatus: status,
				qualityWorkflowAttemptCount: 1,
				qualityWorkflowError: status === "FAILED" ? "平台质量验证启动失败（Forbidden）" : undefined,
			},
		];
		await act(async () => root.render(<ExecutionHistoryTable taskId={13} />));
		expect(host.textContent).toContain("成功");
		expect(host.textContent).toContain(label);
		expect(host.textContent).not.toContain("质量通过");
		expect(buttons("后续处理")).toHaveLength(0);
	});

	it("shows a persisted history synchronization failure while retaining the owned execution", async () => {
		fixture.history.mockResolvedValue({
			status: "FAILED",
			checkedAt: "2026-11-16T00:00:00Z",
			message: "历史补齐暂不可用，当前显示已保存的运行记录。",
		});
		await render();
		expect(host.textContent).toContain("历史补齐暂不可用");
		expect(buttons("取消运行")).toHaveLength(1);
		expect(fixture.error).not.toHaveBeenCalled();
	});
	it("keeps loaded executions usable when the history-status request itself fails", async () => {
		fixture.history.mockRejectedValue(new Error("private-history-service-failure"));
		await render();
		expect(host.textContent).toContain("历史补齐状态暂时无法读取");
		expect(host.textContent).not.toContain("private-history-service-failure");
		expect(buttons("取消运行")).toHaveLength(1);
		expect(fixture.error).not.toHaveBeenCalled();
	});
	it("does not report a malformed execution page as an ordinary empty history", async () => {
		fixture.list.mockResolvedValueOnce({ content: null, totalElements: 0 });
		await render();
		expect(fixture.error).toHaveBeenCalledWith(expect.stringContaining("运行历史暂时无法读取"));
	});
});
