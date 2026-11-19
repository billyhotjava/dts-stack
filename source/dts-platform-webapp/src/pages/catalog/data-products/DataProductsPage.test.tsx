// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { DataProductDetail, DataProductSummary } from "@/api/platformApi";
import { ExternalAppsApiError } from "@/pages/services/external-apps/externalAppsApi";

const listDataProducts = vi.fn();
const getDataProduct = vi.fn();
const publishDataProduct = vi.fn();
const apiUsage = vi.fn();
const checkDataProduct = vi.fn();
const listCatalogAssetsV2 = vi.fn();
const updateDataProduct = vi.fn();
vi.mock("@/api/catalogTagsApi", async (original) => ({
	...(await original<typeof import("@/api/catalogTagsApi")>()),
	listTagCategories: async () => [],
	listAllEnabledCatalogTags: async () => [],
}));

vi.mock("@/api/platformApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("@/api/platformApi")>();
	return {
		...actual,
		listDataProducts: (...args: unknown[]) => listDataProducts(...args),
		getDataProduct: (...args: unknown[]) => getDataProduct(...args),
		checkDataProduct: (...args: unknown[]) => checkDataProduct(...args),
		listCatalogAssetsV2: (...args: unknown[]) => listCatalogAssetsV2(...args),
		updateDataProduct: (...args: unknown[]) => updateDataProduct(...args),
		listIndicators: async () => ({ content: [] }),
		listDomains: async () => ({ content: [] }),
		publishDataProduct: (...args: unknown[]) => publishDataProduct(...args),
	};
});
vi.mock("@/api/services/deptService", () => ({
	listDepartments: () => Promise.resolve([{ code: "D001", nameZh: "财务处" }]),
}));
vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: vi.fn() }) }));
vi.mock("@/pages/services/external-apps/externalAppsApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("@/pages/services/external-apps/externalAppsApi")>();
	return {
		...actual,
		externalAppsApi: { ...actual.externalAppsApi, apiUsage: (...args: unknown[]) => apiUsage(...args) },
	};
});

const { default: DataProductsPage } = await import("../DataProductsPage");

const flush = async () => {
	await act(async () => {
		await new Promise((resolve) => setTimeout(resolve, 0));
	});
};

const row = (overrides: Partial<DataProductSummary>): DataProductSummary => ({
	id: "p1",
	code: "contract_product",
	name: "合同数据产品",
	ownerDept: "D001",
	classification: null,
	status: "DRAFT",
	assetCount: 1,
	indicatorCount: 0,
	...overrides,
});

const DETAIL: DataProductDetail = {
	product: row({ status: "PUBLISHED" }),
	assets: [
		{
			id: "a1",
			assetType: "DATASET",
			name: "合同表",
			warehouseLayer: "DWS",
			classification: "INTERNAL",
			available: true,
		},
		{ id: "a2", assetType: "DATASET", available: false },
	],
	indicators: [],
	memberMaxLevel: "INTERNAL",
	apis: [
		{
			id: "api1",
			code: "contract.subjects",
			name: "合同主体",
			status: "PUBLISHED",
			classification: "INTERNAL",
			externalPath: "/openapi/data/v1/contract.subjects",
			datasetName: "合同表",
		},
	],
};

const buttonByText = (text: string, scope: ParentNode = document) =>
	Array.from(scope.querySelectorAll("button")).find((b) => b.textContent?.replace(/\s/g, "") === text) as
		| HTMLButtonElement
		| undefined;

