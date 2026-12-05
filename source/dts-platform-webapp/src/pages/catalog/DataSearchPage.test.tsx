// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	listCatalogAssetsV2: vi.fn(),
	listDomains: vi.fn(),
	ledgerView: vi.fn(),
}));

vi.mock("@/api/platformApi", () => ({
	listCatalogAssetsV2: mocks.listCatalogAssetsV2,
	listDomains: mocks.listDomains,
}));
vi.mock("@/components/catalog/tags/AssetTagChips", () => ({ AssetTagChips: () => null }));
vi.mock("@/components/catalog/tags/AssetTagFilter", () => ({
	AssetTagFilter: () => <div data-testid="asset-tag-filter" />,
}));
vi.mock("@/components/empty-state", () => ({
	EmptyState: ({ title }: { title: string }) => <div>{title}</div>,
}));
vi.mock("@/components/page-header", () => ({
	PageHeader: ({ title }: { title: string }) => <h1>{title}</h1>,
}));
vi.mock("./assets/AssetLedgerView", () => ({
	AssetLedgerView: (props: any) => {
		mocks.ledgerView(props);
		return <div data-testid="asset-directory-table">{props.records.map((row: any) => row.name).join("、")}</div>;
	},
}));
vi.mock("./assets/AssetTagsWorkspace", () => ({ AssetTagsWorkspace: () => null }));

import DataSearchPage from "./DataSearchPage";

let container: HTMLDivElement;
let root: Root;

beforeAll(() => {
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
});

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	localStorage.clear();
	mocks.listDomains.mockResolvedValue({ content: [] });
	mocks.listCatalogAssetsV2.mockResolvedValue({ content: [], page: 0, size: 10, total: 0 });
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.clearAllMocks();
});

async function renderPage() {
	await act(async () => {
		root.render(
			<MemoryRouter initialEntries={["/catalog/search"]}>
				<DataSearchPage />
			</MemoryRouter>,
		);
	});
	await act(async () => Promise.resolve());
}

const EMPTY_ASSET_QUERY = {
	page: 0,
	size: 10,
	keyword: undefined,
	assetFamily: "ALL",
	domainId: undefined,
	domainUnassigned: undefined,
	type: undefined,
	classification: undefined,
	warehouseLayer: undefined,
	governanceStatus: undefined,
	matchStatus: undefined,
	unclassified: undefined,
	stale: undefined,
	eligibility: undefined,
	servingStatus: undefined,
	qualityStatus: undefined,
	tagIds: undefined,
};

