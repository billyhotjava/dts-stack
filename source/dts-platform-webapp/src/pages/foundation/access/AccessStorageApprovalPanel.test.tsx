// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	getTaskStorageApprovals: vi.fn(),
	submitTaskStorageApprovals: vi.fn(),
	decideStorageApproval: vi.fn(),
	toastSuccess: vi.fn(),
	toastError: vi.fn(),
}));

vi.mock("@/api/ingestionStorageApproval", () => ({
	getTaskStorageApprovals: mocks.getTaskStorageApprovals,
	submitTaskStorageApprovals: mocks.submitTaskStorageApprovals,
	decideStorageApproval: mocks.decideStorageApproval,
}));
vi.mock("sonner", () => ({
	toast: { success: mocks.toastSuccess, error: mocks.toastError },
}));

import { AccessStorageApprovalPanel } from "./AccessStorageApprovalPanel";

let container: HTMLDivElement;
let root: Root;

beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: (query: string) => ({
			matches: false,
			media: query,
			onchange: null,
			addListener: () => {},
			removeListener: () => {},
			addEventListener: () => {},
			removeEventListener: () => {},
			dispatchEvent: () => false,
		}),
	});
});

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.clearAllMocks();
});

describe("AccessStorageApprovalPanel", () => {
	it("shows strict blocking alert, per-table status, approver actions, and execution linkage", async () => {
		const onSummaryChange = vi.fn();
		const initialSummary = {
			taskId: 88,
			taskName: "核心订单接入",
			ownerDept: "D01",
			strictMode: true,
			allApproved: false,
			totalTables: 2,
			approvedCount: 1,
			pendingCount: 1,
			rejectedCount: 0,
			unsubmittedCount: 0,
			staleCount: 0,
			blockingReason: "以下目标表尚未完成有效入湖存储审批，禁止建表或写入：ods.ods_customers（审批中）",
			tables: [
				{
					requestId: "req-1",
					sourceTable: "erp.orders",
					targetSchema: "ods",
					targetTable: "ods_orders",
					targetTableKey: "ods.ods_orders",
					writeMode: "INCREMENTAL",
					status: "APPROVED",
					approved: true,
					canApprove: false,
					requester: "alice",
					approver: "steward",
					lastExecutionId: "exec-9001",
					lastExecutedAt: "2026-12-05T07:00:00Z",
				},
				{
					requestId: "req-2",
					sourceTable: "erp.customers",
					targetSchema: "ods",
					targetTable: "ods_customers",
					targetTableKey: "ods.ods_customers",
					writeMode: "INCREMENTAL",
					status: "PENDING",
					approved: false,
					canApprove: true,
					requester: "alice",
					reason: "首期入湖",
				},
			],
		};
		mocks.getTaskStorageApprovals.mockResolvedValue(initialSummary);

		await act(async () => {
			root.render(<AccessStorageApprovalPanel taskId={88} onSummaryChange={onSummaryChange} />);
		});
		await act(async () => Promise.resolve());

		expect(onSummaryChange).toHaveBeenCalledWith(initialSummary);
		expect(container.querySelector('[data-testid="platform-access-storage-approval-blocking-alert"]')?.textContent).toContain(
			"ods.ods_customers",
		);
		expect(container.textContent).toContain("exec-9001");
		expect(container.textContent).toContain("已获批 1/2");
		const approveBtn = [...container.querySelectorAll("button")].find(
			(btn) => btn.textContent?.replace(/\s/g, "") === "批准",
		);
		expect(approveBtn).toBeTruthy();
	});

	it("submits unsubmitted tables for approval through the batch submit modal", async () => {
		const unsubmitted = {
			taskId: 90,
			strictMode: true,
			allApproved: false,
			totalTables: 1,
			approvedCount: 0,
			pendingCount: 0,
			rejectedCount: 0,
			unsubmittedCount: 1,
			staleCount: 0,
			blockingReason: "ods.ods_sales（未提交审批）",
			tables: [
				{
					requestId: null,
					sourceTable: "erp.sales",
					targetSchema: "ods",
					targetTable: "ods_sales",
					targetTableKey: "ods.ods_sales",
					writeMode: "APPEND",
					status: "UNSUBMITTED",
					approved: false,
					canApprove: false,
				},
			],
		};
		const submitted = {
			...unsubmitted,
			pendingCount: 1,
			unsubmittedCount: 0,
			tables: [{ ...unsubmitted.tables[0], requestId: "req-90", status: "PENDING" }],
		};
		mocks.getTaskStorageApprovals.mockResolvedValueOnce(unsubmitted);
		mocks.submitTaskStorageApprovals.mockResolvedValueOnce(submitted);

		await act(async () => {
			root.render(<AccessStorageApprovalPanel taskId={90} />);
		});
		await act(async () => Promise.resolve());

		const batchBtn = container.querySelector(
			'[data-testid="platform-access-storage-approval-submit-all"]',
		) as HTMLButtonElement;
		expect(batchBtn).toBeTruthy();
		await act(async () => batchBtn.click());

		const confirmBtn = [...document.querySelectorAll("button")].find(
			(btn) => btn.textContent?.replace(/\s/g, "") === "确认提交",
		) as HTMLButtonElement;
		expect(confirmBtn).toBeTruthy();
		await act(async () => confirmBtn.click());
		await act(async () => Promise.resolve());

		expect(mocks.submitTaskStorageApprovals).toHaveBeenCalledWith(90, {
			targetTables: ["ods.ods_sales"],
			reason: undefined,
		});
		expect(mocks.toastSuccess).toHaveBeenCalledWith("入湖存储审批申请已提交");
	});
});
