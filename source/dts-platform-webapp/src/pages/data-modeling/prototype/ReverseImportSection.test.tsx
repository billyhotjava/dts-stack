// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it } from "vitest";
import { ReverseImportSection } from "./ReverseImportSection";

let host: HTMLDivElement, root: Root;
const details = () => host.querySelector("details") as HTMLDetailsElement;
const render = (defaultOpen: boolean, label = "a") =>
	act(() =>
		root.render(
			<ReverseImportSection title="高级选项" summary={label} defaultOpen={defaultOpen}>
				<button type="button">新增映射</button>
			</ReverseImportSection>,
		),
	);
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
});
afterEach(() => {
	act(() => root.unmount());
	host.remove();
});

it("keeps collapsed content mounted and leaves the user's toggle alone on re-render", () => {
	render(false);
	expect(details().open).toBe(false);
	expect(host.textContent).toContain("新增映射");
	act(() => {
		details().open = true;
		details().dispatchEvent(new Event("toggle"));
	});
	render(false, "b");
	expect(details().open).toBe(true);
});

it("opens when attention is needed and never closes on its own", () => {
	render(false);
	render(true);
	expect(details().open).toBe(true);
	render(false);
	expect(details().open).toBe(true);
});
