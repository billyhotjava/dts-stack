// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import type { ScreenComponent } from "../../types";
import { renderComponentConfigSection } from "./ComponentConfigSection";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

let root: Root | undefined;
afterEach(async () => {
	const mounted = root;
	root = undefined;
	if (mounted) await act(async () => mounted.unmount());
	vi.unstubAllGlobals();
	document.body.innerHTML = "";
});

it("edits the hierarchical gantt toolbar and detail legend from the style tab", async () => {
	vi.stubGlobal("matchMedia", () => ({
		matches: false,
		addListener() {},
		removeListener() {},
		addEventListener() {},
		removeEventListener() {},
		dispatchEvent: () => false,
	}));
	let component: ScreenComponent = {
		id: "gantt",
		type: "gantt-chart",
		name: "设备采购层级甘特",
		x: 0,
		y: 0,
		width: 1816,
		height: 426,
		zIndex: 1,
		locked: false,
		visible: true,
		config: { renderMode: "board-hierarchical", detailLegend: ["plan", "today"] },
	};
	const container = document.createElement("div");
	document.body.appendChild(container);
	const mounted = createRoot(container);
	root = mounted;
	const render = () =>
		mounted.render(
			renderComponentConfigSection({
				selectedComponent: component,
				hideGroups: ["advanced"],
				updateComponent: (_id, updates) => {
					component = { ...component, ...(typeof updates === "function" ? updates(component) : updates) };
					render();
				},
				isSectionCollapsed: () => false,
				toggleSection: () => undefined,
			}),
		);
	await act(async () => render());
	const header = (label: string) =>
		Array.from(container.querySelectorAll<HTMLElement>(".ant-collapse-header")).find((element) =>
			element.textContent?.includes(label),
		);
	for (const label of ["工具栏", "左侧表格", "文字", "明细弹窗"]) expect(header(label), label).toBeDefined();

	await act(async () => header("明细弹窗")?.click());
	const tags = Array.from(container.querySelectorAll(".ant-select-selection-item")).map((tag) => tag.textContent);
	expect(tags).toEqual(expect.arrayContaining(["计划", "今日"]));

	await act(async () => header("工具栏")?.click());
	const label = Array.from(container.querySelectorAll("span")).find((span) => span.textContent === "隐藏时间粒度");
	expect(label).toBeDefined();
	await act(async () => label?.parentElement?.querySelector<HTMLElement>(".ant-switch")?.click());
	expect(component.config).toMatchObject({ ganttHideZoom: true, detailLegend: ["plan", "today"] });
});
