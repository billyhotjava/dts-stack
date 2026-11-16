// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ExternalAppsApiError } from "./externalAppsApi";
import { hasOpAdminRole } from "./labels";

const list = vi.fn();
vi.mock("./externalAppsApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("./externalAppsApi")>();
	return { ...actual, externalAppsApi: { ...actual.externalAppsApi, list: (...args: unknown[]) => list(...args) } };
});

const { ExternalAppsPanel } = await import("./ExternalAppsPanel");

/** antd puts a space between two-character Chinese button labels ("重 试"). */
const isRetry = (button: Element) => (button.textContent ?? "").replace(/\s/g, "") === "重试";

const flush = async () => {
	await act(async () => {
		await new Promise((resolve) => setTimeout(resolve, 0));
	});
};

describe("ExternalAppsPanel (Sprint110 F3/T04)", () => {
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
		list.mockReset();
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
	});

	afterEach(() => {
		act(() => root.unmount());
		container.remove();
	});

	const render = async () => {
		act(() => {
			root.render(<ExternalAppsPanel />);
		});
		await flush();
	};

	it("shows a guided empty state when no app exists", async () => {
		list.mockResolvedValue({ items: [], total: 0, page: 0, size: 20 });
		await render();
		expect(container.textContent).toContain("还没有外部应用");
		expect(container.textContent).toContain("新建外部应用");
	});

	it("keeps the outage inside the tab with a retry button", async () => {
		list.mockRejectedValueOnce(
			new ExternalAppsApiError("unavailable", "数据服务暂不可用，请稍后重试；平台其他功能不受影响。"),
		);
		await render();
		expect(container.textContent).toContain("数据服务暂不可用");
		const retry = Array.from(container.querySelectorAll("button")).find((b) => isRetry(b));
		expect(retry).toBeTruthy();
		list.mockResolvedValue({ items: [], total: 0, page: 0, size: 20 });
		await act(async () => {
			retry?.click();
		});
		await flush();
		expect(list).toHaveBeenCalledTimes(2);
		expect(container.textContent).toContain("还没有外部应用");
	});

	it("does not offer a retry when the user is not OP_ADMIN", async () => {
		list.mockRejectedValue(new ExternalAppsApiError("forbidden", "仅运维管理员（OP_ADMIN）可以管理外部应用。"));
		await render();
		expect(container.textContent).toContain("OP_ADMIN");
		expect(Array.from(container.querySelectorAll("button")).some((b) => isRetry(b))).toBe(false);
	});

	it("lists apps with grants, IP count and today's calls", async () => {
		list.mockResolvedValue({
			items: [
				{
					id: "a1",
					appCode: "oa",
					appName: "办公系统",
					ownerUnit: "信息中心",
					status: "ACTIVE",
					qpsLimit: null,
					grants: ["mdm.users"],
					ipCount: 0,
					activeTokenCount: 1,
					todayCalls: 42,
				},
			],
			total: 1,
			page: 0,
			size: 20,
		});
		await render();
		const text = container.textContent ?? "";
		expect(text).toContain("办公系统");
		expect(text).toContain("人员主数据");
		expect(text).toContain("未配置");
		expect(text).toContain("42");
	});
});

describe("hasOpAdminRole", () => {
	it("accepts the OP_ADMIN role spellings only", () => {
		expect(hasOpAdminRole(["ROLE_USER", "ROLE_OP_ADMIN"])).toBe(true);
		expect(hasOpAdminRole(["opadmin"])).toBe(true);
		expect(hasOpAdminRole(["ROLE_SYS_ADMIN", "ROLE_DEPT_DATA_OWNER"])).toBe(false);
		expect(hasOpAdminRole([])).toBe(false);
	});
});
