// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { PlanningScopeNavigation } from "./PlanningScopeNavigation";
import type { PlanningProjectionRow } from "./services/planningProjectionService";

let container: HTMLDivElement;
let root: Root;

beforeAll(() => {
	if (!window.matchMedia) {
		Object.defineProperty(window, "matchMedia", {
			writable: true,
			value: (query: string) => ({
				matches: false,
				media: query,
				onchange: null,
				addListener: () => {},
				removeListener: () => {},
				addEventListener: () => {},
				removeEventListener: () => {},
				dispatchEvent: () => false,
			}),
		});
	}
});

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

const category: PlanningProjectionRow = {
	id: "cat-1",
	cells: ["业务分类", "S10_PRJ", "S10业务", "—", "—", "—"],
	source: { id: "cat-1", code: "S10_PRJ", name: "S10业务", parentId: null },
};
const domain = (id: string, name: string): PlanningProjectionRow => ({
	id,
	cells: ["数据域", id, name, "S10业务", "—", "—"],
	source: { id, code: id, name, parentId: "cat-1" },
});
const rows = [category, domain("PATENT", "专利域"), domain("FINANCE", "财务管理域")];

async function render(props: Partial<Parameters<typeof PlanningScopeNavigation>[0]> = {}) {
	const onChange = vi.fn();
	const onEditCategory = vi.fn();
	await act(async () =>
		root.render(
			<MemoryRouter>
				<PlanningScopeNavigation
					view="business-domains"
					rows={rows}
					value=""
					onChange={onChange}
					onEditCategory={onEditCategory}
					{...props}
				/>
			</MemoryRouter>,
		),
	);
	return { onChange, onEditCategory };
}

describe("PlanningScopeNavigation", () => {
	it("lists business categories in a table with an edit icon instead of a text link", async () => {
		await render();
		const nav = container.querySelector('nav[aria-label="业务分类导航"]');
		const headers = [...(nav?.querySelectorAll("thead th") ?? [])].map((th) => th.textContent?.trim());
		expect(headers).toEqual(["分类名称", "编码", "数据域", "操作"]);
		const row = nav?.querySelector('[data-row-key="cat-1"]');
		expect([...(row?.querySelectorAll("td") ?? [])].slice(0, 3).map((td) => td.textContent)).toEqual([
			"S10业务",
			"S10_PRJ",
			"2",
		]);
		expect(container.textContent).not.toContain("维护分类");
		const edit = row?.querySelector('button[aria-label="编辑分类 S10业务"]');
		expect(edit?.querySelector("svg")).not.toBeNull();
	});

	it("selects a category by row and edits it without changing the selection", async () => {
		const { onChange, onEditCategory } = await render();
		const row = container.querySelector<HTMLElement>('[data-row-key="cat-1"]');
		await act(async () => row?.click());
		expect(onChange).toHaveBeenCalledWith("cat-1");

		onChange.mockClear();
		const edit = row?.querySelector<HTMLButtonElement>('button[aria-label="编辑分类 S10业务"]');
		await act(async () => edit?.click());
		expect(onEditCategory).toHaveBeenCalledWith(category);
		expect(onChange).not.toHaveBeenCalled();
	});

	it("marks the selected category and offers a view icon to read-only users", async () => {
		const { onChange } = await render({ value: "cat-1", canMaintain: false });
		expect(container.querySelector('[data-row-key="cat-1"]')?.classList.contains("selected")).toBe(true);
		expect(container.querySelector('button[aria-label="查看分类 S10业务"]')).not.toBeNull();
		const all = [...container.querySelectorAll("button")].find((button) => button.textContent?.includes("全部数据域"));
		await act(async () => all?.click());
		expect(onChange).toHaveBeenCalledWith("");
	});

	it("shows an empty hint when no category exists", async () => {
		await render({ rows: [] });
		expect(container.textContent).toContain("暂无业务分类，请先建立分类。");
	});
});
