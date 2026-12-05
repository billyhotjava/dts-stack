// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ExternalAppDetail } from "./externalAppsApi";
import { apiLabel, levelAbove, levelLabel } from "./labels";

const detail = vi.fn();
const revokeProduct = vi.fn();
const replaceGrants = vi.fn();
vi.mock("./externalAppsApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("./externalAppsApi")>();
	return {
		...actual,
		externalAppsApi: {
			...actual.externalAppsApi,
			revokeProduct: (...args: unknown[]) => revokeProduct(...args),
			replaceGrants: (...args: unknown[]) => replaceGrants(...args),
			detail: (...args: unknown[]) => detail(...args),
		},
	};
});

const { ExternalAppDetailDrawer } = await import("./ExternalAppDetailDrawer");

const flush = async () => {
	await act(async () => {
		await new Promise((resolve) => setTimeout(resolve, 0));
	});
};

const APP: ExternalAppDetail = {
	id: "app-1",
	appCode: "oa",
	appName: "办公系统",
	status: "ACTIVE",
	maxLevel: "INTERNAL",
	grants: ["mdm.users", "data.retired"],
	cidrs: ["10.1.2.3/32"],
	tokens: [],
	apiCatalog: {
		"mdm.depts": "组织和部门",
		"mdm.users": "用户",
		"data.contract_summary": "合同汇总",
		"data.salary": "工资",
	},
	apiOptions: [
		{ code: "mdm.depts", name: "组织和部门", group: "MDM", available: true },
		{ code: "mdm.users", name: "用户", group: "MDM", available: true },
		{ code: "data.contract_summary", name: "合同汇总", group: "DATA", level: "INTERNAL", available: true },
		{ code: "data.salary", name: "工资", group: "DATA", level: "SECRET", available: true },
		{ code: "data.retired", name: "retired", group: "DATA", available: false },
	],
	dataCatalogAvailable: true,
};

