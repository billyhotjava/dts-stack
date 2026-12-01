// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { createMemoryRouter, RouterProvider } from "react-router";
import { expect, it, vi } from "vitest";
import { analyticsApi } from "../../api/analyticsApi";
import { useScreenRuntime } from "./ScreenRuntimeContext";
import ScreenPreviewPage from "./ScreenPreviewPage";

const renderComponent = vi.fn();
vi.mock("./components/ComponentRenderer", () => ({
	ComponentRenderer: ({ component }: { component: { id: string } }) => {
		renderComponent(useScreenRuntime().runtimeMeta?.screenId, component.id);
		return null;
	},
}));

it("only renders components belonging to the active preview screen during a drill", async () => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	const getScreen = vi.spyOn(analyticsApi, "getScreen").mockImplementation(async (id) => ({
		id, name: String(id), schemaVersion: 1,
		components: [{
			id: `card-${id}`, name: "指标", type: "number-card", x: 0, y: 0,
			width: 120, height: 80, zIndex: 1, visible: true, locked: false, config: {},
		}],
	}));
	const router = createMemoryRouter([{ path: "/bi/screens/:id/preview", element: <ScreenPreviewPage /> }], {
		initialEntries: ["/bi/screens/301/preview"],
	});
	const root = createRoot(document.createElement("div"));
	try {
		await act(async () => root.render(<RouterProvider router={router} />));
		expect(renderComponent).toHaveBeenCalledWith(301, "card-301");
		await act(async () => router.navigate("/bi/screens/302/preview"));
		expect(renderComponent).toHaveBeenCalledWith(302, "card-302");
		expect(renderComponent).not.toHaveBeenCalledWith(302, "card-301");
	} finally {
		await act(async () => root.unmount());
		router.dispose();
		getScreen.mockRestore();
	}
});
