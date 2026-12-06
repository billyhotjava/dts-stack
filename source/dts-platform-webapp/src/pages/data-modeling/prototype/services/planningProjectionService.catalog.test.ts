// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	apiGet: vi.fn(),
	listDataMarts: vi.fn(),
	listBusinessProcessesApi: vi.fn(),
	listPlanningCatalogDomains: vi.fn(),
	listSubjectDomains: vi.fn(),
	listWarehouseLayers: vi.fn(),
	resolveDirectoryUser: vi.fn(),
}));

vi.mock("@/api/apiClient", () => ({ default: { get: mocks.apiGet } }));
vi.mock("@/api/dataMartApi", () => ({ listDataMarts: mocks.listDataMarts }));
vi.mock("@/api/modelSpecApi", () => ({ listModelSpecs: vi.fn() }));
vi.mock("@/api/services/modelingOverviewFactService", () => ({
	listIndicatorsForModelingOverview: vi.fn(),
	listStandardsForModelingOverview: vi.fn(),
}));
vi.mock("@/api/sprint64GovernanceApi", () => ({
	listBusinessProcessesApi: mocks.listBusinessProcessesApi,
}));
vi.mock("@/api/subjectDomainApi", () => ({
	listSubjectDomains: mocks.listSubjectDomains,
}));
vi.mock("@/api/warehouseLayerApi", () => ({
	listWarehouseLayers: mocks.listWarehouseLayers,
}));
vi.mock("@/api/services/userDirectoryService", () => ({
	resolveDirectoryUser: mocks.resolveDirectoryUser,
}));
vi.mock("./planningCatalogDomainService", () => ({
	listPlanningCatalogDomains: mocks.listPlanningCatalogDomains,
}));

import type { WarehouseLayerView } from "@/api/warehouseLayerApi";
import { loadPlanningProjection } from "./planningProjectionService";

const builtinDwd: WarehouseLayerView = {
	code: "DWD",
	name: "明细事实 / 维度层",
	systemLayerCode: "DWD",
	layerGroup: "COMMON",
	modelTypes: ["DIMENSION", "FACT"],
	kind: "DETAIL",
	responsibility: "业务明细",
	namingPrefixes: ["dwd_"],
	optional: false,
	builtin: true,
	deletable: false,
	disabledReason: "平台内置分层不可删除",
};

const customFinDetail: WarehouseLayerView = {
	code: "FIN_DETAIL",
	name: "财务明细层",
	systemLayerCode: "DWD",
	layerGroup: "COMMON",
	modelTypes: ["DIMENSION", "FACT"],
	kind: "DETAIL",
	responsibility: "财务域明细",
	namingPrefixes: ["fin_dwd_"],
	optional: false,
	builtin: false,
	deletable: true,
	disabledReason: null,
};

