// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { MenuTree } from "#/entity";
import { PermissionType } from "#/enum";
import { useMenuStore } from "@/store/menuStore";

const mocks = vi.hoisted(() => ({ push: vi.fn(), todos: vi.fn() }));
vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: mocks.push }) }));
vi.mock("@/api/services/workbenchService", () => ({ default: { todos: mocks.todos } }));
vi.mock("antd", () => ({
	Button: ({ children, onClick, disabled }: { children: ReactNode; onClick?: () => void; disabled?: boolean }) => (
		<button type="button" onClick={onClick} disabled={disabled}>
			{children}
		</button>
	),
	Card: ({ children }: { children: ReactNode }) => <div>{children}</div>,
	Space: ({ children }: { children: ReactNode }) => <div>{children}</div>,
	Tag: ({ children }: { children: ReactNode }) => <span>{children}</span>,
	Select: () => null,
}));
vi.mock("@/components/console-page", () => ({ PlatformSummaryCards: () => null }));
vi.mock("@/components/empty-state", () => ({ EmptyState: () => null }));
vi.mock("@/components/table", () => ({ actionColumn: () => ({}), CompactTable: () => null }));

import Page from "./WorkflowCenterPage";

const menu = (path: string) =>
	({ id: path, name: path, path, type: PermissionType.MENU, children: [] }) as unknown as MenuTree;
let container: HTMLDivElement;
let root: Root;
beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	mocks.todos.mockResolvedValue([]);
	useMenuStore.getState().setMenus([menu("/workbench/todo")]);
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	useMenuStore.getState().clearMenus();
	vi.clearAllMocks();
});
const button = (text: string) => [...container.querySelectorAll("button")].find((item) => item.textContent === text);

it("does not expose approval or quality shortcuts without their menu grants", async () => {
	await act(async () => root.render(<Page />));
	expect(button("审批入口")).toBeUndefined();
	expect(button("质量规则")).toBeUndefined();
	expect(mocks.push).not.toHaveBeenCalled();
});
it("updates shortcut visibility when the granted menus change", async () => {
	await act(async () => root.render(<Page />));
	await act(async () =>
		useMenuStore
			.getState()
			.setMenus([
				menu("/workbench/todo"),
				menu("/security/dataset-access-approval"),
				menu("/governance/rules/catalog"),
			]),
	);
	expect(button("审批入口")).toBeDefined();
	expect(button("质量规则")).toBeDefined();
	await act(async () => button("审批入口")!.click());
	expect(mocks.push).toHaveBeenCalledWith("/security/dataset-access-approval");
	await act(async () => useMenuStore.getState().setMenus([menu("/workbench/todo")]));
	expect(button("审批入口")).toBeUndefined();
	expect(button("质量规则")).toBeUndefined();
});
