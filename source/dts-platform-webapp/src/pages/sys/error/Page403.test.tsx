// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { HelmetProvider } from "react-helmet-async";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { MenuTree } from "#/entity";
import { PermissionType } from "#/enum";
import i18n from "@/locales/i18n";
import { useMenuStore } from "@/store/menuStore";

vi.mock("@/global-config", async (original) => {
	const actual = await original<typeof import("@/global-config")>();
	return { ...actual, GLOBAL_CONFIG: { ...actual.GLOBAL_CONFIG, defaultRoute: "/workbench" } };
});

import Page403 from "./Page403";

const menu = (path: string): MenuTree => ({ id: path, name: path, path, type: PermissionType.MENU }) as MenuTree;
let container: HTMLDivElement;
let root: Root;
beforeEach(async () => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	await i18n.changeLanguage("zh_CN");
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	useMenuStore.getState().clearMenus();
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	useMenuStore.getState().clearMenus();
});

const render = async (path: string) => {
	await act(async () =>
		root.render(
			<HelmetProvider>
				<MemoryRouter initialEntries={[path]}>
					<Routes>
						<Route path="*" element={<Page403 />} />
					</Routes>
				</MemoryRouter>
			</HelmetProvider>,
		),
	);
};
const homeLink = () => container.querySelector("a");

it("shows a Chinese home button that leads to a granted page instead of the denied one", async () => {
	useMenuStore.getState().setMenus([menu("/bi/screens")]);
	await render("/catalog/assets");
	expect(container.textContent).toContain("无访问权限");
	expect(homeLink()?.textContent).toBe("返回首页");
	expect(container.textContent).not.toContain("Go to Home");
	expect(homeLink()?.getAttribute("href")).toBe("/bi/screens");
});

it("does not send the home button back to the forbidden workbench", async () => {
	useMenuStore.getState().setMenus([]);
	await render("/workbench");
	expect(homeLink()?.textContent).toBe("返回首页");
	expect(homeLink()?.getAttribute("href")).not.toBe("/workbench");
});
