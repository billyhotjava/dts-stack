// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { CardData, ScreenComponent } from "../types";
import type { ScreenThemeTokens } from "../screenThemes";

const source = vi.hoisted(() => ({ data: null as CardData | null, loading: false, error: null as string | null }));
vi.mock("../hooks/useCardDataSource", () => ({ useCardDataSource: () => source }));
vi.mock("../hooks/useDrillDown", () => ({
	useDrillDown: (dataSource: unknown) => ({ effectiveDataSource: dataSource, queryParameters: [] }),
}));
vi.mock("../hooks/useSharedStore", () => ({
	useSharedStore: () => ({ getValue: () => undefined, setValue: () => undefined }),
}));
vi.mock("../hooks/useContainerFontSize", () => ({ useContainerFontSize: () => 20 }));
const { useComponentData } = await import("./DataLayer");
const { NumberCardBasic } = await import("./basic/ResponsiveText");
globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const theme = {
	textPrimary: "#fff",
	numberCard: { titleColor: "#fff", valueColor: "#fff", background: "#000" },
} as ScreenThemeTokens;
describe("dynamic number card values (S10DC-189)", () => {
	let root: Root;
	let container: HTMLDivElement;
	let latest: Record<string, unknown>;
	const component = (config = {}, type = "sql") =>
		({
			id: "completion",
			type: "number-card",
			config: { title: "节点完成率（含周期外完成）", value: 67.5, suffix: "%", ...config },
			dataSource: { type, sourceType: type },
		}) as ScreenComponent;
	function Probe({ card }: { card: ScreenComponent }) {
		latest = useComponentData(card, "preview", { values: {} }).effectiveConfig;
		return <NumberCardBasic c={latest} t={theme} />;
	}
	async function render(config = {}, type = "sql") {
		await act(async () => root.render(<Probe card={component(config, type)} />));
		return container.textContent;
	}
	beforeEach(() => {
		source.data = null;
		source.loading = false;
		source.error = null;
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
	});
	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
	});
	it("collapses a cleared static title and honors zero border and radius", async () => {
		expect(await render({ title: "", borderWidth: 0, borderRadius: 0 }, "static")).toBe("67.5%");
		const card = container.firstElementChild as HTMLElement;
		expect(card.childElementCount).toBe(1);
		expect(card.style.borderWidth).toBe("0px");
		expect(card.style.borderRadius).toMatch(/^0(px)?$/);
	});
	it.each(["sql", "api", "card", "dataset", "metric"])(
		"does not present a template value before %s returns",
		async (type) => {
			expect(await render({}, type)).toContain("未取数");
			expect(latest!.value).toBeNull();
			expect(container.textContent).not.toContain("67.5");
			expect(container.textContent).not.toContain("NaN");
			expect(container.textContent).not.toContain("%");
		},
	);
	it("shows loading rather than a stale value and recovers to a genuine zero", async () => {
		source.data = { cols: [{ name: "rate", base_type: "type/Float" }], rows: [[50]] };
		expect(await render()).toContain("50%");
		source.loading = true;
		expect(await render()).toContain("加载中");
		source.loading = false;
		source.data.rows = [[0]];
		expect(await render()).toContain("0%");
	});
	it("shows query failures rather than the previous successful value", async () => {
		source.data = { cols: [{ name: "rate", base_type: "type/Float" }], rows: [[50]] };
		source.error = "relation does not exist";
		expect(await render()).toContain("查询失败");
		expect(container.textContent).not.toContain("50%");
	});
	it.each([null, "", " ", "invalid", Infinity])("does not convert %s into a reported zero", async (value) => {
		source.data = { cols: [{ name: "rate", base_type: "type/Float" }], rows: [[value]] };
		expect(await render({ valueField: "rate" })).toContain("暂无数据");
		expect(latest!.value).toBeNull();
	});
	it.each([
		{ cols: [], rows: [] },
		{ cols: [{ name: "rate", base_type: "type/Float" }], rows: [] },
	])("shows empty query results explicitly", async (data) => {
		source.data = data;
		expect(await render()).toContain("暂无数据");
	});
	it("does not use inline sample rows as a SQL result", async () => {
		expect(await render({ header: ["rate"], data: [["99"]] })).toContain("未取数");
	});
	it("keeps static and deliberately manual values", async () => {
		expect(await render({}, "static")).toContain("67.5%");
		source.error = "ignored for manual values";
		expect(await render({ valueSourceMode: "manual" })).toContain("67.5%");
	});
	it("uses the mapped numeric column and preserves display settings", async () => {
		source.data = {
			cols: [
				{ name: "other", base_type: "type/Text" },
				{ name: "rate", base_type: "type/Float" },
			],
			rows: [["ignored", 25]],
		};
		expect(await render({ valueField: "rate", precision: 2 })).toContain("25%");
		expect(latest!.precision).toBe(2);
		expect(latest!.title).toBe("节点完成率（含周期外完成）");
	});
	it("does not turn an entirely empty explicit measure into zero", async () => {
		source.data = { cols: [{ name: "rate", base_type: "type/Float" }], rows: [[null]] };
		expect(await render({ _fieldMapping: { measures: ["rate"], aggregation: "sum" } })).toContain("暂无数据");
	});

	it("uses the first result when a legacy valueField is absent", async () => {
		source.data = { cols: [{ name: "rate", base_type: "type/Float" }], rows: [[25], [null]] };
		expect(await render({ valueField: "old_rate" })).toContain("25%");
	});
	it("falls back to automatic mapping after an obsolete explicit measure", async () => {
		source.data = {
			cols: [
				{ name: "label", base_type: "type/Text" },
				{ name: "rate", base_type: "type/Float" },
			],
			rows: [["ignored", 25]],
		};
		expect(await render({ valueField: "rate", _fieldMapping: { measures: ["old_rate"] } })).toContain("25%");
	});
});
