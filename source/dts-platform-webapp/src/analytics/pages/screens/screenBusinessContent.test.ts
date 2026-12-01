// @vitest-environment node
import { readFileSync } from "node:fs";
import { expect, it } from "vitest";
import { buildScreenPayload, normalizeScreenConfig, validateScreenPayload } from "./screenSpec";

interface BusinessComponent {
	id: string;
	name: string;
	config: Record<string, unknown>;
	dataSource?: {
		sqlConfig?: { query: string; skipCache?: boolean; parameterBindings: Array<{ name: string; variableKey: string }> };
	};
}
interface BusinessScreen {
	components: BusinessComponent[];
	globalVariables: Array<{ key: string; label: string }>;
}

const worklogRoot = new URL("../../../../../../worklog/", import.meta.url);
const screenPaths = {
	risk: "v2.2.4/s10/datagovernance/05-applications/eqp/current/gpmc-eqp-risk-20261026.json",
	budget: "v2.2.3/s10/datagovernance/05-applications/finance/current/s10-fin-budget-execution.json",
	personal: "v2.2.3/s10/datagovernance/05-applications/finance/current/s10-fin-personal-balance.json",
	research: "v2.2.3/s10/datagovernance/05-applications/finance/current/s10-fin-research-fund.json",
};
const loadBusinessScreen = (path: string): BusinessScreen =>
	JSON.parse(readFileSync(new URL(path, worklogRoot), "utf8"));
const findBusinessComponent = (screen: BusinessScreen, id: string): BusinessComponent => {
	const result = screen.components.find((component) => component.id === id);
	if (!result) throw new Error(`Missing business component: ${id}`);
	return result;
};

const businessQuery = (component: BusinessComponent): string => {
	const query = component.dataSource?.sqlConfig?.query;
	if (typeof query !== "string") throw new Error("Expected an SQL-backed business component");
	return query;
};

it("filters every equipment risk consumer by the project device code", () => {
	const screen = loadBusinessScreen(screenPaths.risk);
	const filter = findBusinessComponent(screen, "risk-filter-root");
	expect(filter.name).toBe("项目编码");
	expect(filter.config.label).toBe("项目编码");
	expect(filter.config.variableKey).toBe("rootDeviceNo");
	expect(filter.dataSource?.sqlConfig?.query).toMatch(/device_no AS label, device_no AS value/);
	const consumers = screen.components.filter((component) =>
		component.dataSource?.sqlConfig?.parameterBindings.some((binding) => binding.variableKey === "rootDeviceNo"),
	);
	expect(consumers).toHaveLength(11);
	for (const consumer of consumers) {
		expect(consumer.dataSource?.sqlConfig?.query).toMatch(/\bdevice_no\s*=\s*\{\{rootDeviceNo\}\}/);
		expect(consumer.dataSource?.sqlConfig?.query).not.toMatch(/root_task_no\s*=/);
		expect(JSON.stringify(consumer.config)).not.toContain("受一级设备");
	}
});

it("aggregates both monthly risk events from the device-filterable fact without adding a completion filter", () => {
	const query = businessQuery(findBusinessComponent(loadBusinessScreen(screenPaths.risk), "risk-trend-bar"));
	expect(query).toContain("public.biz_dwd_eqp_risk");
	expect(query).not.toContain("biz_dws_eqp_risk_monthly");
	expect(query).toContain("control_month");
	expect(query).toContain("actual_month");
	expect(query).toMatch(/UNION ALL/i);
	expect(query).toContain("status_code = 'OVERDUE'");
	expect(query).not.toContain("doneGroup");
});

it("queries the warehouse day without result caching for every date-sensitive equipment risk component", () => {
	const screen = loadBusinessScreen(screenPaths.risk);
	const dateSensitive = screen.components.filter((component) => component.dataSource?.sqlConfig?.skipCache === true);
	expect(dateSensitive.map((component) => component.id)).toEqual([
		"risk-kpi-overdue",
		"risk-kpi-due",
		"risk-category-bar",
		"risk-level-bar",
		"risk-dept-bar",
		"risk-detail-table",
		"risk-trend-bar",
	]);
	for (const component of dateSensitive) {
		expect(businessQuery(component)).toMatch(/\bCURRENT_DATE\b/i);
	}
});

