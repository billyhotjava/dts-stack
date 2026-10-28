// @vitest-environment jsdom
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { ScreenGlobalVariable } from "../types";
import { GlobalVariableJsonTab } from "./GlobalVariableJsonTab";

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

const variables: ScreenGlobalVariable[] = [
	{ key: "dept", label: "部门", type: "string", defaultValue: "" },
	{ key: "owner", label: "责任人", type: "string", defaultValue: "" },
];
const apply = () =>
	[...document.querySelectorAll("button")].find(
		(button) => button.textContent?.replace(/\s/g, "") === "应用",
	) as HTMLButtonElement;

describe("GlobalVariableJsonTab (F2-T02)", () => {
	it("sets dependsOn through JSON and applies the whole list", async () => {
		const onApply = vi.fn();
		root = createRoot(document.body.appendChild(document.createElement("div")));
		act(() => root?.render(createElement(GlobalVariableJsonTab, { variables, components: [], onApply })));
		expect(apply().disabled).toBe(true);

		const area = document.querySelector("textarea") as HTMLTextAreaElement;
		const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set;
		await act(async () => {
			setter?.call(area, JSON.stringify([variables[0], { ...variables[1], dependsOn: "dept" }]));
			area.dispatchEvent(new Event("input", { bubbles: true }));
			await new Promise((resolve) => setTimeout(resolve, 350));
		});
		expect(document.body.textContent).toContain("修改 owner（上级变量 无 → dept）");
		act(() => apply().click());
		expect(onApply).toHaveBeenCalledWith([variables[0], expect.objectContaining({ key: "owner", dependsOn: "dept" })]);
	});
});
