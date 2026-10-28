// @vitest-environment jsdom
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { DATABASE_PLACEHOLDER, mergeScreenConfigs } from "../screenConfigMerge";
import type { ScreenComponent, ScreenConfig } from "../types";
import { ImportMergeDrawer, type ImportMergeDrawerProps } from "./ImportMergeDrawer";

vi.mock("./DatabaseIdPicker", () => ({
	DatabaseIdPicker: ({ onChange }: { onChange: (id: number) => void }) =>
		createElement("button", { type: "button", "data-testid": "pick-db", onClick: () => onChange(7) }, "选库"),
}));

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

const component = (id: string, patch: Partial<ScreenComponent> = {}): ScreenComponent => ({
	id,
	type: "title",
	name: id,
	x: 0,
	y: 0,
	width: 100,
	height: 40,
	zIndex: 1,
	locked: false,
	visible: true,
	config: { text: "a" },
	...patch,
});
const screen = (components: ScreenComponent[]): ScreenConfig => ({
	id: "3",
	name: "大屏",
	width: 1920,
	height: 1080,
	backgroundColor: "#000",
	components,
	globalVariables: [],
});

function render(props: Partial<ImportMergeDrawerProps> & Pick<ImportMergeDrawerProps, "result">) {
	const onConfirm = vi.fn();
	const container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	act(() =>
		root?.render(
			createElement(ImportMergeDrawer, {
				stage: "reviewing",
				fileName: "r4.json",
				local: null,
				incoming: null,
				baseInfo: {
					source: "stored",
					importId: 12,
					revision: "r3",
					importedAt: "2026-10-26T05:20:00Z",
					importedBy: "张三",
				},
				error: null,
				manualFloor: "INTERNAL",
				onPickFile: vi.fn(),
				onPickBase: vi.fn(),
				onUseNoBase: vi.fn(),
				onReload: vi.fn(),
				onCancel: vi.fn(),
				onConfirm,
				...props,
			}),
		),
	);
	return onConfirm;
}

const mergeButton = () =>
	[...document.querySelectorAll("button")].find(
		(button) => button.textContent?.replace(/\s/g, "") === "合并到草稿",
	) as HTMLButtonElement;
const text = () => document.body.textContent ?? "";
const click = (element: Element | null | undefined) => act(() => (element as HTMLElement).click());

describe("ImportMergeDrawer", () => {
	const base = screen([component("a"), component("b")]);
	const local = screen([component("a", { y: 30 }), component("b", { name: "现场名" }), component("x")]);
	const incoming = screen([
		component("a", { config: { text: "新" } }),
		component("b", { name: "新版名" }),
		component("x", { type: "table" }),
	]);
	const result = mergeScreenConfigs(base, local, incoming);

	it("shows the base, the floor and the counts, and only the items to confirm by default", () => {
		render({ result, local, incoming });
		expect(text()).toContain("底稿：上次导入 r3");
		expect(text()).toContain("合并保留本屏的人工最低密级（内部）");
		expect(text()).toContain("自动用新版 1 处 · 保留现场 1 处 · 需确认 2 处");
		expect(document.querySelector('[data-merge-key="component:b:name"]')).not.toBeNull();
		expect(document.querySelector('[data-merge-key="component:a:y"]')).toBeNull();
		click([...document.querySelectorAll("input[type=checkbox]")][0]);
		expect(document.querySelector('[data-merge-key="component:a:y"]')).not.toBeNull();
	});

	it("waits for a choice on additions without a default and for the review checkbox", () => {
		const onConfirm = render({ result, local, incoming });
		const reviewed = () => [...document.querySelectorAll("input[type=checkbox]")].at(-1);
		expect(mergeButton().disabled).toBe(true);
		expect(text()).toContain("两个都保留（现场的改用新 ID）");
		click(reviewed());
		expect(text()).toContain("还有 1 处没有选择");
		expect(mergeButton().disabled).toBe(true);

		click(document.querySelector('[data-merge-key="component:x:"] input[value="both"]'));
		expect(mergeButton().disabled).toBe(false);
		click(mergeButton());
		expect(onConfirm).toHaveBeenCalledWith({ "component:x:": "both" }, undefined);
	});

	it("needs a database for new components when the screen uses several", () => {
		const sql = (id: string, databaseId: number | string) =>
			component(id, {
				type: "table",
				dataSource: { type: "sql", sqlConfig: { databaseId, query: "q" } } as ScreenComponent["dataSource"],
			});
		const several = screen([sql("t", 1), sql("u", 2)]);
		const withNew = screen([sql("t", 1), sql("u", 2), sql("n", DATABASE_PLACEHOLDER)]);
		const onConfirm = render({ result: mergeScreenConfigs(screen([sql("t", 1), sql("u", 2)]), several, withNew) });
		expect(text()).toContain("有 1 个组件需要选择查询数据库：n");
		expect(mergeButton().disabled).toBe(true);
		click(document.querySelector('[data-testid="pick-db"]'));
		click(mergeButton());
		expect(onConfirm).toHaveBeenCalledWith({}, 7);
	});

	it("tells when there is nothing to merge and explains a missing base", () => {
		render({
			result: mergeScreenConfigs(base, base, base),
			baseInfo: { source: "none", importId: null, missing: "cleared", revision: "r3" },
		});
		expect(text()).toContain("没有需要合并的变化");
		expect(text()).toContain("上次导入 r3 的原始文件已清理。");
		expect(mergeButton().disabled).toBe(true);
	});

	it("offers a reload when the screen changed on the server", () => {
		const onReload = vi.fn();
		render({ result, error: { message: "大屏刚被修改过", reload: true }, onReload });
		click([...document.querySelectorAll("button")].find((button) => button.textContent?.includes("刷新后重新导入")));
		expect(onReload).toHaveBeenCalled();
	});
});
