// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { listColumns, listDatasources, listSchemas, listTables, searchCatalog } from "../api/sqlIdeCatalog";
import { SchemaTree } from "./SchemaTree";

vi.mock("../api/sqlIdeCatalog", () => ({
	listDatasources: vi.fn(),
	listSchemas: vi.fn(),
	listTables: vi.fn(),
	listColumns: vi.fn().mockResolvedValue([]),
	searchCatalog: vi.fn(),
}));
vi.mock("./TableDetailPopover", () => ({
	TableDetailPopover: ({ children }: { children: React.ReactNode }) => children,
}));
vi.mock("./SchemaContextMenu", () => ({ TableContextMenu: ({ children }: { children: React.ReactNode }) => children }));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
window.matchMedia = vi.fn().mockImplementation((media) => ({
	matches: false,
	media,
	addListener() {},
	removeListener() {},
	addEventListener() {},
	removeEventListener() {},
}));
globalThis.ResizeObserver = class {
	observe() {}
	unobserve() {}
	disconnect() {}
};

let root: Root;
let host: HTMLDivElement;
let client: QueryClient;
const datasource = { id: "ds-1", name: "warehouse", engine: "POSTGRESQL", label: "数仓" };
const table = (name: string) => ({ name, type: "TABLE", comment: null, rowCountEstimate: null });

async function settle(check: () => void) {
	for (let i = 0; i < 100; i++) {
		await act(async () => {
			await new Promise((resolve) => setTimeout(resolve, 10));
		});
		try {
			check();
			return;
		} catch (error) {
			if (i === 99) throw error;
		}
	}
}
async function render(datasourceId: string | null = "ds-1", onDatasourceChange = vi.fn()) {
	await act(async () =>
		root.render(
			<QueryClientProvider client={client}>
				<SchemaTree datasourceId={datasourceId} onDatasourceChange={onDatasourceChange} />
			</QueryClientProvider>,
		),
	);
	return onDatasourceChange;
}
function refreshButton() {
	const button = Array.from(host.querySelectorAll("button")).find((button) => button.textContent?.includes("刷新库表"));
	expect(button, "库表刷新入口").toBeDefined();
	return button as HTMLButtonElement;
}
async function expand() {
	await settle(() => expect(host.textContent).toContain("public"));
	await act(async () => (host.querySelector('[title="public"]') as HTMLElement).click());
}

beforeEach(() => {
	vi.resetAllMocks();
	vi.mocked(listColumns).mockResolvedValue([]);
	vi.mocked(listDatasources).mockResolvedValue([datasource]);
	vi.mocked(listSchemas).mockResolvedValue([{ name: "public", catalog: null }]);
	vi.mocked(listTables).mockResolvedValue([table("old_table")]);
	vi.mocked(searchCatalog).mockResolvedValue([]);
	client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
});
afterEach(async () => {
	await act(async () => root.unmount());
	client.clear();
	host.remove();
});

describe("SQL catalog refresh", () => {
	it("reloads an expanded schema and removes dropped tables without changing datasource", async () => {
		const onChange = await render();
		await expand();
		await settle(() => expect(host.textContent).toContain("old_table"));
		onChange.mockClear();
		vi.mocked(listTables).mockResolvedValue([table("new_ods_table"), table("new_published_model")]);
		await act(async () => refreshButton().click());
		await settle(() => {
			expect(host.textContent).toContain("new_ods_table");
			expect(host.textContent).toContain("new_published_model");
			expect(host.textContent).not.toContain("old_table");
		});
		expect(listSchemas).toHaveBeenCalledTimes(2);
		expect(listDatasources).toHaveBeenCalledTimes(2);
		expect(onChange).not.toHaveBeenCalled();
	});

	it("invalidates unopened tables and columns only for the current datasource", async () => {
		const current = ["sqlide", "catalog", "tables", "ds-1", "unopened"];
		const columns = ["sqlide", "catalog", "columns", "ds-1", "public.old_table"];
		const other = ["sqlide", "catalog", "tables", "ds-2", "public"];
		for (const key of [current, columns, other]) client.setQueryData(key, []);
		await render();
		await settle(() => expect(host.textContent).toContain("public"));
		await act(async () => refreshButton().click());
		await settle(() => expect(refreshButton().disabled).toBe(false));
		expect(client.getQueryState(current)?.isInvalidated).toBe(true);
		expect(client.getQueryState(columns)?.isInvalidated).toBe(true);
		expect(client.getQueryState(other)?.isInvalidated).toBe(false);
	});

	it("refreshes search results while keeping the search text", async () => {
		await render();
		const input = host.querySelector('input[placeholder="搜索表/列…"]') as HTMLInputElement;
		await act(async () => {
			Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(input, "ods");
			input.dispatchEvent(new Event("input", { bubbles: true }));
		});
		await settle(() => expect(searchCatalog).toHaveBeenCalledWith("ds-1", "ods"));
		vi.mocked(searchCatalog).mockResolvedValue([{ schema: "public", table: "ods_added", column: null, type: "TABLE" }]);
		await act(async () => refreshButton().click());
		await settle(() => expect(host.textContent).toContain("ods_added"));
		expect(input.value).toBe("ods");
	});

	it("reports a failed refresh and permits retry without losing the cached tree", async () => {
		await render();
		await expand();
		await settle(() => expect(host.textContent).toContain("old_table"));
		vi.mocked(listSchemas).mockRejectedValueOnce(new Error("catalog unavailable"));
		await act(async () => refreshButton().click());
		await settle(() => {
			expect(host.querySelector('[role="alert"]')?.textContent).toContain("库表刷新失败");
			expect(refreshButton().disabled).toBe(false);
			expect(host.textContent).toContain("old_table");
		});
		await act(async () => refreshButton().click());
		await settle(() => expect(host.querySelector('[role="alert"]')).toBeNull());
	});

	it("disables refresh while pending and handles an empty schema without a render loop", async () => {
		vi.mocked(listTables).mockResolvedValue([]);
		await render();
		await expand();
		await settle(() => expect(listTables).toHaveBeenCalledTimes(1));
		let complete!: (value: Awaited<ReturnType<typeof listSchemas>>) => void;
		vi.mocked(listSchemas).mockImplementationOnce(
			() =>
				new Promise((resolve) => {
					complete = resolve;
				}),
		);
		await act(async () => refreshButton().click());
		expect(refreshButton().disabled).toBe(true);
		await act(async () => refreshButton().click());
		expect(listSchemas).toHaveBeenCalledTimes(2);
		await act(async () => complete([{ name: "public", catalog: null }]));
		await settle(() => expect(refreshButton().disabled).toBe(false));
		expect(listTables).toHaveBeenCalledTimes(2);
	});

	it("disables refresh when no datasource is available", async () => {
		vi.mocked(listDatasources).mockResolvedValue([]);
		await render(null);
		expect(refreshButton().disabled).toBe(true);
		expect(listSchemas).not.toHaveBeenCalled();
	});
});
