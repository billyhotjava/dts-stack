// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { WarehouseLayerView } from "@/api/warehouseLayerApi";

const mocks = vi.hoisted(() => ({ create: vi.fn() }));
vi.mock("@/api/warehouseLayerApi", () => ({ createWarehouseLayer: mocks.create }));

import { WarehouseLayerForm } from "./PlanningEditors";

let container: HTMLDivElement;
let root: Root;
const layer: WarehouseLayerView = {
	code: "FIN_ADS",
	name: "财务应用层",
	systemLayerCode: "ADS",
	layerGroup: "APPLICATION",
	modelTypes: ["APPLICATION", "DIMENSION"],
	kind: "CUSTOM",
	responsibility: "面向财务报表与服务",
	namingPrefixes: ["fin_ads_", "finance_"],
	optional: true,
	builtin: false,
	deletable: true,
};
const field = (label: string) =>
	[...container.querySelectorAll("label")]
		.find((item) => item.querySelector("span")?.textContent === label)
		?.querySelector("input,select,textarea") as HTMLInputElement;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.clearAllMocks();
});

it.each([false, true])("displays the complete existing layer and never offers create (builtin=%s)", async (builtin) => {
	await act(async () =>
		root.render(<WarehouseLayerForm initial={{ ...layer, builtin }} canMaintain onDone={vi.fn()} />),
	);
	expect(field("分层编码").value).toBe("FIN_ADS");
	expect(field("分层名称").value).toBe("财务应用层");
	expect(field("所属系统类型").value).toBe("ADS");
	expect(field("分层归属").value).toBe("应用层");
	expect(field("加工责任").value).toBe("面向财务报表与服务");
	expect(field("命名前缀").value).toContain("fin_ads_");
	expect(field("命名前缀").value).toContain("finance_");
	expect(
		[...container.querySelectorAll("input,select,textarea")].every((input) => (input as HTMLInputElement).disabled),
	).toBe(true);
	expect(container.querySelector("button")).toBeNull();
	expect(mocks.create).not.toHaveBeenCalled();
});

it("updates the displayed fields when another layer is selected", async () => {
	await act(async () => root.render(<WarehouseLayerForm initial={layer} canMaintain onDone={vi.fn()} />));
	await act(async () =>
		root.render(
			<WarehouseLayerForm
				initial={{
					...layer,
					code: "DWS",
					name: "汇总服务层",
					systemLayerCode: "DWS",
					layerGroup: "COMMON",
					responsibility: "汇总统计",
					namingPrefixes: ["dws_"],
				}}
				canMaintain
				onDone={vi.fn()}
			/>,
		),
	);
	expect(field("分层编码").value).toBe("DWS");
	expect(field("分层名称").value).toBe("汇总服务层");
	expect(field("所属系统类型").value).toBe("DWS");
	expect(field("分层归属").value).toBe("公共层");
	expect(field("加工责任").value).toBe("汇总统计");
});

it("continues to create a new custom layer with the existing API", async () => {
	const done = vi.fn();
	mocks.create.mockResolvedValue(layer);
	await act(async () => root.render(<WarehouseLayerForm initial={null} canMaintain onDone={done} />));
	for (const [label, value] of [
		["分层编码", "fin_ads"],
		["分层名称", "财务应用层"],
	]) {
		await act(async () => {
			const input = field(label);
			Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")!.set!.call(input, value);
			input.dispatchEvent(new Event("input", { bubbles: true }));
		});
	}
	await act(async () => (container.querySelector("button") as HTMLButtonElement).click());
	expect(mocks.create).toHaveBeenCalledWith(
		expect.objectContaining({ code: "FIN_ADS", name: "财务应用层", systemLayerCode: "DWD" }),
	);
	expect(done).toHaveBeenCalledWith("数仓分层已创建");
});
