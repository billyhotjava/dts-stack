// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";

const apiMocks = vi.hoisted(() => ({
	listFillForms: vi.fn(),
	listFillTasks: vi.fn(),
	listFillSubmissions: vi.fn(),
	listMyFillTasks: vi.fn(),
	getFillSummary: vi.fn(),
	queryFillRecords: vi.fn(),
	exportFillRecords: vi.fn(),
	exportFillRecordsCsv: vi.fn(),
}));

vi.mock("@/api/fillingApi", async () => {
	const actual = await vi.importActual<typeof import("@/api/fillingApi")>("@/api/fillingApi");
	return {
		...actual,
		listFillForms: apiMocks.listFillForms,
		listFillTasks: apiMocks.listFillTasks,
		listFillSubmissions: apiMocks.listFillSubmissions,
		listMyFillTasks: apiMocks.listMyFillTasks,
		getFillSummary: apiMocks.getFillSummary,
		queryFillRecords: apiMocks.queryFillRecords,
		exportFillRecords: apiMocks.exportFillRecords,
		exportFillRecordsCsv: apiMocks.exportFillRecordsCsv,
	};
});

vi.mock("@/components/page-header", () => ({
	PageHeader: ({ title }: { title: string }) => (
		<header>
			<h1>{title}</h1>
		</header>
	),
}));

import DataFillingPage from "./DataFillingPage";

let host: HTMLDivElement;
let root: Root;

const flush = async () => {
	await act(async () => {
		await Promise.resolve();
		await new Promise((resolve) => setTimeout(resolve, 0));
	});
};

const setInputValue = async (input: HTMLInputElement | undefined, value: string) => {
	expect(input).toBeDefined();
	if (!input) return;
	await act(async () => {
		const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
		setter?.call(input, value);
		input.dispatchEvent(new Event("input", { bubbles: true }));
		input.dispatchEvent(new Event("change", { bubbles: true }));
	});
	await flush();
};

const findInputByPlaceholder = (placeholder: string) =>
	[...host.querySelectorAll<HTMLInputElement>("input")].find((el) => el.placeholder === placeholder);

const findButton = (label: string) =>
	[...host.querySelectorAll<HTMLButtonElement>("button")].find(
		(btn) => btn.textContent?.replace(/\s/g, "") === label,
	);

const findTab = (label: string) =>
	[...host.querySelectorAll<HTMLElement>('[role="tab"]')].find((el) => el.textContent?.includes(label));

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
	if (!URL.createObjectURL) {
		Object.defineProperty(URL, "createObjectURL", { writable: true, value: vi.fn(() => "blob:mock-url") });
	} else {
		vi.spyOn(URL, "createObjectURL").mockReturnValue("blob:mock-url");
	}
	if (!URL.revokeObjectURL) {
		Object.defineProperty(URL, "revokeObjectURL", { writable: true, value: vi.fn() });
	} else {
		vi.spyOn(URL, "revokeObjectURL").mockImplementation(() => {});
	}
});

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	vi.clearAllMocks();
	apiMocks.listFillForms.mockResolvedValue([
		{
			id: "form-1",
			code: "BUDGET_MONTHLY",
			name: "月度预算表",
			targetSchema: "ods",
			targetTable: "fill_budget_monthly",
			fieldsJson: JSON.stringify([
				{ name: "project_name", label: "项目名称", type: "STRING", required: true },
			]),
			status: "PUBLISHED",
		},
	]);
	apiMocks.listFillTasks.mockResolvedValue([]);
	apiMocks.listFillSubmissions.mockResolvedValue([]);
	apiMocks.listMyFillTasks.mockResolvedValue([]);
	apiMocks.getFillSummary.mockResolvedValue({
		totalTasks: 2,
		openTasks: 1,
		totalSubmissions: 1,
		draftCount: 0,
		submittedCount: 1,
		approvedCount: 0,
		rejectedCount: 0,
		approvedRows: 0,
		byDepartment: [{ deptCode: "D01", totalTasks: 1, submittedTasks: 1, approvedTasks: 0, completionRate: 0 }],
	});
	apiMocks.queryFillRecords.mockResolvedValue([
		{
			_submissionId: "sub-1",
			project_name: "预算项目A",
			_periodKey: "2026-12",
			_dept: "D01",
			_submitter: "alice",
			_status: "SUBMITTED",
			_submittedAt: "2026-12-06T10:00:00Z",
		},
	]);
	apiMocks.exportFillRecords.mockResolvedValue(new Blob(["xlsx"], { type: "application/octet-stream" }));
	apiMocks.exportFillRecordsCsv.mockResolvedValue(new Blob(["csv"], { type: "text/csv" }));

	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
});

afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});

describe("DataFillingPage Tab 4 汇总与导出 (T025)", () => {
	it("passes period, dept, and keyword to getFillSummary, queryFillRecords, exportFillRecords, and exportFillRecordsCsv, and resets filters", async () => {
		await act(async () => {
			root.render(<DataFillingPage />);
		});
		await flush();

		const summaryTab = findTab("汇总与导出");
		expect(summaryTab).toBeDefined();
		await act(async () => {
			summaryTab?.click();
		});
		await flush();

		expect(apiMocks.getFillSummary).toHaveBeenCalledWith({ formId: "form-1" });
		expect(apiMocks.queryFillRecords).toHaveBeenCalledWith({
			formId: "form-1",
			periodKey: undefined,
			dept: undefined,
			keyword: undefined,
			limit: 200,
		});
		expect(host.textContent).toContain("部门");
		expect(host.textContent).toContain("D01");

		const periodInput = findInputByPlaceholder("期次筛选（可选，如 2026-12）");
		const deptInput = findInputByPlaceholder("部门筛选（可选，如 D01）");
		const keywordInput = findInputByPlaceholder("关键字筛选（可选）");
		expect(periodInput).toBeDefined();
		expect(deptInput).toBeDefined();
		expect(keywordInput).toBeDefined();

		await setInputValue(periodInput, "2026-12");
		await setInputValue(deptInput, "D01");
		await setInputValue(keywordInput, "预算");

		apiMocks.getFillSummary.mockClear();
		apiMocks.queryFillRecords.mockClear();

		const queryBtn = findButton("查询汇总");
		expect(queryBtn).toBeDefined();
		await act(async () => {
			queryBtn?.click();
		});
		await flush();

		expect(apiMocks.getFillSummary).toHaveBeenCalledWith({
			formId: "form-1",
			period: "2026-12",
			dept: "D01",
			keyword: "预算",
		});
		expect(apiMocks.queryFillRecords).toHaveBeenCalledWith({
			formId: "form-1",
			periodKey: "2026-12",
			dept: "D01",
			keyword: "预算",
			limit: 200,
		});

		const exportXlsxBtn = findButton("导出Excel");
		expect(exportXlsxBtn).toBeDefined();
		await act(async () => {
			exportXlsxBtn?.click();
		});
		await flush();

		expect(apiMocks.exportFillRecords).toHaveBeenCalledWith("form-1", {
			periodKey: "2026-12",
			dept: "D01",
			keyword: "预算",
		});

		const exportCsvBtn = findButton("导出CSV");
		expect(exportCsvBtn).toBeDefined();
		await act(async () => {
			exportCsvBtn?.click();
		});
		await flush();

		expect(apiMocks.exportFillRecordsCsv).toHaveBeenCalledWith("form-1", {
			periodKey: "2026-12",
			dept: "D01",
			keyword: "预算",
		});

		apiMocks.getFillSummary.mockClear();
		apiMocks.queryFillRecords.mockClear();

		const resetBtn = findButton("重置");
		expect(resetBtn).toBeDefined();
		await act(async () => {
			resetBtn?.click();
		});
		await flush();

		expect(periodInput?.value).toBe("");
		expect(deptInput?.value).toBe("");
		expect(keywordInput?.value).toBe("");
		expect(apiMocks.getFillSummary).toHaveBeenCalledWith({
			formId: "form-1",
			period: undefined,
			dept: undefined,
			keyword: undefined,
		});
		expect(apiMocks.queryFillRecords).toHaveBeenCalledWith({
			formId: "form-1",
			periodKey: undefined,
			dept: undefined,
			keyword: undefined,
			limit: 200,
		});
	});
});