it("shows procurement and book cost instead of execution rate only in the finance budget detail", () => {
	const component = findBusinessComponent(loadBusinessScreen(screenPaths.budget), "fb-detail-table");
	const columns = component.config.columns as Array<{ source: string; alias: string }>;
	expect(columns.map((column) => column.source)).toEqual([
		"项目号",
		"预算编号",
		"采购名称",
		"科室",
		"预算金额(万)",
		"账面成本(万)",
	]);
	expect(businessQuery(component)).toContain('d.budget_content AS "采购名称"');
	expect(businessQuery(component)).toContain("d.book_cost");
	expect(businessQuery(component)).not.toContain("execution_rate");
	expect(businessQuery(component)).not.toMatch(/\/\s*10000/);
});

it("removes only the two personal detail display columns while retaining financial review inputs", () => {
	const component = findBusinessComponent(loadBusinessScreen(screenPaths.personal), "fp-detail-table");
	const columns = component.config.columns as Array<{ source: string; width: number }>;
	expect(columns.map((column) => column.source)).toEqual(["职工姓名", "部门名称", "净余额(元)", "财务关注"]);
	expect(columns.reduce((sum, column) => sum + column.width, 0)).toBe(100);
	const query = businessQuery(component);
	expect(query).not.toContain('AS "借方余额(元)"');
	expect(query).not.toContain('AS "贷方余额(元)"');
	expect(query).toContain("SUM(d.debit_balance)");
	expect(query).toContain("SUM(d.credit_balance)");
	expect(query).toContain("元，可核对抵扣");
	expect(query).not.toMatch(/\/\s*10000/);
	const chart = findBusinessComponent(loadBusinessScreen(screenPaths.personal), "fp-chart-dept");
	expect(chart.config.series).toHaveLength(3);
});

it.each([
	["fr-kpi-total", 1],
	["fr-kpi-spent", 1],
	["fr-kpi-remaining", 1],
	["fr-kpi-arrears", 1],
	["fr-kpi-received", 1],
	["fr-kpi-pending", 1],
	["fr-chart-major", 3],
	["fr-arrears-table", 1],
	["fr-active-table", 5],
] as const)("converts only the %s research amount outputs from yuan to ten thousand yuan once", (id, amountCount) => {
	const component = findBusinessComponent(loadBusinessScreen(screenPaths.research), id);
	const query = businessQuery(component);
	expect(query.match(/\/\s*10000\b/g)).toHaveLength(amountCount);
	if (id.startsWith("fr-kpi-")) {
		expect(component.config.precision).toBe(2);
		expect(query).toMatch(/^SELECT ROUND\(/);
		expect(query).toContain("/ 10000, 2) AS value");
	}
	if (id === "fr-chart-major") {
		expect(query.match(/ROUND\(d\.\w+ \/ 10000, 2\)/g)).toHaveLength(3);
	}
	if (id.endsWith("table")) {
		expect(query.match(/TO_CHAR\(d\.\w+ \/ 10000, 'FM999,999,999,990\.00'\)/g)).toHaveLength(amountCount);
	}
});

it.each(Object.values(screenPaths))("preserves the import/save round trip for %s", (path) => {
	const input = loadBusinessScreen(path);
	const saved = buildScreenPayload(normalizeScreenConfig(input).config);
	expect(validateScreenPayload(saved).errors).toEqual([]);
	expect(buildScreenPayload(normalizeScreenConfig(saved).config)).toEqual(saved);
	expect(saved.components.map((component) => component.id)).toEqual(input.components.map((component) => component.id));
	for (let index = 0; index < input.components.length; index += 1) {
		if (input.components[index].dataSource) {
			expect(saved.components[index].dataSource?.sqlConfig).toEqual(input.components[index].dataSource?.sqlConfig);
		}
	}
});
