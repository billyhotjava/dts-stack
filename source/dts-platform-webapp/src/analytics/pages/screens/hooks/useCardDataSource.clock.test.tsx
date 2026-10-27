// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import { useCardDataSource } from "./useCardDataSource";

vi.mock("../../../api/analyticsApi", () => ({
	analyticsApi: {
		runDatasetQuery: vi.fn(async () => ({
			status: "completed",
			data: { rows: [["A"]], cols: [{ name: "device_no" }] },
		})),
	},
	fetchWithPlatformAuth: vi.fn(),
	HttpError: class extends Error {},
}));
Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });

it("keeps the SQL connection and query context with equipment rows so its clock uses the same data source", async () => {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	let result: ReturnType<typeof useCardDataSource>["data"] = null;
	const context = { screenId: 21 };
	const source = { type: "sql" as const, sqlConfig: { databaseId: 2, query: "SELECT 'A' AS device_no" } };
	function Probe() {
		result = useCardDataSource(source, undefined, undefined, context).data;
		return null;
	}
	try {
		await act(async () => {
			root.render(<Probe />);
		});
		for (let attempt = 0; attempt < 20 && !result; attempt++) {
			await act(async () => {
				await new Promise((resolve) => setTimeout(resolve, 10));
			});
		}
		expect(result!).toMatchObject({ databaseId: 2, queryContext: { screenId: 21 }, rows: [["A"]] });
	} finally {
		await act(async () => root.unmount());
		host.remove();
	}
});
