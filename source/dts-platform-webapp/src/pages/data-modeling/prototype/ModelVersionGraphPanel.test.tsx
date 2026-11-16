// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const api = vi.hoisted(() => ({ options: vi.fn(), graph: vi.fn(), nodes: vi.fn(), navigate: vi.fn() }));
vi.mock("@/api/modelVersionGraphApi", () => ({
	getModelVersionGraphOptions: api.options,
	getModelVersionGraph: api.graph,
}));
vi.mock("react-router", () => ({ useNavigate: () => api.navigate }));
vi.mock("@/components/lineage", () => ({
	LineageGraph: ({ nodes }: { nodes: unknown[] }) => {
		api.nodes(nodes);
		return <div data-testid="version-graph" />;
	},
}));
vi.mock("@/components/table", () => ({
	CompactTable: ({ dataSource }: { dataSource: unknown[] }) => <div>{JSON.stringify(dataSource)}</div>,
}));
import { ModelVersionGraphPanel } from "./ModelVersionGraphPanel";

let root: Root;
let container: HTMLDivElement;
const binding = {
	id: "job-1",
	version: 7,
	jobRevision: 4,
	environment: "prod",
	targetKey: "warehouse",
	status: "ACTIVE",
	desiredChecksum: "a",
	deployedChecksum: "a",
};
const graph = (verified: boolean) => ({
	scope: "RUN",
	planId: "plan-1",
	binding,
	runGroupId: "run-2",
	deploymentMatchesDesired: true,
	selectedBindingVersion: 3,
	environment: "test",
	executionTargetKey: "historical-target",
	runMode: "TRIAL",
	outputRange: null,
	runPlanChecksum: "a".repeat(64),
	observedAt: "2026-11-17T00:00:00Z",
	incompleteReferences: false,
	columnLineageStatus: "UNCONFIRMED",
	stepObservationStatus: "NOT_COLLECTED",
	edges: [],
	nodes: [
		{
			id: "model-r2",
			modelSpecId: "model-1",
			modelRevision: 2,
			modelChecksum: "a".repeat(64),
			name: "付款明细",
			layer: "DWD",
			implementationRevision: 4,
			implementationChecksum: "b".repeat(64),
			dbtUniqueId: "model.dts.payments",
			targetIdentifier: "payments",
			status: "SUCCEEDED",
			referenceStatus: "KNOWN",
			invocationId: "invocation-2",
			bundleChecksum: "c".repeat(64),
			artifactMetadataVerified: verified,
			observedAt: "2026-11-17T00:00:00Z",
		},
	],
});
beforeEach(() => {
	vi.resetAllMocks();
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	api.options.mockResolvedValue({
		bindings: [binding],
		moreBindings: false,
		recentRuns: [{ id: "run-2", bindingVersion: 3, status: "COMPLETED", observedAt: "2026-11-17T00:00:00Z" }],
	});
	api.graph.mockResolvedValue(graph(false));
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});
async function mount() {
	await act(async () => root.render(<ModelVersionGraphPanel planId="plan-1" />));
	await act(async () => {
		const details = container.querySelector("details") as HTMLDetailsElement;
		details.open = true;
		details.dispatchEvent(new Event("toggle", { bubbles: true }));
	});
}
async function choose(label: string, value: string) {
	await act(async () => {
		const select = container.querySelector(`select[aria-label="${label}"]`) as HTMLSelectElement;
		select.value = value;
		select.dispatchEvent(new Event("change", { bubbles: true }));
	});
}
const view = () =>
	[...container.querySelectorAll("button")].find((button) =>
		button.textContent?.includes("查看固定版本图谱"),
	) as HTMLButtonElement;

it("uses an explicitly selected run and never paints an unverified successful row green", async () => {
	await mount();
	expect(api.graph).not.toHaveBeenCalled();
	expect(view().disabled).toBe(true);
	await choose("版本图谱任务", "job-1");
	await choose("版本图谱范围", "RUN");
	expect(view().disabled).toBe(true);
	await choose("版本图谱运行记录", "run-2");
	await act(async () => view().click());
	expect(api.graph).toHaveBeenCalledWith("plan-1", "job-1", "run-2");
	expect(api.nodes.mock.calls[api.nodes.mock.calls.length - 1]?.[0][0].status).toBeUndefined();
	expect(container.textContent).toContain("绑定 v3");
	expect(container.textContent).toContain("historical-target");
	expect(container.textContent).toContain("独立耗时");
	api.graph.mockResolvedValueOnce(graph(true));
	await act(async () => view().click());
	expect(api.nodes.mock.calls[api.nodes.mock.calls.length - 1]?.[0][0].status).toBe("SUCCEEDED");
});
it("reports a denied scope without inventing an empty successful graph", async () => {
	api.options.mockRejectedValueOnce({ response: { status: 403, data: { message: "无权访问规划" } } });
	await mount();
	expect(container.querySelector('[role="alert"]')).not.toBeNull();
	expect(api.graph).not.toHaveBeenCalled();
	expect(api.nodes).not.toHaveBeenCalled();
});
