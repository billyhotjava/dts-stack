// @vitest-environment jsdom
import { notifyManager, QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import apiClient from "@/api/apiClient";
import { useMenuRouteAccess } from "@/hooks/useMenuRouteAccess";
import MasterDataPage from "./MasterDataPage";

vi.mock("@/api/apiClient", () => ({ default: { get: vi.fn() } }));
vi.mock("@/hooks/useMenuRouteAccess", () => ({ useMenuRouteAccess: vi.fn() }));
vi.mock("@/store/contextStore", () => ({ useActiveDept: () => "INSTITUTE" }));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ id: "reader" }) }));

const organizations = [
	{ id: "1", parentId: null, code: "INSTITUTE", name: "机构总部", enabled: true },
	{ id: "2", parentId: "1", code: null, name: "第一研究部门", enabled: true },
];
const people = [
	{
		id: "person-1",
		name: "目录用户",
		personCode: "P001",
		deptCode: null,
		organizationName: "第一研究部门",
		enabled: true,
	},
];
const domainTree = [
	{
		id: "10000000-0000-0000-0000-000000000001",
		name: "研究所业务",
		code: "INSTITUTE",
		children: [
			{ id: "10000000-0000-0000-0000-000000000002", name: "财务管理域", code: "FINANCE", children: [] },
			{ id: "10000000-0000-0000-0000-000000000003", name: "项目管理域", code: "PROJECT", children: [] },
		],
	},
	{ id: "10000000-0000-0000-0000-000000000004", name: "财务域", code: null, children: [] },
];
const get = vi.mocked(apiClient.get);

let host: HTMLDivElement;
let root: Root;
let client: QueryClient;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	notifyManager.setNotifyFunction((notify) => {
		act(notify);
	});
	const getComputedStyle = window.getComputedStyle.bind(window);
	vi.spyOn(window, "getComputedStyle").mockImplementation((element) => getComputedStyle(element));
	window.matchMedia = vi.fn((query) => ({
		matches: false,
		media: query,
		onchange: null,
		addListener: vi.fn(),
		removeListener: vi.fn(),
		addEventListener: vi.fn(),
		removeEventListener: vi.fn(),
		dispatchEvent: vi.fn(() => false),
	}));
	get.mockReset();
	vi.mocked(useMenuRouteAccess).mockReturnValue((route) => route === "/catalog/search");
	get.mockImplementation(async ({ url }) => {
		switch (url) {
			case "/master-data/organizations":
				return organizations;
			case "/master-data/people":
				return { items: people, total: 26 };
			case "/catalog/domains/tree":
				return domainTree;
			case "/infra/data-source-selections":
				return { items: [] };
			default:
				throw new Error(`Unexpected request: ${url}`);
		}
	});
	host = document.createElement("div");
	document.body.appendChild(host);
	root = createRoot(host);
	client = new QueryClient();
});

afterEach(async () => {
	await act(async () => root.unmount());
	client.clear();
	host.remove();
	notifyManager.setNotifyFunction((notify) => notify());
	vi.restoreAllMocks();
});

async function render(path = "/governance/master-data") {
	await act(async () => {
		root.render(
			<MemoryRouter initialEntries={[path]}>
				<QueryClientProvider client={client}>
					<MasterDataPage />
				</QueryClientProvider>
			</MemoryRouter>,
		);
	});
}

async function waitForText(text: string) {
	await vi.waitFor(async () => {
		await act(async () => {});
		expect(host.textContent).toContain(text);
	});
}

async function click(selector: string) {
	const element = host.querySelector<HTMLElement>(selector);
	expect(element).not.toBeNull();
	await act(async () => element?.click());
}

