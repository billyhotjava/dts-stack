// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, useLocation } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { MenuTree } from "#/entity";
import { PermissionType } from "#/enum";
import { useMenuStore } from "@/store/menuStore";

vi.mock("antd", () => {
	const Container = ({ children }: { children: ReactNode }) => <div>{children}</div>;
	return {
		Card: Container,
		Space: Container,
		Typography: { Text: Container },
		Button: ({ children, onClick, disabled }: { children: ReactNode; onClick?: () => void; disabled?: boolean }) => (
			<button type="button" onClick={onClick} disabled={disabled}>
				{children}
			</button>
		),
	};
});

import { renderWorkbenchComponent } from "./workbenchComponentRegistry";

const menu = (path: string) =>
	({ id: path, name: path, path, type: PermissionType.MENU, children: [] }) as unknown as MenuTree;
let container: HTMLDivElement;
let root: Root;
const Location = () => <output>{useLocation().pathname}</output>;
beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	useMenuStore.getState().setMenus([menu("/workbench")]);
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	useMenuStore.getState().clearMenus();
});
it("disables an ungranted todo shortcut instead of navigating through the homepage grant", async () => {
	await act(async () =>
		root.render(
			<MemoryRouter initialEntries={["/workbench"]}>
				{renderWorkbenchComponent("todo")}
				<Location />
			</MemoryRouter>,
		),
	);
	const button = container.querySelector("button") as HTMLButtonElement;
	expect(button.disabled).toBe(true);
	await act(async () => button.click());
	expect(container.querySelector("output")!.textContent).toBe("/workbench");
});
it("enables a granted shortcut and disables it immediately after menu revocation", async () => {
	await act(async () =>
		root.render(
			<MemoryRouter initialEntries={["/workbench"]}>
				{renderWorkbenchComponent("todo")}
				<Location />
			</MemoryRouter>,
		),
	);
	await act(async () => useMenuStore.getState().setMenus([menu("/workbench"), menu("/workbench/todo")]));
	expect((container.querySelector("button") as HTMLButtonElement).disabled).toBe(false);
	await act(async () => (container.querySelector("button") as HTMLButtonElement).click());
	expect(container.querySelector("output")!.textContent).toBe("/workbench/todo");
	await act(async () => useMenuStore.getState().setMenus([menu("/workbench")]));
	expect((container.querySelector("button") as HTMLButtonElement).disabled).toBe(true);
});
