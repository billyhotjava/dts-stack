// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ScreenListItem } from "../../api/analyticsApi";
import ScreensPage from "./ScreensPage";

const api = vi.hoisted(() => ({ listScreens: vi.fn() }));
vi.mock("../../api/analyticsApi", () => ({ analyticsApi: api }));
vi.mock("@/api/platformApi", () => ({ getDomainTree: vi.fn(async () => []) }));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({}), useUserRoles: () => [] }));
vi.mock("react-router", () => ({ useNavigate: () => vi.fn() }));
vi.mock("antd", () => ({
	Button: ({ children }: { children?: ReactNode }) => children,
	Dropdown: ({ children }: { children?: ReactNode }) => children,
	Input: () => null,
	message: { error: vi.fn(), success: vi.fn() },
	Modal: Object.assign(() => null, { confirm: vi.fn() }),
	Select: Object.assign(() => null, { Option: () => null }),
	Spin: ({ children }: { children?: ReactNode }) => children,
	Tree: () => null,
}));
vi.mock("@/components/table", () => ({
	actionColumn: () => ({}),
	CompactTable: ({ dataSource }: { dataSource: ScreenListItem[] }) => (
		<div data-testid="loaded-screens">
			{dataSource.map((screen) => (
				<div key={screen.id}>{screen.name}</div>
			))}
		</div>
	),
}));
vi.mock("./components", () => ({ ScreenAclPanel: () => null, TemplateGallery: () => null }));
vi.mock("./components/ClassificationTag", () => ({ ClassificationTag: () => null }));
vi.mock("./components/CreateScreenIntakeModal", () => ({ CreateScreenIntakeModal: () => null }));
vi.mock("./components/ImportPreviewModal", () => ({ ImportPreviewModal: () => null }));
vi.mock("./components/ScreenListPreview", () => ({
	ScreenListPreview: ({ children }: { children?: ReactNode }) => children,
	ScreenPreviewName: () => null,
}));
vi.mock("./components/UnclassifiedScreensModal", () => ({ UnclassifiedScreensModal: () => null }));

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
beforeEach(() => {
	api.listScreens.mockReset();
	window.localStorage.clear();
	vi.spyOn(console, "error").mockImplementation(() => undefined);
});
afterEach(() => {
	vi.restoreAllMocks();
	document.body.innerHTML = "";
});

async function renderScreensPage() {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	await act(async () => root.render(<ScreensPage />));
	return { host, root };
}

it.each([
	{
		label: "available screens",
		rows: [
			{ id: 1, name: "辅助余额", publishedVersionNo: 1 },
			{ id: 2, name: "自有资金" },
		],
	},
	{ label: "a genuinely empty list", rows: [] },
] as Array<{ label: string; rows: ScreenListItem[] }>)(
	"recovers from a failed load to $label after the user retries",
	async ({ rows }) => {
		api.listScreens.mockRejectedValueOnce(new Error("temporary list failure")).mockResolvedValueOnce(rows);
		const state = await renderScreensPage();
		try {
			expect(state.host.textContent).toContain("加载大屏列表失败");
			expect(state.host.querySelector('[data-testid="loaded-screens"]')).toBeNull();
			const retry = [...state.host.querySelectorAll("button")].find((button) => button.textContent === "重试");
			if (!retry) throw new Error("Expected the list retry button");
			await act(async () => retry.click());
			expect(api.listScreens).toHaveBeenCalledTimes(2);
			expect(state.host.textContent).not.toContain("加载大屏列表失败");
			expect(state.host.textContent).toContain(`总计 ${rows.length}`);
			if (rows.length) {
				const list = state.host.querySelector('[data-testid="loaded-screens"]');
				expect(list?.textContent).toContain("辅助余额");
				expect(list?.textContent).toContain("自有资金");
			} else {
				expect(state.host.textContent).toContain("暂无大屏");
				expect(state.host.querySelector('[data-testid="loaded-screens"]')).toBeNull();
			}
		} finally {
			await act(async () => state.root.unmount());
		}
	},
);

it("keeps a failed retry explicit instead of presenting an empty success", async () => {
	api.listScreens.mockRejectedValue(new Error("still unavailable"));
	const state = await renderScreensPage();
	try {
		const retry = [...state.host.querySelectorAll("button")].find((button) => button.textContent === "重试");
		if (!retry) throw new Error("Expected the list retry button");
		await act(async () => retry.click());
		expect(api.listScreens).toHaveBeenCalledTimes(2);
		expect(state.host.textContent).toContain("加载大屏列表失败");
		expect(state.host.textContent).not.toContain("暂无大屏");
		expect(state.host.querySelector('[data-testid="loaded-screens"]')).toBeNull();
	} finally {
		await act(async () => state.root.unmount());
	}
});
