// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from "vitest";
import { findSameSourceScreens, PENDING_IMPORT_KEY, savePendingImport, takePendingImport } from "./importSameSource";

afterEach(() => {
	window.sessionStorage.clear();
	vi.restoreAllMocks();
});

describe("pending import hand-over", () => {
	it("hands the file to the editor of that screen once", () => {
		expect(savePendingImport({ screenId: "3", fileName: "r4.json", text: "{}" })).toBe(true);
		expect(takePendingImport("3")).toEqual({ screenId: "3", fileName: "r4.json", text: "{}" });
		expect(takePendingImport("3")).toBeNull();
	});

	it("ignores a hand-over for another screen or a broken entry, and removes it", () => {
		savePendingImport({ screenId: "4", fileName: "r4.json", text: "{}" });
		expect(takePendingImport("3")).toBeNull();
		expect(window.sessionStorage.getItem(PENDING_IMPORT_KEY)).toBeNull();
		window.sessionStorage.setItem(PENDING_IMPORT_KEY, "{oops");
		expect(takePendingImport("3")).toBeNull();
	});

	it("reports when the browser refuses to store the file", () => {
		vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
			throw new Error("QuotaExceededError");
		});
		expect(savePendingImport({ screenId: "3", fileName: "big.json", text: "x" })).toBe(false);
	});
});

describe("findSameSourceScreens", () => {
	it("looks up only files with a source key and hides lookup failures", async () => {
		const api = {
			findScreenImportSources: vi.fn().mockResolvedValue([{ screenId: 3, screenName: "设备跟踪", importedAt: "x" }]),
		};
		expect(await findSameSourceScreens(null, api)).toEqual([]);
		expect(api.findScreenImportSources).not.toHaveBeenCalled();
		expect(await findSameSourceScreens("gpmc-eqp-tracking", api)).toHaveLength(1);

		vi.spyOn(console, "warn").mockImplementation(() => undefined);
		api.findScreenImportSources.mockRejectedValue(new Error("down"));
		expect(await findSameSourceScreens("gpmc-eqp-tracking", api)).toEqual([]);
	});
});