describe("loadPlanningProjection catalog writes", () => {
	beforeEach(() => {
		vi.clearAllMocks();
	});

	it("does not project an unrelated owner into the modeling-space page", async () => {
		const projection = await loadPlanningProjection("spaces");

		expect(projection.rows).toEqual([]);
		expect(projection.readOnlyReason).toContain("暂未配置建模空间");
	});

	it("shows uncoded management rows and looks up parents by id", async () => {
		mocks.listPlanningCatalogDomains.mockResolvedValue([
			{ id: "device", code: "", name: "设备域", parentId: null, parentCode: null },
			{ id: "project", code: "", name: "项目域", parentId: null, parentCode: null },
			{ id: "procurement", code: "PROC", name: "采购域", parentId: "device", parentCode: null },
		]);

		const projection = await loadPlanningProjection("business-domains", { includeUncodedDomains: true });

		expect(mocks.listPlanningCatalogDomains).toHaveBeenCalledWith({ includeUncoded: true });
		expect(projection.rows.map(({ id, cells }) => [id, ...cells.slice(0, 3)])).toEqual([
			["device", "未设置", "设备域", "—"],
			["project", "未设置", "项目域", "—"],
			["procurement", "PROC", "采购域", "设备域"],
		]);
	});

	it("uses the stable domain id instead of the display code for business-process APIs", async () => {
		mocks.listPlanningCatalogDomains.mockResolvedValue([
			{ id: "category-1", code: "FINANCE", name: "财务管理", parentId: null },
			{ id: "domain-uuid", code: "FIN", name: "财务域", parentId: "category-1" },
		]);
		mocks.listBusinessProcessesApi.mockImplementation(async (domainId: string) =>
			domainId === "domain-uuid"
				? [{ domainId: "domain-uuid", processId: "BUDGET", name: "预算管理", confirmed: true }]
				: [],
		);

		const projection = await loadPlanningProjection("processes");

		expect(mocks.listBusinessProcessesApi).toHaveBeenCalledWith("category-1");
		expect(mocks.listBusinessProcessesApi).toHaveBeenCalledWith("domain-uuid");
		expect(projection.rows[0]?.id).toBe("domain-uuid:BUDGET");
	});

	it("keeps the data-mart list window within the backend contract", async () => {
		mocks.listDataMarts.mockResolvedValue([]);
		mocks.listPlanningCatalogDomains.mockResolvedValue([]);

		await loadPlanningProjection("marts");

		expect(mocks.listDataMarts).toHaveBeenCalledWith({ limit: 100 });
	});

	it("projects subject domains from /tree with their data-mart names and >100 nested nodes without truncation", async () => {
		const extraChildren = Array.from({ length: 105 }, (_, index) => ({
			id: `subject-child-${index + 1}`,
			code: `CHILD_${index + 1}`,
			name: `子主题${index + 1}`,
			purpose: null,
			martId: "mart-1",
			parentId: "subject-1",
			nodeType: "ANALYSIS_SUBJECT",
			status: "CURRENT",
			revision: 1,
			checksum: "c",
			createdAt: "2026-08-06T12:00:00Z",
			updatedAt: "2026-08-06T12:00:00Z",
			depth: 1,
			children: [],
		}));
		mocks.apiGet.mockResolvedValue([
			{
				id: "subject-1",
				code: "BUDGET_COCKPIT",
				name: "预算驾驶舱",
				purpose: "预算分析主题",
				martId: "mart-1",
				parentId: null,
				nodeType: "SUBJECT_DOMAIN",
				status: "CURRENT",
				revision: 1,
				checksum: "c",
				createdAt: "2026-08-06T12:00:00Z",
				updatedAt: "2026-08-06T12:00:00Z",
				depth: 0,
				children: extraChildren,
			},
		]);
		mocks.listDataMarts.mockResolvedValue([
			{
				id: "mart-1",
				code: "FINANCE_MART",
				name: "财务分析集市",
				purpose: "财务分析",
				ownerId: "owner-1",
				businessCategoryIds: ["category-1"],
				status: "CURRENT",
				revision: 1,
				checksum: "c",
				usageCount: 0,
				createdAt: "2026-08-06T12:00:00Z",
				updatedAt: "2026-08-06T12:00:00Z",
			},
		]);

		const projection = await loadPlanningProjection("subjects");

		expect(mocks.apiGet).toHaveBeenCalledWith({
			url: "/modeling/subject-domains/tree",
			params: undefined,
			_skipErrorToast: true,
		});
		expect(mocks.listSubjectDomains).not.toHaveBeenCalled();
		expect(projection.headers).toEqual(["主题域编码", "主题域名称", "数据集市", "用途说明", "状态"]);
		expect(projection.rows).toHaveLength(106);
		expect(projection.rows[0]?.cells).toEqual([
			"BUDGET_COCKPIT",
			"预算驾驶舱",
			"财务分析集市",
			"预算分析主题",
			"已确认",
		]);
		expect(projection.rows[105]?.id).toBe("subject-child-105");
	});

	it("shows data-mart owners by directory name and statuses in Chinese", async () => {
		const mart = (id: string, ownerId: string, status: string) => ({
			id,
			code: id.toUpperCase(),
			name: `集市${id}`,
			purpose: "用途",
			ownerId,
			businessCategoryIds: ["category-1"],
			status,
			revision: 1,
			checksum: "c",
			usageCount: 0,
			createdAt: "2026-08-06T12:00:00Z",
			updatedAt: "2026-08-06T12:00:00Z",
		});
		mocks.listDataMarts.mockResolvedValue([
			mart("m1", "ee6635f2-2f0d-476b-b8c0-061dd77f7177", "DRAFT"),
			mart("m2", "ee6635f2-2f0d-476b-b8c0-061dd77f7177", "CURRENT"),
			mart("m3", "0badf00d-0000-0000-0000-000000000000", "RETIRED"),
		]);
		mocks.listPlanningCatalogDomains.mockResolvedValue([
			{ id: "category-1", code: "FIN", name: "财务", parentId: null },
		]);
		mocks.resolveDirectoryUser.mockImplementation(async (id: string) =>
			id.startsWith("ee66") ? { id, username: "xiezm", displayName: "谢志明" } : undefined,
		);

		const projection = await loadPlanningProjection("marts");

		expect(mocks.resolveDirectoryUser).toHaveBeenCalledTimes(2);
		expect(projection.rows.map((row) => row.cells.slice(3))).toEqual([
			["谢志明（xiezm）", "草稿"],
			["谢志明（xiezm）", "已确认"],
			["未识别人员（0badf00d）", "已退役"],
		]);
	});

	it("projects built-in and custom layers as maintainable catalog rows", async () => {
		mocks.listWarehouseLayers.mockResolvedValue([builtinDwd, customFinDetail]);

		const projection = await loadPlanningProjection("layers");

		expect(projection.readOnlyReason).toBeNull();
		expect(projection.headers).toEqual([
			"分层编码",
			"分层名称",
			"分层归属",
			"所属系统类型",
			"模型类型",
			"加工责任",
			"命名前缀",
			"来源",
		]);
		expect(projection.rows.map((row) => row.id)).toEqual(["DWD", "FIN_DETAIL"]);
		expect(projection.rows.map((row) => row.cells[2])).toEqual(["公共层", "公共层"]);
		expect(projection.rows.map((row) => row.cells[4])).toEqual(["维度、明细表", "维度、明细表"]);
		expect(projection.rows.map((row) => row.cells[7])).toEqual(["系统", "自定义"]);
		expect(projection.rows[1]?.source).toEqual(customFinDetail);
	});
});
