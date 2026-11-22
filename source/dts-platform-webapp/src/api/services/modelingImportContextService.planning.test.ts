// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	getWarehousePlanCategories: vi.fn(),
	getWarehousePlanSources: vi.fn(),
	getDomainTree: vi.fn(),
	listDomains: vi.fn(),
	listDataMarts: vi.fn(),
	listBusinessProcessesApi: vi.fn(),
	listSubjectDomains: vi.fn(),
	listDimensionDefinitions: vi.fn(),
}));

vi.mock("../warehousePlanApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("../warehousePlanApi")>()),
	getWarehousePlanCategories: mocks.getWarehousePlanCategories,
	getWarehousePlanSources: mocks.getWarehousePlanSources,
}));
vi.mock("../dataMartApi", () => ({ listDataMarts: mocks.listDataMarts }));
vi.mock("../platformApi", () => ({ getDomainTree: mocks.getDomainTree, listDomains: mocks.listDomains }));
vi.mock("../sprint64GovernanceApi", () => ({ listBusinessProcessesApi: mocks.listBusinessProcessesApi }));
vi.mock("../subjectDomainApi", () => ({ listSubjectDomains: mocks.listSubjectDomains }));
vi.mock("../dimensionDefinitionApi", () => ({ listDimensionDefinitions: mocks.listDimensionDefinitions }));

import { loadModelingImportContext } from "./modelingImportContextService";

describe("modeling import planning context", () => {
	beforeEach(() => {
		vi.clearAllMocks();
		mocks.getWarehousePlanSources.mockResolvedValue({ bindings: [], totalPages: 1 });
		mocks.getDomainTree.mockResolvedValue([]);
		mocks.listDomains.mockResolvedValue({ content: [] });
		mocks.listDataMarts.mockResolvedValue([{ id: "mart-1", status: "CURRENT" }]);
		mocks.listSubjectDomains.mockResolvedValue([{ id: "subject-1", martId: "mart-1", status: "CURRENT" }]);
		mocks.listDimensionDefinitions.mockResolvedValue([]);
	});

	it("loads only confirmed domains and their active confirmed business processes", async () => {
		mocks.getWarehousePlanCategories.mockResolvedValue({
			value: {
				domainBindings: [
					{
						domainId: "domain-1",
						confirmationStatus: "CONFIRMED",
						resolutionStatus: "AVAILABLE",
					},
					{
						domainId: "domain-candidate",
						confirmationStatus: "CANDIDATE",
						resolutionStatus: "AVAILABLE",
					},
				],
			},
		});
		mocks.listBusinessProcessesApi.mockResolvedValue([
			{ id: "process-current", domainId: "domain-1", confirmed: true, lifecycleStatus: "ACTIVE" },
			{ id: "process-retired", domainId: "domain-1", confirmed: true, lifecycleStatus: "RETIRED" },
			{ id: "process-candidate", domainId: "domain-1", confirmed: false, lifecycleStatus: "ACTIVE" },
		]);

		const context = await loadModelingImportContext("plan-1");

		expect(mocks.listBusinessProcessesApi).toHaveBeenCalledOnce();
		expect(mocks.listBusinessProcessesApi).toHaveBeenCalledWith("domain-1");
		expect(context.domains).toHaveLength(1);
		expect(context.businessProcesses).toEqual([
			{ id: "process-current", domainId: "domain-1", confirmed: true, lifecycleStatus: "ACTIVE" },
		]);
		expect(context.dataMarts).toEqual([{ id: "mart-1", status: "CURRENT" }]);
		expect(context.subjectDomains).toEqual([{ id: "subject-1", martId: "mart-1", status: "CURRENT" }]);
	});

	it("uses active platform-global data domains instead of a stale retired-plan snapshot", async () => {
		mocks.getWarehousePlanCategories.mockResolvedValue({
			value: {
				domainBindings: [
					{
						domainId: "domain-legacy",
						confirmationStatus: "CONFIRMED",
						resolutionStatus: "AVAILABLE",
					},
				],
			},
		});
		mocks.getDomainTree.mockResolvedValue({
			data: [
				{
					id: "category-1",
					code: "INSTITUTE",
					name: "研究所业务",
					lifecycleStatus: "ACTIVE",
					children: [
						{
							id: "domain-quality",
							code: "QUALITY",
							name: "质量管理域",
							lifecycleStatus: "ACTIVE",
							parentId: "category-1",
							children: [],
						},
						{
							id: "domain-retired",
							code: "RETIRED",
							name: "已停用域",
							lifecycleStatus: "RETIRED",
							parentId: "category-1",
						},
					],
				},
			],
		});
		mocks.listBusinessProcessesApi.mockResolvedValue([]);

		const context = await loadModelingImportContext("plan-1");

		expect(context.domains).toEqual([
			{
				domainId: "category-1",
				confirmationStatus: "CONFIRMED",
				resolutionStatus: "AVAILABLE",
				name: "研究所业务",
				code: "INSTITUTE",
			},
			{
				domainId: "domain-quality",
				confirmationStatus: "CONFIRMED",
				resolutionStatus: "AVAILABLE",
				name: "质量管理域",
				code: "QUALITY",
			},
		]);
		expect(mocks.listBusinessProcessesApi).toHaveBeenCalledWith("category-1");
		expect(mocks.listBusinessProcessesApi).toHaveBeenCalledWith("domain-quality");
	});
	it("still loads the import context when dimension definitions cannot be read", async () => {
		mocks.getWarehousePlanCategories.mockResolvedValue({ value: { domainBindings: [] } });
		mocks.listBusinessProcessesApi.mockResolvedValue([]);
		mocks.listDimensionDefinitions.mockRejectedValue(new Error("403"));

		const context = await loadModelingImportContext("plan-1");

		expect(context.dataMarts).toEqual([{ id: "mart-1", status: "CURRENT" }]);
		expect(context.dimensionDefinitions).toEqual([]);
	});

	it("keeps active domains without code, falls back to listDomains, and isolates auxiliary read errors", async () => {
		mocks.getWarehousePlanCategories.mockRejectedValue(new Error("legacy categories unavailable"));
		mocks.getDomainTree.mockRejectedValue(new Error("tree unavailable"));
		mocks.listDomains.mockResolvedValue({
			content: [
				{ id: "domain-no-code", name: "无编码数据域", code: "", lifecycleStatus: "ACTIVE" },
				{ id: "domain-with-code", name: "项目域", code: "PM", lifecycleStatus: "ACTIVE" },
				{ id: "domain-archived", name: "已归档域", code: "OLD", lifecycleStatus: "ARCHIVED" },
			],
		});
		mocks.listBusinessProcessesApi.mockImplementation(async (domainId: string) => {
			if (domainId === "domain-no-code") throw new Error("process read failed");
			return [{ id: "bp-1", domainId, confirmed: true, lifecycleStatus: "ACTIVE" }];
		});

		const context = await loadModelingImportContext("plan-1");

		expect(context.domains).toEqual([
			{
				domainId: "domain-no-code",
				confirmationStatus: "CONFIRMED",
				resolutionStatus: "AVAILABLE",
				name: "无编码数据域",
			},
			{
				domainId: "domain-with-code",
				confirmationStatus: "CONFIRMED",
				resolutionStatus: "AVAILABLE",
				name: "项目域",
				code: "PM",
			},
		]);
		expect(context.businessProcesses).toEqual([
			{ id: "bp-1", domainId: "domain-with-code", confirmed: true, lifecycleStatus: "ACTIVE" },
		]);
	});
});
