// @vitest-environment jsdom
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { ScreenComponent } from "../../types";
import { ComponentJsonEditor } from "./ComponentJsonEditor";

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		configurable: true,
		value: () => ({
			matches: false,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
		}),
	});
});

let root: Root | null = null;
afterEach(() => {
	act(() => root?.unmount());
	root = null;
	document.body.innerHTML = "";
});

const gantt: ScreenComponent = {
	id: "eqp-gantt",
	type: "gantt-chart",
	name: "设备采购甘特",
	x: 52,
	y: 330,
	width: 1200,
	height: 360,
	zIndex: 3,
	locked: false,
	visible: true,
	config: { ganttLeftWidth: 600 },
};

const button = (label: string) =>
	[...document.querySelectorAll("button")].find(
		(item) => item.textContent?.replace(/\s/g, "") === label,
	) as HTMLButtonElement;

async function type(text: string) {
	const area = document.querySelector("textarea") as HTMLTextAreaElement;
	const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set;
	await act(async () => {
		setter?.call(area, text);
		area.dispatchEvent(new Event("input", { bubbles: true }));
		await new Promise((resolve) => setTimeout(resolve, 350));
	});
}

function render(readonly = false) {
	const onApply = vi.fn();
	root = createRoot(document.body.appendChild(document.createElement("div")));
	act(() => root?.render(createElement(ComponentJsonEditor, { component: gantt, readonly, onApply })));
	return onApply;
}

describe("ComponentJsonEditor (F2-T01)", () => {
	it("applies an edited setting through the component update", async () => {
		const onApply = render();
		act(() => button("编辑配置JSON").click());
		expect(document.body.textContent).toContain("编辑配置 JSON：设备采购甘特（eqp-gantt · gantt-chart）");
		expect(button("应用").disabled).toBe(true);

		const text = (document.querySelector("textarea") as HTMLTextAreaElement).value.replace(
			'"ganttLeftWidth": 600',
			'"ganttLeftWidth": 520',
		);
		await type(text);
		expect(document.querySelector('[data-change-path="config.ganttLeftWidth"]')?.textContent).toContain("600 → 520");
		act(() => button("应用").click());
		expect(onApply).toHaveBeenCalledWith(
			expect.objectContaining({ id: "eqp-gantt", config: expect.objectContaining({ ganttLeftWidth: 520 }) }),
		);
	});

	it("keeps apply disabled while the type is changed", async () => {
		render();
		act(() => button("编辑配置JSON").click());
		const text = (document.querySelector("textarea") as HTMLTextAreaElement).value.replace(
			"{",
			'{\n  "type": "bar-chart",',
		);
		await type(text);
		expect(document.body.textContent).toContain("type 不能在这里修改");
		expect(button("应用").disabled).toBe(true);
	});

	it("is unavailable in read-only mode", () => {
		render(true);
		expect(button("编辑配置JSON").disabled).toBe(true);
	});
});
