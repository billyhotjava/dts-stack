// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	initialize: vi.fn(),
	create: vi.fn(),
	inventory: vi.fn(),
	save: vi.fn(),
	assets: vi.fn(),
	tables: vi.fn(),
}));
vi.mock("@/api/modelSpecApi", () => ({ initializeModelSpecCreationContext: mocks.initialize }));
vi.mock("@/api/warehousePlanApi", () => ({
	createWarehousePlan: mocks.create,
	getWarehousePlanSources: mocks.inventory,
	saveWarehousePlanSources: mocks.save,
}));
vi.mock("@/api/platformApi", () => ({ listCatalogAssetsV2: mocks.assets, listTablesByDataset: mocks.tables }));
import { ModelSourceInventoryDialog } from "./ModelSourceInventoryDialog";

const source = {
	bindingId: "source-1",
	sourceType: "CATALOG_TABLE",
	sourceId: "asset-1",
	locator: { assetId: "asset-1" },
	confirmationStatus: "CONFIRMED",
	resolutionStatus: "AVAILABLE",
	freshness: "CURRENT",
	displayName: "ods_progress_measure_v2",
};
const inventory = (bindings: unknown[] = [], version = 7) => ({
	bindings,
	version,
	readiness: "READY",
	issues: [],
	etag: "sources:" + version,
});
let host: HTMLDivElement;
let root: Root;
let changed: ReturnType<typeof vi.fn>;
beforeEach(() => {
	vi.resetAllMocks();
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
	changed = vi.fn();
	mocks.initialize.mockResolvedValue({ planId: "planning-public", departmentCode: "1204", writable: true });
	mocks.create.mockResolvedValue({ planId: "wrong-asset-named-plan" });
	mocks.inventory.mockResolvedValue(inventory());
	mocks.save.mockResolvedValue(inventory([source], 8));
	mocks.assets.mockResolvedValue({ content: [{ legacyDatasetId: "dataset-1", displayName: "项目ODS" }] });
	mocks.tables.mockResolvedValue({ content: [{ id: "asset-1", name: "ods_progress_measure_v2" }] });
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});
async function pickSource() {
	await act(async () =>
		root.render(<ModelSourceInventoryDialog planId="" onClose={vi.fn()} onSourcesChanged={changed} />),
	);
	for (const [label, value] of [
		["来源数据集", "dataset-1"],
		["可登记物理表", "asset-1"],
	]) {
		await act(async () => {
			const select = host.querySelector<HTMLSelectElement>(`select[aria-label="${label}"]`)!;
			select.value = value;
			select.dispatchEvent(new Event("change", { bubbles: true }));
		});
	}
}
async function register() {
	const button = Array.from(host.querySelectorAll("button")).find((b) => b.textContent?.includes("登记并确认"));
	expect(button).toBeDefined();
	await act(async () => button!.click());
}
it("initializes the department public layer before independently registering its first ODS source", async () => {
	await pickSource();
	await register();
	expect(mocks.initialize).toHaveBeenCalledOnce();
	expect(mocks.create).not.toHaveBeenCalled();
	expect(mocks.save).toHaveBeenCalledWith("planning-public", 7, [
		{
			sourceType: "CATALOG_TABLE",
			locator: { assetId: "asset-1" },
			confirmationStatus: "CONFIRMED",
			exclusionReason: null,
		},
	]);
	expect(changed).toHaveBeenCalledWith([source], "planning-public");
});
it("preserves other sources when initialization returns an existing department public layer", async () => {
	const other = { ...source, bindingId: "other", sourceId: "asset-2", locator: { assetId: "asset-2" } };
	mocks.inventory.mockResolvedValue(inventory([other], 12));
	await pickSource();
	await register();
	expect(mocks.save).toHaveBeenCalledWith("planning-public", 12, [
		{ bindingId: "other", confirmationStatus: "CONFIRMED", exclusionReason: null },
		{
			sourceType: "CATALOG_TABLE",
			locator: { assetId: "asset-1" },
			confirmationStatus: "CONFIRMED",
			exclusionReason: null,
		},
	]);
	expect(mocks.create).not.toHaveBeenCalled();
});
it("does not register an ODS source into a read-only department public layer", async () => {
	mocks.initialize.mockResolvedValue({ planId: "planning-public", departmentCode: "1204", writable: false });
	await pickSource();
	await register();
	expect(mocks.save).not.toHaveBeenCalled();
	expect(changed).not.toHaveBeenCalled();
	expect(host.textContent).toContain("部门公共层当前不可写");
});
it("reuses the initialized public layer after source registration fails instead of creating another context", async () => {
	mocks.save.mockRejectedValueOnce(new Error("source version conflict"));
	await pickSource();
	await register();
	expect(mocks.save).toHaveBeenCalledOnce();
	expect(changed).not.toHaveBeenCalled();
	await register();
	expect(mocks.initialize).toHaveBeenCalledOnce();
	expect(mocks.create).not.toHaveBeenCalled();
	expect(mocks.save).toHaveBeenCalledTimes(2);
	expect(changed).toHaveBeenCalledWith([source], "planning-public");
});
