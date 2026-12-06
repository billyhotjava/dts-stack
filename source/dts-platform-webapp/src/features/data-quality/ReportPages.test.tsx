// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const state = vi.hoisted(() => ({
	api: {
		getQualityScore: vi.fn(),
		listQualityRules: vi.fn(),
		exportQualityReport: vi.fn(),
	},
}));

vi.mock("@/api/platformApi", () => state.api);
vi.mock("@/components/chart/chart", () => ({ Chart: () => <div data-testid="mock-chart" /> }));
vi.mock("./useDefaultLakeDatasets", () => ({
	useDefaultLakeDatasets: () => ({
		datasets: [{ id: "ds-1", name: "核心订单表" }],
		loading: false,
		message: "",
	}),
}));

import { ReportPage } from "./ReportPages";

beforeEach(() => {
	vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
	vi.stubGlobal("matchMedia", (query: string) => ({
		matches: false,
		media: query,
		addListener: () => {},
		removeListener: () => {},
	}));
});

afterEach(() => {
	vi.clearAllMocks();
	vi.unstubAllGlobals();
});

it("renders all dimension cards without 3-card truncation, displays rule latest run metrics, and exports via Blob", async () => {
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	state.api.getQualityScore.mockResolvedValue({
		overall: 92,
		overallDelta: 2,
		dimensions: [
			{ type: "COMPLETENESS", score: 95, delta: 1 },
			{ type: "CONSISTENCY", score: 90, delta: 0 },
			{ type: "ACCURACY", score: 88, delta: -1 },
			{ type: "VALIDITY", score: 94, delta: 3 },
			{ type: "STANDARD_DERIVED", score: 96, delta: 2 },
		],
		trend: [{ date: "2026-12-06", overall: 92 }],
		ruleLatestRuns: [
			{
				ruleId: "rule-1",
				latestRunId: "run-1",
				status: "FAILED",
				passRate: 99.9,
				failingRowCount: 100,
				rowsTotal: 100000,
				statisticsStatus: "EXACT",
				executionOutcome: "OK",
				finishedAt: "2026-12-06T08:00:00Z",
			},
		],
	});
	state.api.listQualityRules.mockResolvedValue([
		{
			id: "rule-1",
			datasetId: "ds-1",
			name: "标准校验：状态码",
			type: "STANDARD_DERIVED",
			severity: "HIGH",
			enabled: true,
			latestVersion: { version: 1, status: "PUBLISHED" },
		},
	]);
	state.api.exportQualityReport.mockResolvedValue(new Blob(["xlsx"], { type: "application/octet-stream" }));
	const createObjUrlSpy = vi.spyOn(URL, "createObjectURL").mockReturnValue("blob:mock-report");
	const revokeObjUrlSpy = vi.spyOn(URL, "revokeObjectURL").mockImplementation(() => {});
	const openSpy = vi.spyOn(window, "open").mockImplementation(() => null);

	try {
		await act(async () => {
			root.render(
				<MemoryRouter>
					<ReportPage />
				</MemoryRouter>,
			);
		});

		expect(container.textContent).toContain("完整性");
		expect(container.textContent).toContain("一致性");
		expect(container.textContent).toContain("准确性");
		expect(container.textContent).toContain("有效性");
		expect(container.textContent).toContain("标准校验");
		expect(container.textContent).toContain("99.90%");
		expect(container.textContent).toContain("100");

		const exportBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("导出 Excel"),
		);
		expect(exportBtn).toBeDefined();
		await act(async () => exportBtn?.click());
		expect(state.api.exportQualityReport).toHaveBeenCalledWith("ds-1", 30);
		expect(createObjUrlSpy).toHaveBeenCalled();
		expect(revokeObjUrlSpy).toHaveBeenCalledWith("blob:mock-report");
		expect(openSpy).not.toHaveBeenCalled();
	} finally {
		createObjUrlSpy.mockRestore();
		revokeObjUrlSpy.mockRestore();
		openSpy.mockRestore();
		act(() => root.unmount());
		container.remove();
	}
});

it("masks passRate and failingRowCount in rule latest runs when executionOutcome is FAILED", async () => {
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	state.api.getQualityScore.mockResolvedValue({
		overall: 0,
		overallDelta: null,
		dimensions: [],
		trend: [],
		ruleLatestRuns: [
			{
				ruleId: "rule-fail-exec",
				latestRunId: "run-fail-exec",
				status: "FAILED",
				passRate: 95,
				failingRowCount: 5,
				rowsTotal: 100,
				statisticsStatus: "EXACT",
				executionOutcome: "FAILED",
				finishedAt: "2026-12-06T08:00:00Z",
			},
		],
	});
	state.api.listQualityRules.mockResolvedValue([
		{
			id: "rule-fail-exec",
			datasetId: "ds-1",
			name: "SQL执行失败规则",
			type: "COMPLETENESS",
			severity: "HIGH",
			enabled: true,
			latestVersion: { version: 1, status: "PUBLISHED" },
		},
	]);
	try {
		await act(async () => {
			root.render(
				<MemoryRouter>
					<ReportPage />
				</MemoryRouter>,
			);
		});
		expect(container.textContent).toContain("SQL执行失败规则");
		expect(container.textContent).not.toContain("95.00%");
		const cells = Array.from(container.querySelectorAll("td")).map((td) => td.textContent?.trim());
		expect(cells).not.toContain("5");
	} finally {
		act(() => root.unmount());
		container.remove();
	}
});
