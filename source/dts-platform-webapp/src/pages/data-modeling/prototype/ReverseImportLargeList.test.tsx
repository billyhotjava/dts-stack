// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it } from "vitest";
import { CompactTable } from "@/components/table";
import { matchesImportKeyword, PAGED_FROM, useImportListPaging } from "./ReverseImportLargeList";

type Row = { key: string; name: string };

function Harness({ count }: { count: number }) {
	const rows = Array.from({ length: count }, (_, index) => ({ key: `model.pm.m${index}`, name: `模型${index}` }));
	const list = useImportListPaging<Row>(rows, (row) => [row.key, row.name]);
	return (
		<>
			{list.filter}
			<CompactTable
				columns={[{ title: "对象", key: "object", render: (_, row) => row.key }]}
				dataSource={list.rows}
				pagination={list.pagination}
				rowKey="key"
			/>
		</>
	);
}

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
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
let unmount: (() => void) | undefined;
afterEach(() => {
	act(() => unmount?.());
	document.body.innerHTML = "";
});

function render(count: number) {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	act(() => root.render(<Harness count={count} />));
	unmount = () => root.unmount();
}

const renderedRows = () => document.querySelectorAll("tbody tr.ant-table-row").length;
const filterInput = () => document.querySelector<HTMLInputElement>('input[aria-label="筛选模型"]');
const text = () => document.body.textContent || "";

function typeFilter(value: string) {
	const input = filterInput();
	const setValue = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
	if (!input || !setValue) throw new Error("filter input is not rendered");
	setValue.call(input, value);
	act(() => {
		input.dispatchEvent(new Event("input", { bubbles: true }));
	});
}

describe("import wizard large lists", () => {
	it("keeps small imports as one unpaged table without a filter", () => {
		render(PAGED_FROM);
		expect(renderedRows()).toBe(PAGED_FROM);
		expect(filterInput()).toBeNull();
	});

	it("mounts one page of a 2,000-model import and filters across all pages", () => {
		render(2000);
		expect(renderedRows()).toBe(50);
		expect(text()).toContain("共 2000 个");

		typeFilter("m1999");
		expect(renderedRows()).toBe(1);
		expect(text()).toContain("model.pm.m1999");
		expect(text()).toContain("筛选出 1 / 2000 个");
	});

	it("matches every whitespace-separated keyword, case-insensitively", () => {
		expect(matchesImportKeyword("pm  DWD", ["model.pm.orders", "dwd"])).toBe(true);
		expect(matchesImportKeyword("pm ads", ["model.pm.orders", "dwd"])).toBe(false);
		expect(matchesImportKeyword("  ", [])).toBe(true);
	});
});
