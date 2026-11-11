// @vitest-environment jsdom
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import type { ModelDeliveryStatus } from "@/api/modelDeliveryStatusApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelWizardFrame } from "./ModelWizardFrame";
vi.mock("./ModelPublishDialog", () => ({ ModelPublishDialog: () => <div>构建操作</div> }));
vi.mock("./ModelCurrentProgressCard", () => ({ ModelCurrentProgressCard: () => <section data-current-progress /> }));
let root: Root;
let container: HTMLDivElement;
beforeEach(() => {
	(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div"); document.body.append(container); root = createRoot(container); back.mockClear();
});
afterEach(() => { act(() => root.unmount()); container.remove(); });
const back = vi.fn();
const model = { id: "model-1", revision: 3, name: "贴源订单" } as ModelSpecView;
function mount(state: string, step = "verification") {
	const delivery = { recommendedStep: "verification", environment: "dev", wizard: [], steps: [],
		modelingResult: { state, matchesCurrentTarget: true, targetRelation: "warehouse.ods.orders" },
	} as unknown as ModelDeliveryStatus;
	return act(() => root.render(<MemoryRouter initialEntries={[`/?modelId=model-1&step=${step}&environment=dev`]}>
		<ModelWizardFrame model={model} enabled delivery={delivery} loading={false} failure="" onRefresh={vi.fn()}
			canMaintain={false} onBack={back} dirty={false} commandsBlocked={false} onAssetGuardChange={vi.fn()}>
			<div>模型字段</div>
		</ModelWizardFrame>
	</MemoryRouter>));
}
it("offers exactly three modeling steps and lets a verified model finish even for a reader", () => {
	mount("SUCCEEDED");
	expect(container.querySelectorAll("nav button")).toHaveLength(3);
	expect(container.textContent).toContain("建模已完成");
	expect(container.textContent).not.toContain("构建操作");
	expect(container.querySelector("a")?.getAttribute("href")).toContain("modelSpecId=model-1&environment=dev");
	act(() => Array.from(container.querySelectorAll("button")).find(button => button.textContent === "返回模型列表")!.click());
	expect(back).toHaveBeenCalledOnce();
});
it("never treats unknown evidence as completion", () => {
	mount("UNKNOWN");
	expect(container.textContent).not.toContain("建模已完成");
	expect(container.textContent).toContain("构建操作");
});
it("keeps old delivery links read-only and says the current version is not built", () => {
	mount("UNKNOWN", "delivery");
	expect(container.querySelector("h3")?.textContent).toBe("历史交付结果");
	expect(container.textContent).not.toContain("构建操作");
	expect(container.textContent).toContain("当前版本尚未完成构建");
});
it("offers one link to the data asset catalog with a way back to the model", () => {
	mount("SUCCEEDED");
	const links = Array.from(container.querySelectorAll("a"));
	expect(links.map(link => link.textContent)).toEqual(["查看数据资产"]);
	const url = new URL(links[0]?.getAttribute("href") ?? "", "http://dts.local");
	expect(url.pathname).toBe("/catalog/search");
	expect(url.searchParams.get("modelSpecId")).toBe("model-1");
	expect(url.searchParams.get("focus")).toBeNull();
	expect(url.searchParams.get("returnTo")).toBe("/data-modeling/dimensions/workbench?modelSpecId=model-1&step=verification&environment=dev");
});
it("does not link to other modules before the current version is built", () => {
	mount("UNKNOWN", "delivery");
	expect(container.querySelectorAll("a")).toHaveLength(0);
});

it("mounts the shared current state in the active build detail", () => {
 mount("UNKNOWN");
 expect(container.querySelector("[data-current-progress]")).not.toBeNull();
});
