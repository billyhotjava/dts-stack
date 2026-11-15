// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it } from "vitest";
import type { ModelImplementationCapabilities } from "@/features/modeling/contracts/modelImplementationContract";
import { ModelFieldCleaning } from "./ModelFieldCleaning";
import { expressionSteps } from "./services/modelFieldExpressions";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";

beforeAll(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
});
const cleanup: Array<() => void> = [];
afterEach(() => {
	for (const fn of cleanup.splice(0)) fn();
});
const capabilities = {
	settingKeys: ["fieldExpressions"],
	fieldExpressionFunctions: [
		{ code: "TRIM", label: "去除两端空格", argumentCount: 1 },
		{ code: "COALESCE", label: "指定默认文本", argumentCount: 2 },
	],
} as ModelImplementationCapabilities;
function render(caps = capabilities) {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	let current = {
		fields: [{ name: "code" }],
		aggregations: [],
		implementationInputMode: "PHYSICAL_ASSET",
	} as unknown as ModelSpecDraft;
	const draw = () =>
		root.render(
			<ModelFieldCleaning
				draft={current}
				fieldName="code"
				capabilities={caps}
				onChange={(next) => {
					current = next;
					draw();
				}}
			/>,
		);
	act(draw);
	cleanup.push(() => {
		act(() => root.unmount());
		host.remove();
	});
	const click = (label: string) =>
		act(() =>
			(
				Array.from(host.querySelectorAll("button")).find((button) => button.textContent === label) as HTMLButtonElement
			).click(),
		);
	return { host, click, current: () => current };
}
describe("field cleaning editor", () => {
	it("edits ordered expressions through the same draft and retains literal text", () => {
		const view = render();
		view.click("添加清洗步骤");
		const select = view.host.querySelector("select") as HTMLSelectElement;
		act(() => {
			select.value = "COALESCE";
			select.dispatchEvent(new Event("change", { bubbles: true }));
		});
		const input = view.host.querySelector("input") as HTMLInputElement;
		act(() => {
			Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(input, "0001");
			input.dispatchEvent(new Event("input", { bubbles: true }));
		});
		expect(expressionSteps(view.current().fieldExpressions?.fields[0].expression ?? { kind: "INPUT" })).toEqual([
			{ function: "COALESCE", value: "0001" },
		]);
		view.click("添加清洗步骤");
		const move = view.host.querySelector('[aria-label="上移清洗 code 2"]') as HTMLButtonElement;
		act(() => move.click());
		expect(
			expressionSteps(view.current().fieldExpressions?.fields[0].expression ?? { kind: "INPUT" })?.map(
				(step) => step.function,
			),
		).toEqual(["TRIM", "COALESCE"]);
		view.click("清除该字段清洗");
		expect(view.current().fieldExpressions).toBeNull();
	});
	it("does not offer functions absent from server capabilities", () => {
		const view = render({ ...capabilities, fieldExpressionFunctions: [] });
		expect(view.host.textContent).toContain("尚未提供");
		expect(view.host.querySelector("select")).toBeNull();
	});
});