describe("DataSearchPage", () => {
	it("loads the first page of all visible assets on entry", async () => {
		await renderPage();

		expect(mocks.listCatalogAssetsV2).toHaveBeenCalledWith(EMPTY_ASSET_QUERY);
	});

	it("starts empty instead of automatically applying a previously saved query", async () => {
		const savedQuery = JSON.stringify({
			keyword: "历史条件",
			domain: "domain-1",
			assetType: "TABLE",
			datasetType: "HIVE",
			classification: "SECRET",
			warehouseLayer: "DWD",
		});
		localStorage.setItem("catalog.search.form.v1", savedQuery);

		await renderPage();

		expect(mocks.listCatalogAssetsV2).toHaveBeenCalledWith(EMPTY_ASSET_QUERY);
		expect(localStorage.getItem("catalog.search.form.v1")).toBe(savedQuery);
	});

	it("normalizes assets-v2 rows for the single directory table", async () => {
		mocks.listDomains.mockResolvedValue({ content: [{ id: "domain-1", name: "项目管理域" }] });
		mocks.listCatalogAssetsV2.mockResolvedValue({
			content: [
				{
					id: "asset-1",
					displayName: "项目任务快照",
					description: "项目任务每日状态快照",
					fqn: "source:finance/schema:public/table:project_task_snapshot",
					type: "POSTGRESQL",
					service: "项目管理库",
					assetType: "DATASET",
					domainId: "domain-1",
					classification: "CONFIDENTIAL",
					warehouseLayer: "DWD",
					owner: "张三",
					ownerDept: "D01",
					governanceStatus: "GOVERNED",
					lifecycleStatus: "ACTIVE",
					columnCount: 12,
					lastSyncedAt: "2026-08-12T01:02:03Z",
					metadataSource: "dts-catalog",
				},
			],
			page: 0,
			size: 10,
			total: 1,
		});

		await renderPage();
		await act(async () => Promise.resolve());

		const latestProps = mocks.ledgerView.mock.calls.at(-1)?.[0];
		expect(latestProps).toMatchObject({ loading: false, page: 1, pageSize: 10, total: 1 });
		expect(latestProps.records).toEqual([
			expect.objectContaining({
				id: "asset-1",
				name: "项目任务快照",
				description: "项目任务每日状态快照",
				service: "项目管理库",
				domainId: "domain-1",
				classification: "CONFIDENTIAL",
				warehouseLayer: "DWD",
				updatedAt: "2026-08-12T01:02:03Z",
			}),
		]);
		expect(container.textContent).toContain("数据资产目录");
		expect(container.textContent).toContain("项目任务快照");
		expect(container.textContent).not.toContain("资产名片");
		expect(container.textContent).not.toContain("治理视图");
	});

	it("distinguishes query failures from empty results instead of silently showing 共 0 条", async () => {
		mocks.listCatalogAssetsV2.mockRejectedValueOnce({
			response: { status: 500, data: { message: "目录后端查询超时" } },
		});

		await renderPage();
		await act(async () => Promise.resolve());

		expect(container.querySelector('[data-testid="catalog-directory-load-error"]')?.textContent).toContain(
			"目录后端查询超时",
		);
		expect(container.querySelector('[data-testid="catalog-directory-status-text"]')?.textContent).toContain("查询失败");
		expect(container.querySelector('[data-testid="catalog-directory-error-empty"]')).not.toBeNull();
		expect(container.querySelector('[data-testid="asset-directory-table"]')).toBeNull();
		expect(container.textContent).not.toContain("共 0 条");

		mocks.listCatalogAssetsV2.mockResolvedValueOnce({ content: [], page: 0, size: 10, total: 0 });
		const retryBtn = [...container.querySelectorAll("button")].find((btn) =>
			btn.textContent?.replace(/\s/g, "") === "重试",
		);
		expect(retryBtn).toBeTruthy();
		await act(async () => {
			retryBtn?.click();
		});
		await act(async () => Promise.resolve());

		expect(container.querySelector('[data-testid="catalog-directory-load-error"]')).toBeNull();
		expect(container.textContent).toContain("共 0 条");
	});

	it("surfaces the 422 deep-page window boundary with a return-to-page-1 action", async () => {
		mocks.listCatalogAssetsV2
			.mockResolvedValueOnce({
				content: [{ id: "asset-1", displayName: "订单主表", assetType: "DATASET" }],
				page: 0,
				size: 10,
				total: 25000,
			})
			.mockRejectedValueOnce({
				response: {
					status: 422,
					data: { message: "跨资产家族深度翻页超出窗口上限（20000），请缩小筛选条件或选择具体的资产家族" },
				},
			})
			.mockResolvedValueOnce({
				content: [{ id: "asset-1", displayName: "订单主表", assetType: "DATASET" }],
				page: 0,
				size: 10,
				total: 25000,
			});

		await renderPage();
		await act(async () => Promise.resolve());

		const onPageChange = mocks.ledgerView.mock.calls.at(-1)?.[0]?.onPageChange;
		await act(async () => {
			onPageChange(2005, 10);
			await Promise.resolve();
		});

		const errorAlert = container.querySelector('[data-testid="catalog-directory-load-error"]');
		expect(errorAlert?.textContent).toContain("20000");
		expect(container.querySelector('[data-testid="catalog-directory-status-text"]')?.textContent).toContain(
			"超出深分页上限",
		);
		// Preserves existing rows instead of wiping them into a false empty state
		expect(container.textContent).toContain("订单主表");

		const firstPageBtn = [...container.querySelectorAll("button")].find((btn) =>
			btn.textContent?.replace(/\s/g, "") === "返回第1页",
		);
		expect(firstPageBtn).toBeTruthy();
		await act(async () => {
			firstPageBtn?.click();
		});
		await act(async () => Promise.resolve());
		expect(mocks.listCatalogAssetsV2).toHaveBeenLastCalledWith(expect.objectContaining({ page: 0, size: 10 }));
		expect(container.querySelector('[data-testid="catalog-directory-load-error"]')).toBeNull();
	});
});
