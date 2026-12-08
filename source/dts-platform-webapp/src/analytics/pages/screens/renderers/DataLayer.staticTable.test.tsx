import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, expect, it, vi } from "vitest";
import type { CardData, ScreenComponent } from "../types";
import { resolveBoundTableData } from "./shared/tableUtils";

const queryResult = vi.hoisted(() => ({ data: null as CardData | null, loading: false, error: null as string | null }));
vi.mock("../hooks/useCardDataSource", () => ({ useCardDataSource: () => queryResult }));
vi.mock("../hooks/useDrillDown", () => ({ useDrillDown: () => ({ queryParameters: [] }) }));
vi.mock("../hooks/useSharedStore", () => ({ useSharedStore: () => ({}) }));

const { useComponentData } = await import("./DataLayer");

const importedTable: ScreenComponent = {
	id: "fr-active-table",
	type: "table",
	name: "在研项目经费明细",
	x: 36,
	y: 727,
	width: 1324,
	height: 325,
	zIndex: 20,
	locked: false,
	visible: true,
	config: {
		columns: [
			{ source: "项目型号", alias: "项目型号", align: "left", width: "110px" },
			{ source: "总经费", alias: "总经费", align: "right", width: "120px" },
		],
		header: ["型号", "经费"],
		data: [["静态录入", "125.00"]],
		_sourceColumns: [{ name: "旧查询列", displayName: "旧查询列" }],
		_fieldMapping: { measures: ["型号"] },
		fields: ["型号"],
	},
};

function readData(component: ScreenComponent, mode: "designer" | "preview") {
	let result: ReturnType<typeof useComponentData> | undefined;
	function Probe() {
		result = useComponentData(component, mode, { values: {} });
		return null;
	}
	renderToStaticMarkup(<Probe />);
	if (!result) throw new Error("Expected the component data hook to render");
	return result;
}

afterEach(() => {
	queryResult.data = null;
	queryResult.loading = false;
	queryResult.error = null;
});

it.each(["table", "scroll-board"] as const)("renders edited inline values for an imported static %s", (type) => {
	const component = { ...importedTable, type };
	for (const mode of ["designer", "preview"] as const) {
		const { effectiveConfig } = readData(component, mode);
		const table = resolveBoundTableData(effectiveConfig);
		expect(table.header).toEqual(["项目型号", "总经费"]);
		expect(table.data).toEqual([["静态录入", "125.00"]]);
		expect(table.columnMeta[1]).toMatchObject({ align: "right", widthCss: "120px" });
	}
});

it("does not use a previous query result or error after switching a table to static", () => {
	queryResult.data = { cols: [{ name: "项目型号", base_type: "type/Text" }], rows: [["旧 SQL 值"]] };
	queryResult.loading = true;
	queryResult.error = "旧 SQL 错误";
	const result = readData({ ...importedTable, dataSource: { type: "static" } }, "preview");
	expect(result.cardData).toBeNull();
	expect(result.cardLoading).toBe(false);
	expect(result.cardError).toBeNull();
	expect(resolveBoundTableData(result.effectiveConfig).data).toEqual([["静态录入", "125.00"]]);
});

it("still binds query-backed table columns by source name", () => {
	queryResult.data = {
		cols: [
			{ name: "总经费", base_type: "type/Float" },
			{ name: "项目型号", base_type: "type/Text" },
		],
		rows: [[50, "SQL 数据"]],
	};
	const result = readData({
		...importedTable,
		config: { columns: importedTable.config.columns },
		dataSource: { type: "sql" },
	}, "preview");
	expect(resolveBoundTableData(result.effectiveConfig).data).toEqual([["SQL 数据", "50"]]);
});
