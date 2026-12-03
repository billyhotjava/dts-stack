// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	navigate: vi.fn(),
	listPlans: vi.fn(),
	loadGraph: vi.fn(),
	getModelingAuthorization: vi.fn(),
	lineageProps: vi.fn(),
	canModel: true,
}));

vi.mock("@/api/modelingAccessApi", () => ({
	getModelingAuthorization: mocks.getModelingAuthorization,
}));

vi.mock("react-router", async () => {
	const actual = await vi.importActual<typeof import("react-router")>("react-router");
	return {
		...actual,
		useNavigate: () => mocks.navigate,
	};
});

vi.mock("@/api/services/modelingRelationshipGraphService", () => ({
	listModelingRelationshipPlans: mocks.listPlans,
	loadModelingRelationshipGraph: mocks.loadGraph,
	classifyModelingRelationshipGraphFailure: () => ({ kind: "request", message: "读取失败" }),
	modelingRelationshipNodePath: (node: { kind: string; route?: string }) =>
		node.kind === "MODEL" ? node.route || "/data-modeling/dimensions/workbench?modelSpecId=m1" : null,
}));

vi.mock("@/components/lineage", () => ({
	LineageGraph: (props: {
		nodes: Array<{ id?: string; name?: string }>;
		edges: Array<{ fromId?: string; toId?: string }>;
		selectedNodeId?: string | null;
		borderless?: boolean;
	}) => {
		mocks.lineageProps(props);
		return (
			<div
				data-borderless={String(Boolean(props.borderless))}
				data-selected={props.selectedNodeId || ""}
				data-testid="mock-lineage-graph"
			>
				{props.nodes.map((n) => n.name).join(",")}
			</div>
		);
	},
}));

vi.mock("./ModelVersionGraphPanel", () => ({
	ModelVersionGraphPanel: ({ planId }: { planId: string }) => <div data-testid="version-panel">{planId}</div>,
}));

vi.mock("./useModelingAccess", () => ({
	useModelingAuthorization: () => ({ data: { canModel: mocks.canModel } }),
}));

import { RelationshipGraphPage } from "./RelationshipGraphPage";

let root: Root;
let container: HTMLDivElement;

const samplePlans = [{ id: "plan-1", name: "部门公共层", lifecycleStatus: "DRAFT" }];
const sampleGraph = {
	planId: "plan-1",
	truncated: false,
	nodes: [
		{
			id: "model:ads",
			kind: "MODEL",
			label: "biz_ads_budget_project_progress",
			route: "/data-modeling/dimensions/workbench?modelSpecId=ads-1&revision=1",
			progress: { state: "READY" },
		},
		{
			id: "model:dws",
			kind: "MODEL",
			label: "biz_dws_budget_by_project",
			route: "/data-modeling/dimensions/workbench?modelSpecId=dws-1&revision=1",
			progress: { state: "READY" },
		},
	],
	edges: [{ source: "model:ads", target: "model:dws", kind: "DEPENDS_ON" }],
};

beforeEach(() => {
	vi.resetAllMocks();
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	mocks.listPlans.mockResolvedValue(samplePlans);
	mocks.loadGraph.mockResolvedValue(sampleGraph);
	mocks.getModelingAuthorization.mockResolvedValue({
		canModel: true,
		canReleaseModels: true,
		canSelectDepartment: true,
		departmentCode: "",
		departments: [],
	});
	window.history.replaceState({ idx: 0 }, "", "/");
});

afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

async function renderPage(initialEntry: string, view: "models" | "standards" | "metrics" = "models") {
	const title = view === "models" ? "模型关系" : view === "standards" ? "标准关系" : "指标血缘";
	await act(async () => {
		root.render(
			<MemoryRouter initialEntries={[initialEntry]}>
				<Routes>
					<Route
						path="/data-modeling/graphs/:view"
						element={<RelationshipGraphPage route={{ workspace: "graphs", view, title, description: "" }} />}
					/>
				</Routes>
			</MemoryRouter>,
		);
	});
}

