// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { normalizePlanningCatalogDomains } from "./planningCatalogDomainService";

describe("normalizePlanningCatalogDomains", () => {
	it("keeps stable ids and parent relationships for planning writes", () => {
		expect(
			normalizePlanningCatalogDomains([
				{
					id: "category-1",
					code: "FINANCE",
					name: "财务管理",
					lifecycleStatus: "ACTIVE",
					children: [
						{
							id: "domain-1",
							code: "FIN",
							name: "财务域",
							lifecycleStatus: "ACTIVE",
							description: "财务分析数据域",
						},
					],
				},
			]),
		).toEqual([
			{
				id: "category-1",
				code: "FINANCE",
				name: "财务管理",
				owner: "",
				description: "",
				parentId: null,
				parentCode: null,
			},
			{
				id: "domain-1",
				code: "FIN",
				name: "财务域",
				owner: "",
				description: "财务分析数据域",
				parentId: "category-1",
				parentCode: "FINANCE",
			},
		]);
	});
	it("excludes archived domains while preserving an active child's actual parent", () => {
		const domains = normalizePlanningCatalogDomains([{
			id: "legacy-root", code: "OLD", name: "旧版分类", lifecycleStatus: "ARCHIVED",
			children: [{
				id: "current-child", code: "NEW", name: "新版子域", lifecycleStatus: "ACTIVE",
			}],
		}, {
			id: "current-root", code: "CURRENT", name: "新版分类", lifecycleStatus: "ACTIVE",
		}]);

		expect(domains.map(({ id, parentId, parentCode }) => ({ id, parentId, parentCode }))).toEqual([
			{ id: "current-child", parentId: "legacy-root", parentCode: "OLD" },
			{ id: "current-root", parentId: null, parentCode: null },
		]);
	});

	it("does not treat unknown lifecycle as an active candidate", () => {
		expect(normalizePlanningCatalogDomains([
			{ id: "unknown", code: "UNKNOWN", name: "未确认来源" },
			{ id: "invalid", code: "INVALID", name: "无效状态", lifecycleStatus: "DRAFT" },
		])).toEqual([]);
	});

	it("includes uncoded active records only for the management list", () => {
		const tree = [
			{
				id: "legacy-root",
				code: null,
				name: "设备域",
				lifecycleStatus: "ACTIVE",
				children: [{ id: "legacy-child", code: "  ", name: "设备采购域", lifecycleStatus: "ACTIVE" }],
			},
			{ id: "coded", code: "FINANCE", name: "财务管理域", lifecycleStatus: "ACTIVE" },
			{ id: "archived", code: null, name: "旧项目域", lifecycleStatus: "ARCHIVED" },
		];

		expect(normalizePlanningCatalogDomains(tree).map(({ id }) => id)).toEqual(["coded"]);
		const managementRows = normalizePlanningCatalogDomains(tree, { includeUncoded: true });
		expect(managementRows.map(({ id, code, parentId }) => ({ id, code, parentId }))).toEqual([
			{ id: "legacy-root", code: "", parentId: null },
			{ id: "legacy-child", code: "", parentId: "legacy-root" },
			{ id: "coded", code: "FINANCE", parentId: null },
		]);
	});
});
