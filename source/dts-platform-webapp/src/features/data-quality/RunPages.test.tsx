// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const state = vi.hoisted(() => ({
	canManage: false,
	cleansingModalProps: [] as Array<Record<string, unknown>>,
	api: {
		getQualityRun: vi.fn(),
		listQualityRuns: vi.fn(),
		listQualityWorkflows: vi.fn(),
		listQualityRules: vi.fn(),
		listCleansingFunctions: vi.fn(),
		listIssues: vi.fn(),
		listFailingRows: vi.fn(),
		getIssueBySource: vi.fn(),
		updateIssue: vi.fn(),
		closeIssue: vi.fn(),
		appendIssueAction: vi.fn(),
		createIssue: vi.fn(),
		triggerQualityWorkflow: vi.fn(),
		cancelQualityWorkflow: vi.fn(),
		retryQualityWorkflow: vi.fn(),
		getQualityWorkflow: vi.fn(),
	},
}));

vi.mock("@/api/platformApi", () => state.api);
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ username: "assignee" }) }));
vi.mock("./useDefaultLakeDatasets", () => ({ useDefaultLakeDatasets: () => ({ datasets: [] }) }));
vi.mock("./useQualityAccess", () => ({ useQualityMaintainerAccess: () => state.canManage }));
vi.mock("./QualityCleansingModal", () => ({
	QualityCleansingModal: (props: Record<string, unknown>) => {
		state.cleansingModalProps.push(props);
		return null;
	},
}));

import { RunDetailPage, RunListPage } from "./RunPages";

beforeEach(() => {
	state.canManage = false;
	state.cleansingModalProps.length = 0;
	vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
	vi.stubGlobal("matchMedia", (query: string) => ({
		matches: false,
		media: query,
		addListener: () => {},
		removeListener: () => {},
	}));
	state.api.listQualityRules.mockResolvedValue([]);
	state.api.listCleansingFunctions.mockResolvedValue([]);
	state.api.listQualityRuns.mockResolvedValue([]);
	state.api.listQualityWorkflows.mockResolvedValue([]);
	state.api.listIssues.mockResolvedValue([]);
});

afterEach(() => {
	vi.clearAllMocks();
	vi.unstubAllGlobals();
});

it("allows an assigned user to act on the issue without access to quality evidence and renders safe runSummary", async () => {
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	state.api.getQualityRun.mockRejectedValue(new Error("无权查看运行详情"));
	state.api.getIssueBySource.mockResolvedValue({
		id: "issue-1",
		sourceType: "QUALITY_RUN",
		sourceId: "run-1",
		status: "OPEN",
		assignedTo: "assignee",
		title: "待处理的质量问题",
		runSummary: {
			runId: "run-1",
			ruleName: "订单号非空规则",
			datasetName: "核心订单表",
			status: "FAILED",
			rowsTotal: 1000,
			failingRowCount: 1,
			passRate: 99.9,
			statisticsStatus: "EXACT",
			executionOutcome: "OK",
		},
	});
	state.api.updateIssue.mockResolvedValue(undefined);
	try {
		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/governance/rules/runs/run-1"]}>
					<Routes>
						<Route path="/governance/rules/runs/:runId" element={<RunDetailPage />} />
					</Routes>
				</MemoryRouter>,
			);
		});
		expect(container.textContent).toContain("待处理的质量问题");
		expect(container.textContent).toContain("受限运行摘要（来自问题工单）");
		expect(container.textContent).toContain("订单号非空规则");
		expect(container.textContent).toContain("99.90%");
		expect(container.textContent).not.toContain("创建问题单");
		expect(state.api.listFailingRows).not.toHaveBeenCalled();
		const claim = Array.from(container.querySelectorAll("button")).find((button) =>
			button.textContent?.includes("立即认领并处置"),
		);
		expect(claim?.disabled).toBe(false);
		await act(async () => claim?.click());
		expect(state.api.updateIssue).toHaveBeenCalledWith(
			"issue-1",
			expect.objectContaining({ assignedTo: "assignee", status: "IN_PROGRESS" }),
		);
	} finally {
		act(() => root.unmount());
		container.remove();
	}
});

it("defaults RunListPage to 我的问题工单 for non-maintainer without calling listQualityRuns", async () => {
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	state.api.listIssues.mockResolvedValue([
		{
			id: "issue-2",
			sourceType: "QUALITY_RUN",
			sourceId: "run-2",
			status: "OPEN",
			priority: "HIGH",
			severity: "HIGH",
			assignedTo: "assignee",
			title: "客户手机号缺失工单",
			runSummary: { ruleName: "手机号非空", datasetName: "客户主表" },
		},
	]);
	try {
		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/governance/rules/runs"]}>
					<Routes>
						<Route path="/governance/rules/runs" element={<RunListPage />} />
					</Routes>
				</MemoryRouter>,
			);
		});
		expect(state.api.listQualityRuns).not.toHaveBeenCalled();
		expect(state.api.listIssues).toHaveBeenCalledWith(expect.objectContaining({ assignedTo: "me", limit: 100 }));
		expect(container.textContent).toContain("我的问题工单（1）");
		expect(container.textContent).toContain("客户手机号缺失工单");
	} finally {
		act(() => root.unmount());
		container.remove();
	}
});