// antd 表格 + 页签在 jsdom 下单用例渲染约 4–5s，放宽超时避免贴线抖动。
describe("ExternalAppDetailDrawer grants (Sprint110 F6)", { timeout: 20_000 }, () => {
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
		detail.mockReset();
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
	});

	afterEach(() => {
		act(() => root.unmount());
		container.remove();
		document.body.innerHTML = "";
	});

	const openGrants = async (app: ExternalAppDetail) => {
		detail.mockResolvedValue(app);
		act(() => {
			root.render(<ExternalAppDetailDrawer appId="app-1" onClose={() => {}} onChanged={() => {}} />);
		});
		await flush();
		const tab = Array.from(document.querySelectorAll('[role="tab"]')).find((el) => el.textContent === "接口授权");
		expect(tab).toBeTruthy();
		act(() => (tab as HTMLElement).click());
		await flush();
	};

	const checkbox = (code: string) =>
		document.querySelector(`tr[data-row-key="${code}"] input[type="checkbox"]`) as HTMLInputElement | null;

	it("groups master data and data APIs and blocks new grants above the app's level", async () => {
		await openGrants(APP);

		expect(document.body.textContent).toContain("主数据");
		expect(document.body.textContent).toContain("数据 API");
		expect(document.body.textContent).toContain("高于应用最高密级");
		expect(checkbox("data.contract_summary")?.disabled).toBe(false);
		expect(checkbox("data.salary")?.disabled).toBe(true);
		// A granted API that was taken offline can still be removed.
		expect(checkbox("data.retired")?.disabled).toBe(false);
		expect(checkbox("data.retired")?.checked).toBe(true);
	});

	it("saves a data API change without dropping master data grants", async () => {
		replaceGrants.mockResolvedValue(APP);
		await openGrants(APP);
		act(() => checkbox("data.contract_summary")?.click());
		await flush();
		const save = Array.from(document.querySelectorAll("button")).find((b) => b.textContent === "保存授权");
		act(() => save?.click());
		await flush();
		expect(replaceGrants).toHaveBeenCalledWith("app-1", ["mdm.users", "data.retired", "data.contract_summary"], []);
	});

	it("displays METADATA and DICT groups and submits writeApiCodes for allowWrite DATA APIs", async () => {
		const appWithBuiltins: ExternalAppDetail = {
			...APP,
			grants: ["mdm.users", "data.contract_summary"],
			writeGrants: [],
			apiOptions: [
				{ code: "mdm.users", name: "用户", group: "MDM", available: true },
				{ code: "metadata.assets", name: "元数据资产列表", group: "METADATA", available: true },
				{ code: "metadata.columns", name: "元数据字段明细", group: "METADATA", available: true },
				{ code: "dict.codes", name: "数据字典码表列表", group: "DICT", available: true },
				{ code: "dict.items", name: "数据字典码值明细", group: "DICT", available: true },
				{
					code: "data.contract_summary",
					name: "合同汇总",
					group: "DATA",
					level: "INTERNAL",
					available: true,
					allowWrite: true,
				},
			],
		};
		replaceGrants.mockResolvedValue(appWithBuiltins);
		await openGrants(appWithBuiltins);

		expect(document.body.textContent).toContain("元数据服务");
		expect(document.body.textContent).toContain("数据字典服务");
		act(() => checkbox("metadata.assets")?.click());
		act(() => checkbox("dict.codes")?.click());
		const writeCheckbox = document.querySelector(
			'input[data-testid="write-grant-data.contract_summary"], [data-testid="write-grant-data.contract_summary"] input[type="checkbox"]',
		) as HTMLInputElement | null;
		expect(writeCheckbox).toBeTruthy();
		expect(writeCheckbox?.disabled).toBe(false);
		act(() => writeCheckbox?.click());
		await flush();

		const save = Array.from(document.querySelectorAll("button")).find((b) => b.textContent === "保存授权");
		act(() => save?.click());
		await flush();
		expect(replaceGrants).toHaveBeenCalledWith(
			"app-1",
			expect.arrayContaining(["mdm.users", "data.contract_summary", "metadata.assets", "dict.codes"]),
			["data.contract_summary"],
		);
	});

	it("explains how to populate a reachable but empty product catalog", async () => {
		await openGrants({ ...APP, productOptions: {} });
		expect(document.body.textContent).toContain("暂无可授权的数据产品");
		expect(document.body.textContent).not.toContain("产品目录暂不可用");
	});

	it("allows revoking an existing product grant while the catalog is unavailable", async () => {
		revokeProduct.mockResolvedValue(APP);
		await openGrants({
			...APP,
			dataCatalogAvailable: false,
			productGrants: [{ productId: "p1", productCode: "orders" }],
		});
		expect(document.body.textContent).toContain("产品目录暂不可用");
		expect(document.body.textContent).not.toContain("暂无可授权的数据产品");
		expect(document.body.textContent).toContain("orders");
		const revoke = Array.from(document.querySelectorAll("button")).find((b) => b.textContent === "取消授权");
		act(() => revoke?.click());
		await flush();
		expect(revokeProduct).toHaveBeenCalledWith("app-1", "p1");
	});

	it("keeps existing data grants editable but blocks new ones while the catalog is unavailable", async () => {
		await openGrants({
			...APP,
			maxLevel: null,
			grants: ["data.contract_summary"],
			dataCatalogAvailable: false,
			apiOptions: [
				{ code: "mdm.users", name: "用户", group: "MDM", available: true },
				{ code: "data.contract_summary", name: "contract_summary", group: "DATA", available: true },
			],
		});

		expect(document.body.textContent).toContain("数据 API 目录暂不可用");
		expect(checkbox("data.contract_summary")?.disabled).toBe(false);
		expect(checkbox("mdm.users")?.disabled).toBe(false);
	});
});

describe("level and API labels", () => {
	it("treats an empty level as not restricted", () => {
		expect(levelLabel(null)).toBe("不限");
		expect(levelLabel("SECRET")).toBe("秘密");
		expect(levelAbove("SECRET", "INTERNAL")).toBe(true);
		expect(levelAbove("INTERNAL", "INTERNAL")).toBe(false);
		expect(levelAbove(null, "PUBLIC")).toBe(false);
		expect(levelAbove("CONFIDENTIAL", null)).toBe(false);
	});

	it("names data API grants without the prefix when the catalog is missing", () => {
		expect(apiLabel("data.contract_summary")).toBe("contract_summary");
		expect(apiLabel("data.contract_summary", { "data.contract_summary": "合同汇总" })).toBe("合同汇总");
		expect(apiLabel("mdm.users")).toBe("人员主数据");
	});
});
