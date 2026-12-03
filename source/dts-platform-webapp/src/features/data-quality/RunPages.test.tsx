// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { MemoryRouter, Route, Routes } from "react-router";
import { expect, it, vi } from "vitest";

const api = vi.hoisted(() => ({
	getQualityRun: vi.fn(),
	listFailingRows: vi.fn(),
	getIssueBySource: vi.fn(),
	updateIssue: vi.fn(),
}));
vi.mock("@/api/platformApi", () => api);
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ username: "assignee" }) }));
vi.mock("./useDefaultLakeDatasets", () => ({ useDefaultLakeDatasets: () => ({ datasets: [] }) }));
vi.mock("./useQualityAccess", () => ({ useQualityMaintainerAccess: () => false }));
vi.mock("./QualityCleansingModal", () => ({ QualityCleansingModal: () => null }));

import { RunDetailPage } from "./RunPages";

it("allows an assigned user to act on the issue without access to quality evidence", async () => {
	vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
	vi.stubGlobal("matchMedia", (query: string) => ({
		matches: false,
		media: query,
		addListener: () => {},
		removeListener: () => {},
	}));
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	api.getQualityRun.mockRejectedValue(new Error("无权查看运行详情"));
	api.getIssueBySource.mockResolvedValue({
		id: "issue-1",
		sourceType: "QUALITY_RUN",
		sourceId: "run-1",
		status: "OPEN",
		assignedTo: "assignee",
		title: "待处理的质量问题",
	});
	api.updateIssue.mockResolvedValue(undefined);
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
		expect(container.textContent).not.toContain("创建问题单");
		expect(api.listFailingRows).not.toHaveBeenCalled();
		const claim = Array.from(container.querySelectorAll("button")).find((button) =>
			button.textContent?.includes("立即认领并处置"),
		);
		expect(claim?.disabled).toBe(false);
		await act(async () => claim?.click());
		expect(api.updateIssue).toHaveBeenCalledWith(
			"issue-1",
			expect.objectContaining({ assignedTo: "assignee", status: "IN_PROGRESS" }),
		);
	} finally {
		act(() => root.unmount());
		container.remove();
		vi.unstubAllGlobals();
	}
});