describe("DataProductsPage", () => {
	let container: HTMLDivElement;
	let root: Root;

	beforeAll(() => {
		(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
		Object.defineProperty(window, "matchMedia", {
			writable: true,
			value: vi.fn().mockImplementation((query: string) => ({
				matches: false,
				media: query,
				onchange: null,
				addListener: vi.fn(),
				removeListener: vi.fn(),
				addEventListener: vi.fn(),
				removeEventListener: vi.fn(),
				dispatchEvent: vi.fn(),
			})),
		});
	});

	beforeEach(() => {
		for (const fn of [
			listDataProducts,
			getDataProduct,
			publishDataProduct,
			apiUsage,
			listCatalogAssetsV2,
			updateDataProduct,
			checkDataProduct,
		])
			fn.mockReset();
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
	});

	afterEach(() => {
		act(() => root.unmount());
		container.remove();
		document.body.innerHTML = "";
	});

	const render = async (rows: DataProductSummary[]) => {
		listDataProducts.mockResolvedValue({ content: rows, total: rows.length });
		act(() => root.render(<DataProductsPage />));
		await flush();
		await flush();
	};

	it("shows readable labels and only allows publishing with a member asset", async () => {
		await render([row({ id: "p1" }), row({ id: "p2", name: "空产品", code: "empty", assetCount: 0 })]);

		const text = document.body.textContent ?? "";
		expect(text).toContain("财务处");
		expect(text).toContain("未设置");
		expect(text).not.toMatch(/BUILDING|PRIVATE|INTERNAL/);
		const publishButtons = Array.from(document.querySelectorAll("button")).filter(
			(b) => b.textContent?.replace(/\s/g, "") === "发布",
		);
		expect(publishButtons).toHaveLength(2);
		expect(publishButtons[0].disabled).toBe(false);
		expect(publishButtons[1].disabled).toBe(true);

		checkDataProduct.mockResolvedValue([{ member: "a1", code: "pack.orders", fields: ["id"], sortColumn: "id" }]);
		publishDataProduct.mockResolvedValue(DETAIL);
		act(() => publishButtons[0].click());
		await flush();
		const confirm = buttonByText("发布", document.querySelector(".ant-modal") ?? document.body);
		act(() => confirm?.click());
		await flush();
		expect(publishDataProduct).toHaveBeenCalledWith("p1");
	});

	it("blocks publication and shows the reason for each failing member", async () => {
		checkDataProduct.mockResolvedValue([
			{ member: "a1", memberName: "订单明细", code: "pack.orders", reason: "接口编码重名", fields: [] },
		]);
		await render([row({})]);
		act(() => buttonByText("发布")?.click());
		await flush();
		const modal = document.querySelector(".ant-modal")!;
		expect(modal.textContent).toContain("订单明细");
		expect(modal.textContent).toContain("接口编码重名");
		expect(buttonByText("发布", modal)?.disabled).toBe(true);
		expect(publishDataProduct).not.toHaveBeenCalled();
	});

	it("keeps the reason visible and disables confirmation when the check request fails", async () => {
		checkDataProduct.mockRejectedValue(new Error("成员目录暂不可用"));
		await render([row({})]);
		act(() => buttonByText("发布")?.click());
		await flush();
		const modal = document.querySelector(".ant-modal")!;
		expect(modal.textContent).toContain("成员目录暂不可用");
		expect(buttonByText("发布", modal)?.disabled).toBe(true);
		expect(publishDataProduct).not.toHaveBeenCalled();
	});

	it("adds all pages of filtered assets and keeps previous members", async () => {
		getDataProduct.mockResolvedValue(DETAIL);
		updateDataProduct.mockResolvedValue(DETAIL);
		listCatalogAssetsV2.mockImplementation(async ({ page, size }) =>
			size === 100
				? { content: [{ id: page === 0 ? "a2" : "a3", displayName: "成员" }], total: 2 }
				: { content: [], total: 0 },
		);
		await render([row({})]);
		act(() => buttonByText("编辑")?.click());
		await flush();
		act(() => buttonByText("全选当前筛选结果")?.click());
		await flush();
		act(() => buttonByText("保存")?.click());
		await flush();
		expect(updateDataProduct).toHaveBeenCalledWith("p1", expect.objectContaining({ assetIds: ["a1", "a2", "a3"] }));
	});

	it("detail lists unavailable members and the data APIs, and says when grants are admin-only", async () => {
		getDataProduct.mockResolvedValue(DETAIL);
		apiUsage.mockRejectedValue(new ExternalAppsApiError("forbidden", "no"));
		await render([row({ status: "PUBLISHED" })]);

		act(() => buttonByText("详情")?.click());
		await flush();
		const tab = (name: string) =>
			Array.from(document.querySelectorAll('[role="tab"]')).find((el) =>
				el.textContent?.startsWith(name),
			) as HTMLElement;
		act(() => tab("成员").click());
		await flush();
		expect(document.body.textContent).toContain("已删除或无权查看的资产");

		act(() => tab("对外接口").click());
		await flush();
		expect(apiUsage).toHaveBeenCalledWith(["data.contract.subjects"]);
		expect(document.body.textContent).toContain("/openapi/data/v1/contract.subjects");
		expect(document.body.textContent).toContain("授权和调用情况仅所级管理员可见");
	});
});
