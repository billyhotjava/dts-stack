// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelAssetOutput } from "@/api/modelAssetOutputApi";
import { ModelDataOperationsPanel } from "./ModelDataOperationsPanel";

const api = vi.hoisted(() => ({
	getOutput: vi.fn(),
	register: vi.fn(),
	retry: vi.fn(),
	serving: vi.fn(),
	retryServing: vi.fn(),
}));
vi.mock("@/api/modelAssetOutputApi", () => ({ getModelAssetOutput: api.getOutput }));
vi.mock("@/api/modelIngestionTargetApi", () => ({
	registerModelData: api.register,
	retryModelRegistrationTask: api.retry,
}));
vi.mock("@/api/modelSpecApi", () => ({
	getModelServingSyncStatus: api.serving,
	retryModelServingSync: api.retryServing,
}));
vi.mock("../CatalogDatasetGovernanceSummaryEditor", () => ({
	CatalogDatasetGovernanceSummaryEditor: ({ datasetId }: { datasetId: string }) => <div>维护资产 {datasetId}</div>,
}));
vi.mock("@/pages/data-modeling/prototype/ModelWorkbenchNavigationGuard", () => ({
	ModelWorkbenchNavigationGuard: () => null,
}));

let root: Root;
let container: HTMLDivElement;
let client: QueryClient;
const output: ModelAssetOutput = {
	modelSpecId: "m-1",
	modelRevision: 2,
	modelChecksum: "sum",
	modelName: "项目明细",
	sourceModel: false,
	environment: "dev",
	state: "REGISTERED",
	relation: "dwd.project",
	datasetId: "dataset-1",
	task: null,
	registration: null,
};
const registration = { candidateId: "c-1", candidateVersion: 3, modelRevision: 2, modelChecksum: "sum" };
const task = {
	id: "task-1",
	buildVersion: 3,
	state: "FAILED" as const,
	attempts: 5,
	errorCode: "CATALOG_UNAVAILABLE",
	errorMessage: "目录服务不可用",
	canRetry: true,
};

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	client = new QueryClient();
	api.getOutput.mockReset().mockResolvedValue(output);
	api.serving.mockReset().mockResolvedValue({ syncStatus: "NOT_REGISTERED" });
	api.register.mockReset().mockResolvedValue(["dataset-1"]);
	api.retry.mockReset().mockResolvedValue(undefined);
	api.retryServing.mockReset().mockResolvedValue(undefined);
});

afterEach(() => {
	act(() => root.unmount());
	container.remove();
	client.clear();
});

async function mount(props: { focus?: "quality"; returnTo?: string } = {}) {
	await act(async () =>
		root.render(
			<QueryClientProvider client={client}>
				<MemoryRouter>
					<ModelDataOperationsPanel modelSpecId="m-1" environment="dev" {...props} />
				</MemoryRouter>
			</QueryClientProvider>,
		),
	);
	await act(async () => {
		await new Promise((resolve) => setTimeout(resolve, 20));
	});
}
const links = () => Array.from(container.querySelectorAll("a"));
const button = (label: string) =>
	Array.from(container.querySelectorAll("button")).find((item) => item.textContent === label);

it("shows the catalog asset and a quality link from the registration read alone", async () => {
	const returnTo = "/data-modeling/dimensions/workbench?modelSpecId=m-1&step=verification&environment=dev";
	await mount({ focus: "quality", returnTo });
	expect(api.getOutput).toHaveBeenCalledWith("m-1", "dev", undefined);
	expect(
		links()
			.find((link) => link.textContent === "按表配置质量规则")
			?.getAttribute("href"),
	).toBe("/governance/rules/config/tables/dataset-1");
	expect(
		links()
			.find((link) => link.textContent === "返回模型")
			?.getAttribute("href"),
	).toBe(returnTo);
	expect(container.textContent).toContain("维护资产 dataset-1");
});

it("registers the current output when an authorized legacy command is available", async () => {
	api.getOutput.mockResolvedValueOnce({ ...output, state: "UNREGISTERED", datasetId: null, registration });
	await mount({ focus: "quality" });
	expect(container.textContent).toContain("资产登记完成后，才能在质量管控中为它配置规则");
	await act(async () => button("登记数据资产")?.click());
	expect(api.register).toHaveBeenCalledWith("m-1", registration);
	expect(container.textContent).toContain("维护资产 dataset-1");
});

it("keeps unsafe return links hidden", async () => {
	await mount({ returnTo: "/governance/rules" });
	expect(links().map((link) => link.textContent)).not.toContain("返回模型");
});

it("shows queued registration without offering a duplicate command", async () => {
	api.getOutput.mockResolvedValue({ ...output, task: { ...task, state: "PENDING", attempts: 0 } });
	await mount();
	expect(container.textContent).toContain("资产登记排队中");
	expect(button("登记数据资产")).toBeUndefined();
	expect(button("重试登记")).toBeUndefined();
});

it("retries a failed task by its durable identity", async () => {
	api.getOutput.mockResolvedValueOnce({ ...output, task });
	await mount();
	expect(container.textContent).toContain("目录服务不可用（CATALOG_UNAVAILABLE），已尝试 5 次");
	await act(async () => button("重试登记")?.click());
	expect(api.retry).toHaveBeenCalledWith(task);
	expect(api.register).not.toHaveBeenCalled();
});

it("keeps registration usable when the separate analysis query fails", async () => {
	api.serving.mockRejectedValue(new Error("analytics offline"));
	await mount();
	expect(container.textContent).toContain("分析状态读取失败");
	expect(container.textContent).toContain("维护资产 dataset-1");
	expect(container.textContent).toContain("按表配置质量规则");
});

it("offers analysis retry only for the same asset and model revision", async () => {
	api.serving.mockResolvedValue({
		modelSpecId: "m-1",
		syncStatus: "SYNC_FAILED",
		latestPublishedRef: { modelSpecId: "m-1", modelRevision: 2, modelChecksum: "sum", physicalAssetId: "other-asset" },
	});
	await mount();
	expect(button("重试分析准备")).toBeUndefined();
});
