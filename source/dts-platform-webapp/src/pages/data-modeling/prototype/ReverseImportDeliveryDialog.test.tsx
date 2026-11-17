// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
const api = vi.hoisted(() => ({ read: vi.fn(), model: vi.fn(), command: vi.fn() }));
vi.mock("@/api/modelImportDeliveryApi", () => ({ getImportDelivery: api.read, commandImportDelivery: api.command }));
vi.mock("@/api/modelSpecApi", () => ({ getModelSpec: api.model }));
vi.mock("react-router", () => ({ Link: ({ children }: any) => <span>{children}</span> }));
vi.mock("./PrototypePrimitives", () => ({
	Button: ({ children, primary, ...props }: any) => <button {...props}>{children}</button>,
	Modal: ({ children }: any) => <section>{children}</section>,
	RequestState: () => <p>读取中</p>,
}));
vi.mock("./ReverseImportDeliveryReview", () => ({ ReverseImportDeliveryReview: () => null }));
vi.mock("./ModelPublishDialog", () => ({
	ModelPublishDialog: ({ models, step }: any) => (
		<output>
			统一结构入口：{models.map((model: any) => model.id).join(",")} · {step}
		</output>
	),
}));
import { ReverseImportDeliveryDialog } from "./ReverseImportDeliveryDialog";
it("loads imported model metadata and opens the shared structure flow without a legacy build command", async () => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	api.read.mockResolvedValue({
		runId: "run",
		planId: "plan",
		candidates: [],
		rows: [
			{
				uniqueId: "model.a",
				modelSpecId: "model-1",
				name: "付款",
				importStatus: "CREATED",
				layer: "DWD",
				excluded: false,
			},
		],
	});
	api.model.mockResolvedValue({ id: "model-1", planId: "plan" });
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	try {
		await act(async () =>
			root.render(<ReverseImportDeliveryDialog runId="run" canMaintain domains={[]} onClose={() => {}} />),
		);
		const button = (text: string) => [...host.querySelectorAll("button")].find((item) => item.textContent === text)!;
		await act(async () => button("选择筛选结果").click());
		await act(async () => button("打开表结构构建").click());
		expect(api.model).toHaveBeenCalledWith("model-1");
		expect(host.textContent).toContain("统一结构入口：model-1 · verification");
		expect(api.command).not.toHaveBeenCalled();
	} finally {
		await act(async () => root.unmount());
		host.remove();
	}
});
