import { expect, it } from "vitest";
import { buildScreenLinkages } from "./screenLinkages";
import type { ScreenConfig } from "./types";

it("tracks actions, data bindings and visibility rules with their page and editor tab", () => {
	const config = {
		components: [], globalVariables: [{ key: "region", label: "地区", type: "string" }],
		pages: [{ id: "overview", name: "总览", components: [{
			id: "source", name: "地区概览", type: "bar-chart", config: {},
			actions: [{ type: "set-variable", mappings: [{ variableKey: "region", sourcePath: "name" }] },
				{ type: "drill-view", drillViewId: "detail", drillViewLabel: "明细" }],
		}] }, { id: "detail", name: "明细", components: [{
			id: "table", name: "地区明细", type: "table", config: { visibilityRuleEnabled: true, visibilityVariableKey: "region" },
			dataSource: { type: "sql", sqlConfig: { query: "select 1", parameterBindings: [{ name: "region", variableKey: "region" }] } },
		}] }],
	} as ScreenConfig;
	const links = buildScreenLinkages(config);
	expect(links.map(link => [link.from.label, link.to.label, link.label, link.location.pageIndex, link.location.tab])).toEqual([
		["总览 / 地区概览", "地区", "写入变量", 0, "interaction"],
		["总览 / 地区概览", "明细", "切换视图", 0, "interaction"],
		["地区", "明细 / 地区明细", "查询参数 · region", 1, "data"],
		["地区", "明细 / 地区明细", "控制显隐", 1, "advanced"],
	]);
});
