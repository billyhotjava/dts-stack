// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DataSourceConfig } from "../types";

const runDatasetQuery = vi.fn();

vi.mock("../../../api/analyticsApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("../../../api/analyticsApi")>();
	return {
		...actual,
		analyticsApi: { ...actual.analyticsApi, runDatasetQuery: (...args: unknown[]) => runDatasetQuery(...args) },
	};
});

const { dedupe, isSqlSourceReady, useCardDataSource } = await import("./useCardDataSource");

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

type HookResult = ReturnType<typeof useCardDataSource>;

function sqlSource(query: string, databaseId?: number): DataSourceConfig {
	return { type: "sql", sourceType: "sql", sqlConfig: { databaseId, query } };
}

describe("useCardDataSource SQL source (S10DC-179)", () => {
	let container: HTMLDivElement;
	let root: Root;
	let latest: HookResult | null = null;

	function Probe({ dataSource }: { dataSource?: DataSourceConfig }) {
		latest = useCardDataSource(dataSource);
		return null;
	}

	beforeEach(() => {
		runDatasetQuery.mockReset();
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
		latest = null;
	});

	it("does not query or report an error before a database is selected", async () => {
		await act(async () => root.render(<Probe dataSource={sqlSource("select 1")} />));

		expect(runDatasetQuery).not.toHaveBeenCalled();
		expect(latest?.error).toBeNull();
		expect(latest?.loading).toBe(false);
		expect(latest?.data).toBeNull();
	});

	it("queries once the database and SQL are configured", async () => {
		runDatasetQuery.mockResolvedValue({ data: { cols: [{ name: "one" }], rows: [[1]] } });

		await act(async () => root.render(<Probe dataSource={sqlSource("select 1 as one /* ready */", 3)} />));

		expect(runDatasetQuery).toHaveBeenCalledTimes(1);
		expect(runDatasetQuery.mock.calls[0][0]).toMatchObject({
			database: 3,
			native: { query: "select 1 as one /* ready */" },
		});
		expect(latest?.error).toBeNull();
		expect(latest?.data?.rows).toEqual([[1]]);
	});

	it("treats a missing database or blank SQL as not ready", () => {
		expect(isSqlSourceReady(sqlSource("select 1"))).toBe(false);
		expect(isSqlSourceReady(sqlSource("   ", 3))).toBe(false);
		expect(isSqlSourceReady(sqlSource("select 1", 3))).toBe(true);
	});
});

describe("dedupe", () => {
	it("lets the fetcher skip work no component wants any more", async () => {
		let current = true;
		let sawWanted: boolean[] = [];
		const pending = dedupe(
			"k-skip",
			() => current,
			async (stillWanted) => {
				await Promise.resolve();
				sawWanted = [stillWanted()];
				return { cols: [], rows: [] };
			},
		);
		current = false;
		await pending;
		expect(sawWanted).toEqual([false]);
	});

	it("keeps a shared request alive while any joined component still wants it", async () => {
		let firstWanted = true;
		let observed: boolean | null = null;
		const first = dedupe(
			"k-shared",
			() => firstWanted,
			async (stillWanted) => {
				await Promise.resolve();
				await Promise.resolve();
				observed = stillWanted();
				return { cols: [], rows: [] };
			},
		);
		const second = dedupe(
			"k-shared",
			() => true,
			async () => {
				throw new Error("joined request must reuse the in-flight promise");
			},
		);
		firstWanted = false;
		await Promise.all([first, second]);
		expect(observed).toBe(true);
	});
});
