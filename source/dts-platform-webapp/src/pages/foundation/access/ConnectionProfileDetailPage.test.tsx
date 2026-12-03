// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ detail: vi.fn(), test: vi.fn() }));

vi.mock("@/api/services/dataSourcesService", () => ({
	default: { detail: mocks.detail, test: mocks.test, remove: vi.fn() },
}));
vi.mock("./ConnectionProfileFormModal", () => ({ default: () => null }));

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

	it("keeps API and YonBIP OPM connections on the single detail view without hardcoded endpoint diagnosis tabs", async () => {
		mocks.detail.mockResolvedValue({
			...base,
			id: "erp-1",
			name: "erp连接器",
			type: "httpreader",
			jdbcUrl: undefined,
			props: { auth: { provider: "jwtLogin", loginUrl: "/nccloud/opm/accesstoken?client_id=BI" } },
		});
		await act(async () =>
			root.render(
				<MemoryRouter initialEntries={["/foundation/connections/erp-1"]}>
					<Routes>
						<Route path="/foundation/connections/:id" element={<ConnectionProfileDetailPage />} />
					</Routes>
				</MemoryRouter>,
			),
		);
		expect(container.querySelector('[role="tab"]')).toBeNull();
		expect(container.textContent).toContain("erp连接器");
		expect(container.textContent).not.toContain("接口诊断");
		const propsPre = container.querySelector("pre");
		expect(propsPre?.className).toContain("whitespace-pre-wrap");
		expect(propsPre?.className).toContain("break-all");
	});
});
