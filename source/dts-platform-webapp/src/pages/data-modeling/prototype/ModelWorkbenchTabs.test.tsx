// @vitest-environment jsdom
import { act, useLayoutEffect, useState } from "react";
import { createRoot, type Root } from "react-dom/client";
import { createMemoryRouter, RouterProvider } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DataModelingRoute } from "../types";
import { ModelWorkbenchTabs, type WorkbenchGroupGuard } from "./ModelWorkbenchTabs";
import { useWorkbenchTabScope } from "./ModelWorkbenchTabScope";
const mocks = vi.hoisted(() => ({ save: vi.fn(), loadContext: vi.fn() }));
vi.mock("./services/modelWorkbenchService", () => ({ loadModelWorkbenchContext: mocks.loadContext }));
vi.mock("./ModelWorkbenchObjectDirectory", () => ({ ModelWorkbenchObjectDirectory: () => null }));
vi.mock("./ModelingWorkbenchBody", () => ({
	ModelingWorkbenchBody: () => {
		const scope = useWorkbenchTabScope()!,
			id = scope.params.get("modelSpecId") || "";
		const [value, setValue] = useState("initial-" + id);
		useLayoutEffect(() => {
			scope.register({
				title: "模型" + id,
				dirty: value !== "initial-" + id,
				saving: false,
				save: async () => {
					const ok = await mocks.save(id, value);
					if (ok) setValue("initial-" + id);
					return ok;
				},
				discard: () => setValue("initial-" + id),
			});
		});
		return id ? (
			<>
				<input aria-label={"编辑" + id} value={value} onChange={(e) => setValue(e.target.value)} />
				<button onClick={scope.directory}>回到目录</button>
			</>
		) : (
			<>
				<button onClick={() => scope.openModel("A")}>打开A</button>
				<button onClick={() => scope.openModel("B")}>打开B</button>
			</>
		);
	},
}));
let root: Root, container: HTMLDivElement, guard: WorkbenchGroupGuard | null;
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	localStorage.clear();
	mocks.save.mockReset().mockResolvedValue(true);
	mocks.loadContext.mockResolvedValue({ models: [], dimensions: [], domains: [] });
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	guard = null;
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});
const visible = () => container.querySelector<HTMLElement>('[role="tabpanel"]:not([hidden])')!;
async function click(label: string, scope: ParentNode = container) {
	const button = Array.from(scope.querySelectorAll<HTMLButtonElement>("button")).find(
		(b) => b.textContent === label || b.getAttribute("aria-label") === label,
	);
	expect(button).toBeDefined();
	await act(async () => button!.click());
}
async function edit(id: string, value: string) {
	const input = container.querySelector<HTMLInputElement>(`input[aria-label="编辑${id}"]`)!;
	await act(async () => {
		Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")!.set!.call(input, value);
		input.dispatchEvent(new Event("input", { bubbles: true }));
	});
}
async function mount() {
	const router = createMemoryRouter(
		[
			{
				path: "/model",
				element: (
					<ModelWorkbenchTabs
						route={{ description: "测试" } as DataModelingRoute}
						scopeKey="owner:dept"
						onGuardChange={(next) => {
							guard = next;
						}}
					/>
				),
			},
		],
		{ initialEntries: ["/model"] },
	);
	await act(async () => root.render(<RouterProvider router={router} />));
	return router;
}
describe("workbench mounted editor isolation", () => {
	it("keeps both dirty editors mounted, switches without dropping inputs, and closes only the confirmed editor", async () => {
		await mount();
		await click("打开A", visible());
		await edit("A", "A-draft");
		await click("回到目录", visible());
		await click("打开B", visible());
		await edit("B", "B-draft");
		await click("模型A *");
		expect(visible().querySelector<HTMLInputElement>("input")?.value).toBe("A-draft");
		expect(container.querySelector<HTMLInputElement>('input[aria-label="编辑B"]')?.value).toBe("B-draft");
		await click("关闭 模型B");
		await click("留在当前页", document.body);
		expect(container.querySelector('input[aria-label="编辑B"]')).not.toBeNull();
		await click("关闭 模型B");
		await click("保存后离开", document.body);
		expect(mocks.save).toHaveBeenCalledWith("B", "B-draft");
		expect(container.querySelector('input[aria-label="编辑B"]')).toBeNull();
		expect(visible().querySelector<HTMLInputElement>("input")?.value).toBe("A-draft");
		expect(guard?.dirty).toBe(true);
	});
	it("keeps the tab and its contents when save fails and never writes editor contents into preferences", async () => {
		await mount();
		await click("打开A", visible());
		await edit("A", "private-sql-or-fields");
		mocks.save.mockResolvedValue(false);
		await click("关闭 模型A");
		await click("保存后离开", document.body);
		expect(document.body.textContent).toContain("保存未成功");
		expect(container.querySelector<HTMLInputElement>('input[aria-label="编辑A"]')?.value).toBe("private-sql-or-fields");
		expect(localStorage.getItem("dts.modeling.tabs.v1:owner:dept")).not.toContain("private-sql-or-fields");
		await click("放弃修改并离开", document.body);
		expect(container.querySelector('input[aria-label="编辑A"]')).toBeNull();
	});
	it("guards leaving the workbench while internal tab navigation keeps pending edits", async () => {
		const router = await mount();
		await click("打开A", visible());
		await edit("A", "pending");
		await act(async () => router.navigate("/outside"));
		expect(document.body.textContent).toContain("有未保存的修改");
		await click("留在当前页", document.body);
		expect(router.state.location.pathname).toBe("/model");
		expect(visible().querySelector<HTMLInputElement>("input")?.value).toBe("pending");
	});
});

it("restores the host scroll styles when the workbench leaves",async()=>{
    const host=document.createElement("main");host.dataset.slot="slash-layout-main";host.style.overflowX="hidden";host.style.overflowY="auto";
    container.before(host);host.append(container);await mount();
    expect(host.style.overflowX).toBe("visible");expect(host.style.overflowY).toBe("visible");
    await act(async()=>root.render(null));
    expect(host.style.overflowX).toBe("hidden");expect(host.style.overflowY).toBe("auto");host.remove();
});
