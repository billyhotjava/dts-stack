// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ReverseModelingPage } from "./ReverseModelingPage";

const contexts = vi.hoisted(() => ({ list: vi.fn() }));
vi.mock("@/api/modelSpecImportApi", () => ({
	listMyModelSpecImportPreviewJobs: vi.fn().mockResolvedValue([]),
	listMyModelSpecImportInspectionJobs: vi.fn().mockResolvedValue([]),
	getModelSpecImportKeyMappings: vi.fn().mockResolvedValue([]),
	isApplyOutcomeUnknown: () => false,
}));
vi.mock("@/api/services/modelingImportContextService", () => ({
	listModelingImportContexts: contexts.list,
	loadModelingImportContext: vi
		.fn()
		.mockResolvedValue({ domains: [], sources: [], businessProcesses: [], dataMarts: [], subjectDomains: [] }),
}));
vi.mock("./useDataModelingMenuGrant", () => ({ useDataModelingMenuGrant: () => true }));
vi.mock("./ReverseImportOfflineKit", () => ({ ReverseImportOfflineKit: () => null }));
vi.mock("./ReverseModelingInspectionSteps", () => ({
	ConfirmStep: () => null,
	StrategyStep: ({ onArchive }: { onArchive: (file: File) => void }) => (
		<button type="button" onClick={() => onArchive(new File(["zip"], "eqp.zip"))}>
			选择 ZIP
		</button>
	),
	previewReadinessIssues: () => [],
	applyModelSecurityLevel: (value: unknown) => value,
	modelSecurityLevel: () => "",
}));
vi.mock("./ReverseModelingPlanInitializer", () => ({
	EMPTY_PLAN_CONTEXT: { domains: [], sources: [], businessProcesses: [], dataMarts: [], subjectDomains: [] },
	ReverseModelingPlanInitializer: ({ onInitialized }: { onInitialized: (planId: string) => Promise<void> }) => (
		<button type="button" onClick={() => void onInitialized("plan-public")}>
			创建部门公共层
		</button>
	),
}));

let host: HTMLDivElement;
let root: Root;
const button = (label: string) =>
	Array.from(host.querySelectorAll("button")).find((item) => item.textContent?.trim() === label) as
		| HTMLButtonElement
		| undefined;
const click = async (label: string) => {
	const target = button(label);
	expect(target, `button ${label}`).toBeDefined();
	await act(async () => target?.click());
};

beforeEach(async () => {
	vi.clearAllMocks();
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	contexts.list.mockResolvedValueOnce([]).mockResolvedValue([{ id: "plan-public", name: "部门公共层" }]);
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
	await act(async () => {
		root.render(
			<MemoryRouter initialEntries={["/reverse"]}>
				<ReverseModelingPage route={{ workspace: "dimensions", view: "reverse", title: "逆向建模", description: "" }} />
			</MemoryRouter>,
		);
	});
});

afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});

describe("reverse import in an environment without any warehouse plan", () => {
	it("offers the department public layer on the first step so inspection can start", async () => {
		await click("快速开始");
		await click("选择 ZIP");
		expect(button("开始识别")?.disabled).toBe(true);

		await click("创建部门公共层");

		expect(contexts.list).toHaveBeenCalledTimes(2);
		expect(button("创建部门公共层")).toBeUndefined();
		expect(button("开始识别")?.disabled).toBe(false);
	});
});