it("loads the organization hierarchy and opens personnel using the organization ID even without a code", async () => {
	await render();
	await waitForText("机构总部");
	expect(host.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe("组织机构");
	expect(host.textContent).not.toContain("第一研究部门");
	expect(get).toHaveBeenCalledTimes(1);
	await click("button.ant-table-row-expand-icon");
	await waitForText("第一研究部门");
	await click('button[aria-label="查看第一研究部门的人员"]');
	await waitForText("P001");
	expect(host.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe("人员目录");
	expect(get).toHaveBeenCalledWith(
		expect.objectContaining({
			url: "/master-data/people",
			params: expect.objectContaining({ orgId: "2", page: 0, size: 10 }),
		}),
	);
	expect(host.querySelector('[role="tabpanel"][aria-hidden="false"] .ant-tag')?.textContent).toBe("第一研究部门");
	const clearOrganization = Array.from(host.querySelectorAll("button")).find(
		(button) => button.textContent === "清除组织筛选",
	);
	expect(clearOrganization).toBeDefined();
	await act(async () => clearOrganization?.click());
	expect(get).toHaveBeenLastCalledWith(
		expect.objectContaining({
			url: "/master-data/people",
			params: { orgId: undefined, keyword: undefined, page: 0, size: 10 },
		}),
	);
});

it("requests the next page and resets to the first page when searching within an organization", async () => {
	await render("/governance/master-data?tab=people&orgId=2");
	await waitForText("P001");
	await click('li[title="2"] a');
	expect(get).toHaveBeenCalledWith(
		expect.objectContaining({
			url: "/master-data/people",
			params: expect.objectContaining({ orgId: "2", page: 1, size: 10 }),
		}),
	);
	const input = host.querySelector<HTMLInputElement>('input[aria-label="搜索人员"]');
	expect(input).not.toBeNull();
	await act(async () => {
		Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(input, " 目录用户 ");
		input?.dispatchEvent(new Event("input", { bubbles: true }));
	});
	await click("button.ant-input-search-button");
	expect(get).toHaveBeenLastCalledWith(
		expect.objectContaining({
			url: "/master-data/people",
			params: { orgId: "2", keyword: "目录用户", page: 0, size: 10 },
		}),
	);
});

it("shows a permission error instead of an empty personnel list and leaves organization data lazy", async () => {
	get.mockRejectedValue({ isAxiosError: true, response: { status: 403 } });
	await render("/governance/master-data?tab=people");
	await waitForText("当前账号无权查看人员主数据");
	expect(host.textContent).not.toContain("暂无符合条件的人员");
	expect(get).toHaveBeenCalledTimes(1);
});

it("distinguishes a failed organization request from a successful empty result", async () => {
	get.mockRejectedValueOnce(new Error("directory service unavailable")).mockResolvedValueOnce([]);
	await render();
	await waitForText("组织主数据加载失败");
	await click('[role="alert"] button');
	await waitForText("暂无符合条件的组织");
	expect(host.textContent).not.toContain("组织主数据加载失败");
});

it("opens the configured domain directory and ERP tab without querying the department or personnel directories", async () => {
	await render("/governance/master-data?tab=domains&orgId=2");
	await waitForText("财务管理域");
	expect(host.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe("数据域");
	expect(host.textContent).toContain("项目管理域");
	expect(host.querySelector('[aria-label="查看财务管理域的域内资产"]')?.getAttribute("href")).toBe(
		"/catalog/search?view=table&domain=10000000-0000-0000-0000-000000000002",
	);
	const legacyDomain = host.querySelector('[aria-label="查看财务域的域内资产"]');
	expect(legacyDomain?.getAttribute("href")).toBe(
		"/catalog/search?view=table&domain=10000000-0000-0000-0000-000000000004",
	);
	expect(legacyDomain?.closest("tr")?.textContent).toContain("—");
	const erpTab = Array.from(host.querySelectorAll<HTMLElement>('[role="tab"]')).find(
		(element) => element.textContent === "ERP 来源",
	);
	expect(erpTab).toBeDefined();
	await act(async () => erpTab?.click());
	await waitForText("当前没有可用的 ERP 接入配置");
	expect(get.mock.calls.map(([config]) => config.url)).toEqual([
		"/catalog/domains/tree",
		"/infra/data-source-selections",
	]);
});

it("shows the configured domains without asset links when the asset directory isn't authorized", async () => {
	vi.mocked(useMenuRouteAccess).mockReturnValue(() => false);
	await render("/governance/master-data?tab=domains");
	await waitForText("财务管理域");
	expect(host.querySelector('a[href^="/catalog/search?"]')).toBeNull();
});
