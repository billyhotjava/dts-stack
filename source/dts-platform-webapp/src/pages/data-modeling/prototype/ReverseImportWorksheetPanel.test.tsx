// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { ReverseImportWorksheetPanel } from "./ReverseImportWorksheetPanel";

let host: HTMLDivElement, root: Root;
const apply = vi.fn(),
	parse = vi.fn();
function render(version: string) {
	root.render(
		<ReverseImportWorksheetPanel
			title="键映射表"
			fileName="keys.csv"
			version={version}
			download={() => ""}
			parse={parse}
			onApply={apply}
		/>,
	);
}
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
	apply.mockReset();
	parse.mockReset();
	parse.mockReturnValue({ ok: true, changes: { a: "b" }, summary: "1 个键映射修改" });
	act(() => render("v1"));
});
afterEach(() => {
	act(() => root.unmount());
	host.remove();
});
async function upload(read: Promise<string> = Promise.resolve("csv")) {
	const input = host.querySelector<HTMLInputElement>('input[type="file"]');
	if (!input) throw new Error("Missing upload input");
	Object.defineProperty(input, "files", { configurable: true, value: [{ size: 10, text: () => read }] });
	await act(async () => input.dispatchEvent(new Event("change", { bubbles: true })));
}
function confirm() {
	const button = [...host.querySelectorAll("button")].find((item) => item.textContent === "确认应用表格修改");
	if (!button) throw new Error("Missing confirmation");
	act(() => button.click());
}
it("reviews the changes and applies once only after confirmation", async () => {
	await upload();
	expect(apply).not.toHaveBeenCalled();
	expect(host.textContent).toContain("1 个键映射修改");
	confirm();
	expect(apply).toHaveBeenCalledExactlyOnceWith({ a: "b" });
	expect(host.textContent).not.toContain("确认应用表格修改");
});
it("rejects a file read that finishes after configuration changes", async () => {
	let resolve: (value: string) => void = () => {};
	const read = new Promise<string>((r) => {
		resolve = r;
	});
	await upload(read);
	act(() => render("v2"));
	await act(async () => resolve("csv"));
	expect(parse).not.toHaveBeenCalled();
	expect(apply).not.toHaveBeenCalled();
	expect(host.querySelector('[role="alert"]')?.textContent).toContain("重新导出");
});
it("rejects confirmation when the preview changes after parsing", async () => {
	await upload();
	act(() => render("v2"));
	confirm();
	expect(apply).not.toHaveBeenCalled();
	expect(host.querySelector('[role="alert"]')?.textContent).toContain("重新导出");
});

it("keeps the latest upload when an earlier file finishes later", async () => {
	let resolve: (value: string) => void = () => {};
	const read = new Promise<string>((r) => {
		resolve = r;
	});
	await upload(read);
	await upload(Promise.resolve("latest"));
	await act(async () => resolve("earlier"));
	expect(parse).toHaveBeenCalledExactlyOnceWith("latest");
	confirm();
	expect(apply).toHaveBeenCalledExactlyOnceWith({ a: "b" });
});
