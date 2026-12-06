// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const state = vi.hoisted(() => ({
	canManage: false,
	api: {
		getIssueBySource: vi.fn(),
		createIssue: vi.fn(),
		updateIssue: vi.fn(),
		closeIssue: vi.fn(),
		appendIssueAction: vi.fn(),
		triggerQualityWorkflow: vi.fn(),
	},
	searchUsers: vi.fn(),
}));

vi.mock("@/api/platformApi", () => state.api);
vi.mock("@/api/services/userDirectoryService", () => ({ searchUsers: state.searchUsers }));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ username: "alice" }) }));
vi.mock("./useQualityAccess", () => ({ useQualityMaintainerAccess: () => state.canManage }));

import { RunIssueDisposition } from "./RunIssueDisposition";

beforeEach(() => {
	state.canManage = false;
	vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
	vi.stubGlobal("matchMedia", (query: string) => ({
		matches: false,
		media: query,
		addListener: () => {},
		removeListener: () => {},
	}));
	state.searchUsers.mockResolvedValue([{ id: "1", username: "bob", displayName: "李四" }]);
});

afterEach(() => {
	vi.clearAllMocks();
	vi.unstubAllGlobals();
});

it("hides close button from non-maintainer in RESOLVED state and shows retest pending hint", async () => {
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	state.api.getIssueBySource.mockResolvedValue({
		id: "issue-1",
		sourceType: "QUALITY_RUN",
		sourceId: "run-1",
		status: "RESOLVED",
		assignedTo: "alice",
		title: "已提交结论问题单",
		resolution: "已修复",
	});
	try {
		await act(async () => {
			root.render(<RunIssueDisposition runId="run-1" datasetId="ds-1" ruleId="rule-1" />);
		});
		expect(container.textContent).toContain("已提交处理结论，待治理维护者复检通过后关闭");
		const closeBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("关闭问题"),
		);
		expect(closeBtn).toBeUndefined();
	} finally {
		act(() => root.unmount());
		container.remove();
	}
});

it("allows maintainer to close RESOLVED issue and trigger quality retest", async () => {
	state.canManage = true;
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	const onRetestTriggered = vi.fn();
	state.api.getIssueBySource.mockResolvedValue({
		id: "issue-1",
		sourceType: "QUALITY_RUN",
		sourceId: "run-1",
		datasetId: "ds-1",
		status: "RESOLVED",
		assignedTo: "alice",
		title: "待复检关闭问题单",
		resolution: "已修复",
	});
	state.api.triggerQualityWorkflow.mockResolvedValue({ id: "wf-99" });
	try {
		await act(async () => {
			root.render(
				<RunIssueDisposition
					runId="run-1"
					datasetId="ds-1"
					ruleId="rule-1"
					bindingId="bind-1"
					onRetestTriggered={onRetestTriggered}
				/>,
			);
		});
		const assignBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("指派/改派"),
		);
		const closeBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("关闭问题"),
		);
		const retestBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("触发复检"),
		);
		expect(assignBtn).toBeDefined();
		expect(closeBtn).toBeDefined();
		expect(retestBtn).toBeDefined();

		await act(async () => retestBtn?.click());
		expect(state.api.triggerQualityWorkflow).toHaveBeenCalledWith(
			{ ruleId: "rule-1", datasetId: "ds-1", bindingId: "bind-1" },
			expect.stringMatching(/^quality-workflow:retest:issue-1:/),
		);
		expect(onRetestTriggered).toHaveBeenCalledWith("wf-99");
	} finally {
		act(() => root.unmount());
		container.remove();
	}
});

it("enables self-claim button for dataset owner (!canManage) when issue owner and assignedTo are blank", async () => {
	state.canManage = false;
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	state.api.getIssueBySource.mockResolvedValue({
		id: "issue-claim-1",
		sourceType: "QUALITY_RUN",
		sourceId: "run-1",
		datasetId: "ds-1",
		status: "OPEN",
		title: "未指派的数据集责任人问题单",
		datasetOwner: "alice",
		canClaim: true,
	});
	state.api.updateIssue.mockResolvedValue(undefined);
	try {
		await act(async () => {
			root.render(<RunIssueDisposition runId="run-1" datasetId="ds-1" ruleId="rule-1" />);
		});
		const claimBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("立即认领并处置"),
		);
		expect(claimBtn).toBeDefined();
		expect(claimBtn?.disabled).toBe(false);
		await act(async () => claimBtn?.click());
		expect(state.api.updateIssue).toHaveBeenCalledWith(
			"issue-claim-1",
			expect.objectContaining({ assignedTo: "alice", status: "IN_PROGRESS" }),
		);
	} finally {
		act(() => root.unmount());
		container.remove();
	}
});

it("enables self-claim via datasetOwner fallback only when unassigned", async () => {
	state.canManage = false;
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	state.api.getIssueBySource.mockResolvedValue({
		id: "issue-claim-2",
		sourceType: "QUALITY_RUN",
		sourceId: "run-1",
		datasetId: "ds-1",
		status: "OPEN",
		title: "仅含 datasetOwner 的未指派问题单",
		datasetOwner: "alice",
	});
	try {
		await act(async () => {
			root.render(<RunIssueDisposition runId="run-1" datasetId="ds-1" ruleId="rule-1" />);
		});
		const claimBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("立即认领并处置"),
		);
		expect(claimBtn?.disabled).toBe(false);
	} finally {
		act(() => root.unmount());
		container.remove();
	}
});

it("keeps self-claim disabled when ticket is already assigned to another user", async () => {
	state.canManage = false;
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	state.api.getIssueBySource.mockResolvedValue({
		id: "issue-claim-3",
		sourceType: "QUALITY_RUN",
		sourceId: "run-1",
		datasetId: "ds-1",
		status: "OPEN",
		assignedTo: "bob",
		title: "已指派给他人",
		datasetOwner: "alice",
		canClaim: false,
	});
	try {
		await act(async () => {
			root.render(<RunIssueDisposition runId="run-1" datasetId="ds-1" ruleId="rule-1" />);
		});
		const claimBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("立即认领并处置"),
		);
		expect(claimBtn?.disabled).toBe(true);
	} finally {
		act(() => root.unmount());
		container.remove();
	}
});
