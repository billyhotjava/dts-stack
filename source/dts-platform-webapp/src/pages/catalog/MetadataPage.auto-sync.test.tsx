// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const api = vi.hoisted(() => ({
	getCatalogSyncConfig: vi.fn(),
	getCatalogSyncStatus: vi.fn(),
	getTechMetadataTableDetail: vi.fn(),
	getTechMetadataTables: vi.fn(),
	listCatalogSyncPipelines: vi.fn(),
	listCatalogSyncRuns: vi.fn(),
	listSchemaDriftEvents: vi.fn(),
	triggerCatalogSync: vi.fn(),
}));
vi.mock("@/api/platformApi", () => api);
vi.mock("@/hooks/useModuleManageAccess", () => ({ useCatalogManageAccess: () => true }));
vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: vi.fn() }) }));
vi.mock("@/components/table", () => ({ CompactTable: () => null, actionColumn: (value: unknown) => value }));
import MetadataPage from "./MetadataPage";

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
	vi.useFakeTimers();
	vi.clearAllMocks();
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: () => ({
			matches: false,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
		}),
	});
	api.getCatalogSyncConfig.mockResolvedValue({ autoSyncEnabled: true, autoSyncCron: "0 0 3 * * *" });
	api.getCatalogSyncStatus.mockResolvedValue({
		jdbc: { inProgress: false, last: { timestamp: "2026-10-15T01:00:00Z" } },
	});
	api.listCatalogSyncPipelines.mockResolvedValue([
		{ id: "lake-1", sourceId: "lake-1", integration: "JDBC", name: "默认数据湖" },
	]);
	api.listCatalogSyncRuns.mockResolvedValue([]);
	api.listSchemaDriftEvents.mockResolvedValue([]);
	api.getTechMetadataTables.mockResolvedValue({
		items: [{ fqn: "catalog:table-1", name: "ods_orders" }],
		metadataSource: "catalog",
	});
	api.getTechMetadataTableDetail.mockResolvedValue({ found: false });
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.useRealTimers();
});

it("refreshes source tables, details and history when automatic collection completes", async () => {
	await act(async () => root.render(<MetadataPage />));
	api.getTechMetadataTables.mockClear();
	api.getTechMetadataTableDetail.mockClear();
	api.listCatalogSyncPipelines.mockClear();
	api.listCatalogSyncRuns.mockClear();
	api.getCatalogSyncStatus.mockResolvedValue({
		jdbc: { inProgress: false, last: { timestamp: "2026-10-15T02:00:00Z" } },
	});
	await act(async () => vi.advanceTimersByTimeAsync(5000));
	expect(api.getTechMetadataTables).toHaveBeenCalledWith(expect.objectContaining({ sourceId: "lake-1" }));
	expect(api.getTechMetadataTableDetail).toHaveBeenCalledWith("catalog:table-1");
	expect(api.listCatalogSyncPipelines).toHaveBeenCalled();
	expect(api.listCatalogSyncRuns).toHaveBeenCalledWith(expect.objectContaining({ sourceId: "lake-1" }));
});

it("does not reload table metadata on unchanged status polls", async () => {
	await act(async () => root.render(<MetadataPage />));
	api.getTechMetadataTables.mockClear();
	await act(async () => vi.advanceTimersByTimeAsync(10000));
	expect(api.getTechMetadataTables).not.toHaveBeenCalled();
});

it("refresh task also refreshes the selected source table list", async () => {
	await act(async () => root.render(<MetadataPage />));
	api.getTechMetadataTables.mockClear();
	const refresh = Array.from(container.querySelectorAll("button")).find((button) =>
		button.textContent?.includes("刷新任务"),
	);
	expect(refresh).toBeDefined();
	await act(async () => refresh?.click());
	expect(api.getTechMetadataTables).toHaveBeenCalledWith(expect.objectContaining({ sourceId: "lake-1" }));
});

it("starts only the OpenMetadata sync for the OpenMetadata task and refreshes when it completes", async () => {
	api.listCatalogSyncPipelines.mockResolvedValue([
		{ id: "openmetadata", integration: "OPENMETADATA", name: "技术元数据同步", source: "OpenMetadata" },
	]);
	api.getCatalogSyncStatus.mockResolvedValue({
		openmetadata: { inProgress: false, last: { timestamp: "2026-12-05T03:00:00Z" } },
	});
	api.triggerCatalogSync.mockResolvedValue({});
	await act(async () => root.render(<MetadataPage />));
	expect(api.listCatalogSyncRuns).toHaveBeenCalledWith(expect.objectContaining({ integration: "OPENMETADATA" }));

	const trigger = Array.from(container.querySelectorAll("button")).find((button) =>
		button.textContent?.includes("立即采集"),
	);
	expect(trigger).toBeDefined();
	await act(async () => trigger?.click());
	expect(api.triggerCatalogSync).toHaveBeenCalledWith(
		expect.objectContaining({ includePrimary: false, includeJdbc: false, includeOpenMetadata: true }),
	);

	api.listCatalogSyncRuns.mockClear();
	api.getCatalogSyncStatus.mockResolvedValue({
		openmetadata: { inProgress: false, last: { timestamp: "2026-12-05T03:05:00Z" } },
	});
	await act(async () => vi.advanceTimersByTimeAsync(5000));
	expect(api.listCatalogSyncRuns).toHaveBeenCalledWith(expect.objectContaining({ integration: "OPENMETADATA" }));
});
