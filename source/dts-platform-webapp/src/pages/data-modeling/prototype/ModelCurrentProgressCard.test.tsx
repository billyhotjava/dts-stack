// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
import { MemoryRouter } from "react-router";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { ModelCurrentProgressCard } from "./ModelCurrentProgressCard";

const api = vi.hoisted(() => ({ summaries: vi.fn() }));
vi.mock("@/api/modelDeliveryStatusApi", () => ({ getModelWorkbenchSummaries: api.summaries }));
let root: Root, container: HTMLDivElement, client: QueryClient;
beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	client = new QueryClient();
	api.summaries.mockReset();
});
afterEach(async () => {
	await act(async () => root.unmount());
	client.clear();
	container.remove();
});
async function mount(onRefreshModel?: () => void) {
	await act(async () =>
		root.render(
			<QueryClientProvider client={client}>
				<MemoryRouter>
					<ModelCurrentProgressCard
						modelSpecId="model-1"
						revision={2}
						checksum="checksum"
						environment="prod"
						onRefreshModel={onRefreshModel}
					/>
				</MemoryRouter>
			</QueryClientProvider>,
		),
	);
	await act(async () => {
		await new Promise((resolve) => setTimeout(resolve, 20));
	});
}
it("uses the selected environment and the shared backend state in the actual detail card", async () => {
	api.summaries.mockResolvedValue([
		{
			modelSpecId: "model-1",
			modelRevision: 2,
			modelChecksum: "checksum",
			readState: "OK",
			progress: {
				state: "NEEDS_ATTENTION",
				reasonCode: "MODEL_STRUCTURE_FAILED",
				message: "表结构准备失败，请查看构建记录",
				upstreams: [],
			},
		},
	]);
	await mount();
	expect(api.summaries).toHaveBeenCalledWith(["model-1"], "prod");
	expect(container.textContent).toContain("构建失败");
	expect(container.textContent).toContain("表结构准备失败");
});
it("shows a request failure explicitly instead of an old success", async () => {
	api.summaries.mockRejectedValue(new Error("unavailable"));
	await mount();
	expect(container.textContent).toContain("状态读取失败");
	expect(container.textContent).not.toContain("构建失败");
	expect(container.textContent).not.toContain("已就绪");
	api.summaries.mockResolvedValue([
		{
			modelSpecId: "model-1",
			modelRevision: 2,
			modelChecksum: "checksum",
			readState: "OK",
			progress: { state: "READY", reasonCode: "MODEL_STRUCTURE_READY", message: "构建完成", upstreams: [] },
		},
	]);
	await act(async () => {
		container.querySelector("button")?.click();
		await new Promise((resolve) => setTimeout(resolve, 20));
	});
	expect(container.textContent).toContain("构建完成");
});
it("does not borrow another model's summary", async () => {
	api.summaries.mockResolvedValue([
		{ modelSpecId: "other", readState: "OK", progress: { state: "READY", message: "成功", upstreams: [] } },
	]);
	await mount();
	expect(container.textContent).toContain("状态读取失败");
});

it.each([2, 3])("only links to the catalog for ready evidence matching the displayed revision (%s)", async (modelRevision) => {
	api.summaries.mockResolvedValue([{
		modelSpecId: "model-1",
		modelRevision,
		modelChecksum: "checksum",
		readState: "OK",
		progress: { state: "READY", message: "已就绪", upstreams: [] },
	}]);
	const refreshModel = vi.fn();
	await mount(refreshModel);
	const link = container.querySelector('a[href^="/catalog/search"]');
	if (modelRevision === 2) {
		const url = new URL(link?.getAttribute("href") ?? "", "http://dts.local");
		expect(url.searchParams.get("modelSpecId")).toBe("model-1");
		expect(url.searchParams.get("environment")).toBe("prod");
		expect(url.searchParams.get("returnTo")).toContain("step=verification");
	} else {
		expect(link).toBeNull();
		expect(container.textContent).toContain("模型版本已变化");
		expect(container.textContent).not.toContain("构建失败");
		await act(async () => container.querySelector("button")?.click());
		expect(refreshModel).toHaveBeenCalledOnce();
	}
});
