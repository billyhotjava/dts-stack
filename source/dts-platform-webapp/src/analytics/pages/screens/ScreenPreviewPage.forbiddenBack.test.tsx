// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { createMemoryRouter, RouterProvider } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import ScreenPreviewPage from "./ScreenPreviewPage";

vi.mock("../../api/analyticsApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("../../api/analyticsApi")>();
	return {
		...actual,
		analyticsApi: {
			...actual.analyticsApi,
			getScreen: vi.fn(async () => {
				throw new actual.HttpError(403, "Forbidden", "");
			}),
		},
	};
});

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
beforeEach(() => {
	vi.spyOn(console, "error").mockImplementation(() => undefined);
});
afterEach(() => {
	vi.restoreAllMocks();
	document.body.innerHTML = "";
});

async function clickBack(initialEntries: string[]) {
	const router = createMemoryRouter(
		[
			{ path: "/bi/screens/:id/preview", element: <ScreenPreviewPage /> },
			{ path: "*", element: <div>other page</div> },
		],
		{ initialEntries, initialIndex: initialEntries.length - 1 },
	);
	const host = document.createElement("div");
	document.body.append(host);
	await act(async () => createRoot(host).render(<RouterProvider router={router} />));
	await vi.waitFor(() => expect(host.textContent).toContain("当前账号无权查看此大屏"));
	const back = Array.from(host.querySelectorAll("button")).find((b) => b.textContent === "返回");
	expect(back).toBeDefined();
	await act(async () => back?.click());
	return router.state.location.pathname;
}

it("返回 goes back to the page the user came from", async () => {
	expect(await clickBack(["/governance/assets", "/bi/screens/19/preview"])).toBe("/governance/assets");
});

it("返回 falls back to the screen list when the preview was opened directly", async () => {
	expect(await clickBack(["/bi/screens/19/preview"])).toBe("/bi/screens");
});
