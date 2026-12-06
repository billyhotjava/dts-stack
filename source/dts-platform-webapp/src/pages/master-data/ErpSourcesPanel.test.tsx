// @vitest-environment jsdom
import { notifyManager, QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import apiClient from "@/api/apiClient";
import { ErpSourcesPanel } from "./ErpSourcesPanel";

vi.mock("@/api/apiClient", () => ({ default: { get: vi.fn() } }));
vi.mock("@/store/contextStore", () => ({ useActiveDept: () => "INSTITUTE" }));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ id: "reader" }) }));

const get = vi.mocked(apiClient.get);

let host: HTMLDivElement;
let root: Root;
let client: QueryClient;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	notifyManager.setNotifyFunction((notify) => act(notify));
	const getComputedStyle = window.getComputedStyle.bind(window);
	vi.spyOn(window, "getComputedStyle").mockImplementation((element) => getComputedStyle(element));
	vi.stubGlobal(
		"matchMedia",
		vi.fn((media) => ({
			media,
			matches: false,
			addListener: vi.fn(),
			removeListener: vi.fn(),
			addEventListener: vi.fn(),
			removeEventListener: vi.fn(),
			dispatchEvent: vi.fn(() => false),
		})),
	);
	get.mockReset();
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
	vi.unstubAllGlobals();
});

async function render() {
	await act(async () => {
		root.render(
			<QueryClientProvider client={client}>
				<ErpSourcesPanel />
			</QueryClientProvider>,
		);
	});
}

async function waitForText(text: string) {
	await vi.waitFor(async () => {
		await act(async () => {});
		expect(host.textContent).toContain(text);
	});
}

it("reads the ingestion source metadata and shows only registrations using the ERP connector", async () => {
	get.mockResolvedValue({
		items: [
			{ id: "1", name: "用友预算账套", connectorKey: "erp_yonbip_opm", connectorName: "用友 ERP", status: "ACTIVE" },
			{ id: "2", name: "ERP名称的普通接口", connectorKey: "http-api", status: "ACTIVE" },
			{ id: "3", name: "旧版用友账套", connectorKey: " ERP-YONBIP-OPM ", status: "active" },
		],
	});
	await render();
	await waitForText("用友预算账套");
	expect(get).toHaveBeenCalledExactlyOnceWith({
		url: "/infra/data-source-selections",
		params: { capability: "INGESTION_SOURCE" },
	});
	expect(host.textContent).toContain("用友 ERP");
	expect(host.textContent).toContain("旧版用友账套");
	expect(Array.from(host.querySelectorAll(".ant-tag"), (tag) => tag.textContent)).toEqual(["已启用", "已启用"]);
	expect(host.textContent).not.toContain("ERP名称的普通接口");
	expect(host.textContent).not.toContain("已连接");
});

it("distinguishes a failed ERP read from a successful response with no available ERP sources", async () => {
	get.mockRejectedValueOnce(new Error("unavailable")).mockResolvedValueOnce({ items: [] });
	await render();
	await waitForText("ERP 接入配置加载失败");
	const retry = host.querySelector<HTMLButtonElement>('[role="alert"] button');
	expect(retry).not.toBeNull();
	await act(async () => retry?.click());
	await waitForText("当前没有可用的 ERP 接入配置");
	expect(host.textContent).not.toContain("ERP 接入配置加载失败");
});
