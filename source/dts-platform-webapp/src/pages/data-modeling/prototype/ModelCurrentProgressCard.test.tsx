// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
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
async function mount() {
	await act(async () =>
		root.render(
			<QueryClientProvider client={client}>
				<ModelCurrentProgressCard modelSpecId="model-1" revision={2} checksum="checksum" environment="prod" />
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
			readState: "OK",
			progress: {
				state: "NEEDS_ATTENTION",
				reasonCode: "ODS_ROWS_REJECTED",
				message: "字段超长，拒绝 1 行",
				taskId: 48,
				upstreams: [],
			},
		},
	]);
	await mount();
	expect(api.summaries).toHaveBeenCalledWith(["model-1"], "prod");
	expect(container.textContent).toContain("需处理");
	expect(container.textContent).toContain("字段超长，拒绝 1 行");
	expect(container.querySelector("a")?.getAttribute("href")).toBe("#/foundation/data-sources/access/48");
});
it("shows a request failure explicitly instead of an old success", async () => {
	api.summaries.mockRejectedValue(new Error("unavailable"));
	await mount();
	expect(container.textContent).toContain("状态读取失败");
	expect(container.textContent).not.toContain("已就绪");
});
it("does not borrow another model's summary", async () => {
	api.summaries.mockResolvedValue([
		{ modelSpecId: "other", readState: "OK", progress: { state: "READY", message: "成功", upstreams: [] } },
	]);
	await mount();
	expect(container.textContent).toContain("状态读取失败");
});