describe("RelationshipGraphPage", () => {
	it("navigates back in history when opened from another page, and falls back to parent workspace on direct entry", async () => {
		window.history.replaceState({ idx: 2 }, "", "/");
		await renderPage("/data-modeling/graphs/models?query=biz_ads_budget_project_progress&planId=plan-1", "models");

		const backButton = container.querySelector<HTMLButtonElement>('button[aria-label="返回"]');
		expect(backButton).not.toBeNull();
		expect(backButton?.textContent).toContain("返回");

		await act(async () => backButton?.click());
		expect(mocks.navigate).toHaveBeenCalledWith(-1);

		mocks.navigate.mockClear();
		window.history.replaceState({ idx: 0 }, "", "/");
		await act(async () => backButton?.click());
		expect(mocks.navigate).toHaveBeenCalledWith("/data-modeling/dimensions/workbench");
	});

	it("renders unified card, inline search clear, focus highlighting and inline focus action", async () => {
		await renderPage("/data-modeling/graphs/models?query=biz_ads_budget_project_progress&planId=plan-1", "models");

		expect(container.querySelector(".dmx-graph-card")).not.toBeNull();
		expect(container.querySelector(".dmx-graph-summary")?.textContent).toContain("2 个节点 · 1 条关系");
		const graphNode = container.querySelector('[data-testid="mock-lineage-graph"]');
		expect(graphNode?.getAttribute("data-borderless")).toBe("true");

		const clearButton = container.querySelector<HTMLButtonElement>('button[aria-label="清空搜索关键词"]');
		expect(clearButton).not.toBeNull();
		await act(async () => clearButton?.click());
		const searchInput = container.querySelector<HTMLInputElement>('input[aria-label="搜索关系节点"]');
		expect(searchInput?.value).toBe("");

		const focusSelect = container.querySelector<HTMLSelectElement>('select[aria-label="关系焦点对象"]');
		expect(focusSelect).not.toBeNull();
		await act(async () => {
			if (focusSelect) {
				focusSelect.value = "model:ads";
				focusSelect.dispatchEvent(new Event("change", { bubbles: true }));
			}
		});
		expect(container.querySelector('[data-testid="mock-lineage-graph"]')?.getAttribute("data-selected")).toBe(
			"model:ads",
		);
		expect(container.querySelector(".dmx-graph-filters")?.textContent).toContain("打开当前模型关系草稿");
	});

	it("resets filters cleanly and renders truncated notice inside the card", async () => {
		mocks.loadGraph.mockResolvedValueOnce({ ...sampleGraph, truncated: true, nextCursor: "cursor-2" });
		await renderPage("/data-modeling/graphs/models?query=no_such_model&planId=plan-1", "models");

		expect(container.querySelector(".dmx-graph-notice")?.textContent).toContain("继续加载关系");
		expect(container.textContent).toContain("未找到关联节点");

		const clearFiltersBtn = [...container.querySelectorAll("button")].find((b) =>
			b.textContent?.includes("清空筛选条件"),
		);
		expect(clearFiltersBtn).toBeDefined();
		await act(async () => clearFiltersBtn?.click());
		expect(container.querySelector('[data-testid="mock-lineage-graph"]')).not.toBeNull();
	});

	it("labels multi-department public layer plans with department names and falls back safely on directory outage", async () => {
		mocks.listPlans.mockResolvedValue([
			{
				id: "plan-quality",
				code: "wp_quality",
				name: "部门公共层",
				ownerDepartmentId: "1853",
				lifecycleStatus: "DRAFT",
			},
			{
				id: "plan-info-1",
				code: "wp_info_1",
				name: "部门公共层",
				ownerDepartmentId: "1203",
				lifecycleStatus: "DRAFT",
			},
			{
				id: "plan-info-2",
				code: "wp_info_2",
				name: "部门公共层",
				ownerDepartmentId: "1203",
				lifecycleStatus: "DRAFT",
			},
		]);
		mocks.getModelingAuthorization.mockRejectedValueOnce(new Error("503")).mockResolvedValueOnce({
			canModel: true,
			canReleaseModels: true,
			canSelectDepartment: true,
			departmentCode: "",
			departments: [
				{ code: "1853", name: "质量部" },
				{ code: "1203", name: "信息部" },
			],
		});

		await renderPage("/data-modeling/graphs/models", "models");
		const optionTexts = () =>
			Array.from(
				container.querySelectorAll<HTMLOptionElement>('select[aria-label="选择数仓规划"] option'),
				(option) => option.textContent,
			);

		expect(optionTexts()).toEqual([
			"部门 1853 · 部门公共层 · 草稿",
			"wp_info_1 · 部门 1203 · 部门公共层 · 草稿",
			"wp_info_2 · 部门 1203 · 部门公共层 · 草稿",
		]);

		const refreshButton = [...container.querySelectorAll("button")].find((b) => b.textContent?.includes("刷新数据"));
		expect(refreshButton).toBeDefined();
		await act(async () => refreshButton?.click());

		expect(optionTexts()).toEqual([
			"质量部 · 部门公共层 · 草稿",
			"wp_info_1 · 信息部 · 部门公共层 · 草稿",
			"wp_info_2 · 信息部 · 部门公共层 · 草稿",
		]);
	});
});
