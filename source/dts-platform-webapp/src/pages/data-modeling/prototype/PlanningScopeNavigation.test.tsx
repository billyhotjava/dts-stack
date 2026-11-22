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
	it("does not render a separate business-category sidebar for unified data domains", async () => {
		await render();
		expect(container.querySelector('nav[aria-label="业务分类导航"]')).toBeNull();
		expect(container.textContent).toBe("");
	});

	it("renders a domain scope filter for business processes", async () => {
		const processRows: PlanningProjectionRow[] = [
			{ id: "domain-1:ORDER", cells: ["ORDER", "下单", "交易域", "已确认", "—"], source: { domainId: "domain-1" } },
		];
		const { onChange } = await render({ view: "processes", rows: processRows });
		const select = container.querySelector<HTMLSelectElement>('select[aria-label="按数据域筛选业务过程"]');
		expect(select).not.toBeNull();
		expect([...(select?.options ?? [])].map((option) => option.value)).toEqual(["", "domain-1"]);
		await act(async () => {
			if (!select) return;
			select.value = "domain-1";
			select.dispatchEvent(new Event("change", { bubbles: true }));
		});
		expect(onChange).toHaveBeenCalledWith("domain-1");
	});
});