it("loads failing rows with server-side pagination and distinguishes sampled total from total violations", async () => {
	state.canManage = true;
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	state.api.getQualityRun.mockResolvedValue({
		id: "run-10",
		datasetId: "ds-1",
		ruleId: "rule-1",
		status: "FAILED",
		rowsTotal: 5000,
		failingRowCount: 1500,
		errorCategory: "QUALITY_VIOLATION",
	});
	state.api.getIssueBySource.mockResolvedValue(undefined);
	state.api.listFailingRows.mockImplementation(async (_id: string, params: { page: number; size: number }) => ({
		content: [
			{
				id: `row-${params.page}`,
				rowId: `${params.page * 20 + 1}`,
				columnName: "order_no",
				actualValue: "",
				failReason: "为空",
			},
		],
		totalElements: 1000,
		totalPages: 50,
		number: params.page,
		size: params.size,
	}));

	try {
		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/governance/rules/runs/run-10"]}>
					<Routes>
						<Route path="/governance/rules/runs/:runId" element={<RunDetailPage />} />
					</Routes>
				</MemoryRouter>,
			);
		});
		expect(state.api.listFailingRows).toHaveBeenCalledWith("run-10", { page: 0, size: 20 });
		expect(container.textContent).toContain("失败样本（已采样 1,000 条，总违规 1,500 行）");

		const page2 = container.querySelector('li.ant-pagination-item-2') as HTMLElement | null;
		expect(page2).not.toBeNull();
		await act(async () => {
			page2?.click();
		});
		expect(state.api.listFailingRows).toHaveBeenCalledWith("run-10", { page: 1, size: 20 });
	} finally {
		act(() => root.unmount());
		container.remove();
	}
});

it("does not link non-QUALITY_RUN issue rows to run-detail in issueColumns", async () => {
	state.canManage = false;
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	state.api.listIssues.mockResolvedValue([
		{
			id: "issue-non-run",
			sourceType: "COMPLIANCE",
			sourceId: "batch-99",
			status: "OPEN",
			priority: "MEDIUM",
			severity: "MEDIUM",
			assignedTo: "assignee",
			title: "合规检查待整改工单",
		},
	]);
	try {
		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/governance/rules/runs?tab=issues"]}>
					<Routes>
						<Route path="/governance/rules/runs" element={<RunListPage />} />
					</Routes>
				</MemoryRouter>,
			);
		});
		expect(container.textContent).toContain("合规检查待整改工单");
		const buttons = Array.from(container.querySelectorAll("button")).map((btn) => btn.textContent || "");
		expect(buttons.some((label) => label.includes("合规检查待整改工单"))).toBe(false);
		expect(buttons.some((label) => label.includes("查看与处置"))).toBe(false);
	} finally {
		act(() => root.unmount());
		container.remove();
	}
});

it("passes canManage and ruleDefinition to QualityCleansingModal in both RunListPage and RunDetailPage", async () => {
	state.canManage = true;
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	const ruleDef = '{"templateCode":"NOT_NULL","column":"vendor_name"}';
	state.api.listQualityRules.mockResolvedValue([
		{
			id: "rule-1",
			name: "供应商非空",
			bindings: [{ datasetId: "ds-1", fieldRefs: ["vendor_name"] }],
			latestVersion: { id: "v1", version: 1, status: "PUBLISHED", definition: ruleDef },
		},
	]);
	state.api.listQualityRuns.mockResolvedValue([
		{ id: "run-99", ruleId: "rule-1", datasetId: "ds-1", status: "FAILED", startedAt: "2026-12-06T00:00:00Z" },
	]);
	state.api.getQualityRun.mockResolvedValue({
		id: "run-99",
		ruleId: "rule-1",
		datasetId: "ds-1",
		status: "FAILED",
		rowsTotal: 10,
		failingRowCount: 2,
	});
	state.api.getIssueBySource.mockResolvedValue(undefined);
	state.api.listFailingRows.mockResolvedValue({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 });

	try {
		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/governance/rules/runs?tab=cleansing"]}>
					<Routes>
						<Route path="/governance/rules/runs" element={<RunListPage />} />
					</Routes>
				</MemoryRouter>,
			);
		});
		const listProps = state.cleansingModalProps.at(-1);
		expect(listProps).toMatchObject({
			runId: "run-99",
			canManage: true,
			suggestedColumns: ["vendor_name"],
			ruleDefinition: ruleDef,
		});

		state.cleansingModalProps.length = 0;
		await act(async () => {
			root.render(
				<MemoryRouter key="detail" initialEntries={["/governance/rules/runs/run-99"]}>
					<Routes>
						<Route path="/governance/rules/runs/:runId" element={<RunDetailPage />} />
					</Routes>
				</MemoryRouter>,
			);
		});
		await act(async () => Promise.resolve());
		const detailProps = state.cleansingModalProps.at(-1);
		expect(detailProps).toMatchObject({
			runId: "run-99",
			canManage: true,
			suggestedColumns: ["vendor_name"],
			ruleDefinition: ruleDef,
		});
	} finally {
		act(() => root.unmount());
		container.remove();
	}
});
