// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ReverseModelingPage } from "./ReverseModelingPage";

const api = vi.hoisted(() => ({
	getRun: vi.fn(),
	submit: vi.fn(),
	getJob: vi.fn(),
	apply: vi.fn(),
	loadContext: vi.fn(),
}));
vi.mock("@/api/modelSpecImportApi", () => ({
	getModelSpecImportPreviewRun: api.getRun,
	submitModelSpecImportPreviewJob: api.submit,
	submitModelSpecImportRepreviewJob: api.submit,
	getModelSpecImportPreviewJob: api.getJob,
	applyModelSpecImport: api.apply,
	getModelSpecImportApplyResult: vi.fn().mockRejectedValue({ response: { status: 404 } }),
	listMyModelSpecImportPreviewJobs: vi.fn().mockResolvedValue([]),
	getModelSpecImportKeyMappings: vi.fn().mockResolvedValue([]),
	previewPackageReference: vi.fn(),
	inspectDbtModelArchive: vi.fn(),
	isApplyOutcomeUnknown: () => false,
	forwardUndoModelSpecImport: vi.fn(),
	retryModelSpecImport: vi.fn(),
	cancelModelSpecImportApply: vi.fn(),
	cancelModelSpecImportPreviewJob: vi.fn(),
	previewModelSpecImport: vi.fn(),
}));
vi.mock("@/api/services/modelingImportContextService", () => ({
	listModelingImportContexts: vi.fn().mockResolvedValue([{ id: "plan", name: "测试规划" }]),
	loadModelingImportContext: api.loadContext,
}));
vi.mock("./useReverseImportDepartment", () => ({ useReverseImportDepartment: () => ({
	code: "A", plans: [{ id: "plan", name: "规划部" }], loading: false, ready: true,
}) }));
vi.mock("./useDataModelingMenuGrant", () => ({ useDataModelingMenuGrant: () => true }));
vi.mock("./ReverseModelingInspectionSteps", () => ({
	ConfirmStep: () => null,
	StrategyStep: () => null,
	previewReadinessIssues: () => [],
	applyModelSecurityLevel: (value: unknown) => value,
	modelSecurityLevel: () => "",
}));
vi.mock("@/components/table", () => ({
	CompactTable: ({
		columns,
		dataSource,
	}: {
		columns: Array<{ key: string; render?: (value: unknown, row: unknown, index: number) => ReactNode }>;
		dataSource: Array<{ key: string }>;
	}) => (
		<div>
			{dataSource.map((row, index) => (
				<div key={row.key}>
					{columns.map((column) => (
						<span key={column.key}>{column.render?.(undefined, row, index)}</span>
					))}
				</div>
			))}
		</div>
	),
}));

const preview = (runId = "restored", resolution = "KEEP_CURRENT") => ({
	runId,
	planId: "plan",
	previewHash: "hash",
	status: "PREVIEWED",
	expiresAt: "2099-01-01T00:00:00Z",
	summary: { total: 1, ready: 1, blocked: 0, create: 0, update: 1, skip: 0, conflict: 0 },
	items: [
		{
			dbtUniqueId: "model.pm.fact_budget",
			action: "UPDATE",
			conversionMode: "DBT_BACKED",
			issues: [],
			proposedModelSpec: { name: "fact_budget", domainId: "domain-pm", modelType: "FACT", layer: "DWD", fields: [] },
			changeSummary: {
				attributes: [],
				fieldsAdded: [],
				fieldsRemoved: [],
				fieldTypesChanged: [],
				fieldsOtherwiseChanged: [],
				implementationChanged: false,
				governanceConflicts: [{ path: "businessName", current: "平台名称", incoming: "包内名称", resolution }],
			},
		},
	],
});
let host: HTMLDivElement;
let root: Root;
const button = (label: string) => {
	const found = Array.from(host.querySelectorAll("button")).find((item) => item.textContent?.trim() === label);
	expect(found, `button ${label}`).toBeDefined();
	return found as HTMLButtonElement;
};

beforeEach(async () => {
	vi.clearAllMocks();
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	window.matchMedia = vi.fn().mockImplementation((query: string) => ({
		matches: false,
		media: query,
		onchange: null,
		addListener: vi.fn(),
		removeListener: vi.fn(),
		addEventListener: vi.fn(),
		removeEventListener: vi.fn(),
		dispatchEvent: vi.fn(),
	}));
	api.getRun.mockImplementation(async (id: string) => (id === "restored" ? preview() : preview(id, "ACCEPT_INCOMING")));
	api.submit.mockResolvedValue({ jobId: "job", status: "SUCCEEDED", runId: "repreviewed", done: 1, total: 1 });
	api.getJob.mockResolvedValue({ jobId: "job", status: "SUCCEEDED", runId: "repreviewed", done: 1, total: 1 });
	api.loadContext.mockResolvedValue({
		domains: [{ domainId: "domain-pm", confirmationStatus: "CONFIRMED", resolutionStatus: "AVAILABLE", name: "项目管理域", code: "PM" }],
		sources: [],
		businessProcesses: [],
		dataMarts: [],
		subjectDomains: [],
	});
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
	await act(async () => {
		root.render(
			<MemoryRouter initialEntries={["/reverse?importRunId=restored"]}>
				<ReverseModelingPage route={{ workspace: "dimensions", view: "reverse", title: "逆向建模", description: "" }} />
			</MemoryRouter>,
		);
	});
});

afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});

async function changeChoice() {
	const select = host.querySelector<HTMLSelectElement>('select[aria-label="model.pm.fact_budget 业务名称"]');
	expect(select).not.toBeNull();
	await act(async () => {
		if (!select) throw new Error("Governance choice missing");
		select.value = "ACCEPT_INCOMING";
		select.dispatchEvent(new Event("change", { bubbles: true }));
	});
}

describe("restored preview field decisions (S106 R09)", () => {
	it("prevents applying decisions that have not been repreviewed", async () => {
		await changeChoice();
		expect(button("生成模型").disabled).toBe(true);
		await act(async () => button("生成模型").click());
		expect(api.apply).not.toHaveBeenCalled();
	});

	it("repreviews a restored run without re-uploading the archive", async () => {
		await changeChoice();
		await act(async () => button("按所选重新预览").click());
		expect(api.submit).toHaveBeenCalledTimes(1);
		expect(api.submit).toHaveBeenCalledWith({
			repreviewRunId: "restored",
			fieldResolutions: [{ dbtUniqueId: "model.pm.fact_budget", path: "businessName", resolution: "ACCEPT_INCOMING" }],
		});
		expect(button("生成模型").disabled).toBe(false);
	});

	it("loads platform data domains for a restored preview run so domain labels appear in step 3", async () => {
		expect(api.loadContext).toHaveBeenCalledWith("plan");
		const filter = host.querySelector<HTMLSelectElement>('select[aria-label="按数据域筛选预览"]');
		expect(filter).not.toBeNull();
		expect(Array.from(filter?.options || []).map((option) => option.textContent)).toContain("项目管理域");
	});
});
