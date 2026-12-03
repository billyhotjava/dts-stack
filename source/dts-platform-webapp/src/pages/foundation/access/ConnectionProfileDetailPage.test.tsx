// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ detail: vi.fn(), test: vi.fn(), info: vi.fn(), diagnose: vi.fn(), events: vi.fn() }));

vi.mock("@/api/services/dataSourcesService", () => ({
	default: { detail: mocks.detail, test: mocks.test, remove: vi.fn() },
}));
vi.mock("./ConnectionProfileFormModal", () => ({ default: () => null }));
vi.mock("@/api/ingestion", () => ({
	ingestionTaskAPI: {
		getApiDiagnosticInfo: mocks.info,
		diagnoseApiConnection: mocks.diagnose,
		getApiDiagnosticEvents: mocks.events,
	},
}));

import ConnectionProfileDetailPage from "./ConnectionProfileDetailPage";

let container: HTMLDivElement;
let root: Root;

const base = {
	id: "ds-1",
	name: "数仓 (biadmin)",
	type: "POSTGRESQL",
	jdbcUrl: "jdbc:postgresql://dts-pg:5432/biadmin",
	username: "biadmin",
	status: "ACTIVE",
	createdAt: "2026-10-15T01:00:00Z",
};

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	window.matchMedia = vi.fn().mockImplementation((query: string) => ({
		matches: false,
		media: query,
		onchange: null,
		addListener: vi.fn(),
		removeListener: vi.fn(),
		addEventListener: vi.fn(),
		removeEventListener: vi.fn(),
		dispatchEvent: vi.fn(),
	}));
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.clearAllMocks();
	document.body.innerHTML = "";
});

describe("connection profile detail (S10DC-173)", () => {
	it("refreshes the detail after a connection test so versions and elapsed time are shown", async () => {
		mocks.detail.mockResolvedValueOnce(base).mockResolvedValueOnce({
			...base,
			engineVersion: "17.6",
			driverVersion: "42.7.5",
			lastTestElapsedMillis: 4,
		});
		mocks.test.mockResolvedValue({ success: true, elapsedMillis: 4, engineVersion: "17.6", driverVersion: "42.7.5" });
		await act(async () =>
			root.render(
				<MemoryRouter initialEntries={["/foundation/connections/ds-1"]}>
					<Routes>
						<Route path="/foundation/connections/:id" element={<ConnectionProfileDetailPage />} />
					</Routes>
				</MemoryRouter>,
			),
		);

		expect(container.textContent).toContain("连接状态");
		expect(container.textContent).toContain("生效");
		expect(container.textContent).toContain("未监测");
		expect(container.textContent).not.toContain("ACTIVE");

		const testButton = [...container.querySelectorAll("button")].find((button) =>
			button.textContent?.replace(/\s/g, "").includes("测试连接"),
		) as HTMLButtonElement;
		await act(async () => testButton.click());
		await act(async () => {
			await Promise.resolve();
		});

		expect(mocks.detail).toHaveBeenCalledTimes(2);
		expect(container.textContent).toContain("17.6");
		expect(container.textContent).toContain("42.7.5");
		expect(container.textContent).toContain("4 ms");
	});

	it("shows the 接口诊断 tab only for YonBIP OPM connections and renders the verdict of a run", async () => {
		mocks.detail.mockResolvedValue({
			...base,
			id: "erp-1",
			name: "erp连接器",
			type: "httpreader",
			jdbcUrl: undefined,
			props: { auth: { provider: "jwtLogin", loginUrl: "/nccloud/opm/accesstoken?client_id=BI" } },
		});
		mocks.info.mockResolvedValue({
			sourceRevision: "c58264b15aaaaaaa",
			buildTimestamp: "20261204100000",
			instanceStartedAt: "2026-12-04T02:00:00Z",
			eventBufferCapacity: 500,
			capabilities: ["connection_diagnosis"],
		});
		mocks.diagnose.mockResolvedValue({
			runId: "run-1",
			startedAt: "2026-12-04T02:01:00Z",
			freshLogin: true,
			test: {
				connected: true,
				httpStatus: 200,
				previewStatus: "invalid_sample",
				errorCode: "API_RUNTIME_BUSINESS_ERROR",
			},
			verdict: {
				code: "DIAG_MISSING_TOP_LEVEL_SUCCESS",
				level: "error",
				title: "响应顶层没有 success 字段",
				owner: "现场代理 / 用友 ERP",
				advice: "查网关",
			},
			checks: [{ item: "业务签名", status: "OK", detail: "来源 连接的默认请求头，64 位十六进制" }],
			steps: [
				{
					name: "业务调用",
					status: "FAIL",
					event: "api_http_call_validation_failed",
					fields: { req_body_sha8: "44136fa3" },
				},
			],
			events: [],
		});
		mocks.events.mockResolvedValue({ capacity: 500, instanceStartedAt: "2026-12-04T02:00:00Z", events: [] });
		await act(async () =>
			root.render(
				<MemoryRouter initialEntries={["/foundation/connections/erp-1"]}>
					<Routes>
						<Route path="/foundation/connections/:id" element={<ConnectionProfileDetailPage />} />
					</Routes>
				</MemoryRouter>,
			),
		);
		const tab = [...container.querySelectorAll('[role="tab"]')].find((node) =>
			node.textContent?.includes("接口诊断"),
		) as HTMLElement;
		expect(tab).toBeTruthy();
		await act(async () => tab.click());
		expect(container.textContent).toContain("c58264b15aaa");

		const run = [...container.querySelectorAll("button")].find((button) =>
			button.textContent?.replace(/\s/g, "").includes("开始诊断"),
		) as HTMLButtonElement;
		await act(async () => run.click());
		expect(mocks.diagnose).toHaveBeenCalledWith(
			expect.objectContaining({
				dataSourceId: "erp-1",
				freshLogin: true,
				resource: expect.objectContaining({
					path: "/nccloud/api/pim/bi/queryData",
					method: "POST",
					bodyTemplate: "{}",
				}),
			}),
		);
		expect(container.textContent).toContain("DIAG_MISSING_TOP_LEVEL_SUCCESS");
		expect(container.textContent).toContain("44136fa3");
	}, 20_000);

	it("keeps non-OPM connections on the single detail view", async () => {
		mocks.detail.mockResolvedValue(base);
		await act(async () =>
			root.render(
				<MemoryRouter initialEntries={["/foundation/connections/ds-1"]}>
					<Routes>
						<Route path="/foundation/connections/:id" element={<ConnectionProfileDetailPage />} />
					</Routes>
				</MemoryRouter>,
			),
		);
		expect(container.querySelector('[role="tab"]')).toBeNull();
		expect(mocks.info).not.toHaveBeenCalled();
	});
});
