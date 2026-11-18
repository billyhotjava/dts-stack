import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const ASSET_LEDGER_VIEW = readFileSync(new URL("./assets/AssetLedgerView.tsx", import.meta.url), "utf8");
const DATA_PRODUCTS_SOURCE = readFileSync(new URL("./DataProductsPage.tsx", import.meta.url), "utf8");
const WORKBENCH_SOURCE = readFileSync(new URL("../workbench/index.tsx", import.meta.url), "utf8");
const DATA_MANAGEMENT_SOURCE = readFileSync(
	new URL("../workbench/DataManagementWorkbenchPage.tsx", import.meta.url),
	"utf8",
);
const STATIC_ROUTES = readFileSync(
	new URL("../../routes/sections/dashboard/static-routes.tsx", import.meta.url),
	"utf8",
);
const DYNAMIC_RESOLVER = readFileSync(
	new URL("../../routes/sections/dashboard/dynamic-resolver.tsx", import.meta.url),
	"utf8",
);

test("Sprint-49 F2 keeps the asset table stable and delegates consumption to detail", () => {
	assert.match(ASSET_LEDGER_VIEW, /<CompactTable<AssetDirectoryRow>/);
	assert.match(ASSET_LEDGER_VIEW, /className="catalog-assets-table"/);
	assert.match(ASSET_LEDGER_VIEW, /router\.push\(`\/catalog\/datasets\/\$\{row\.id\}`\)/);
	assert.doesNotMatch(ASSET_LEDGER_VIEW, /Dropdown|更多|catalog\/data-products\?assetId|services\/apis\?assetId/);
});

test("Sprint-49 F2 data products hand consumption over to their real data APIs", () => {
	// Sprint110 F7: the free-text consumer entry and the workbench jump were replaced by the data APIs that
	// serve member assets, their external address and the apps granted in 共享交换 → 外部应用.
	const DRAWER_SOURCE = readFileSync(new URL("./data-products/DataProductDetailDrawer.tsx", import.meta.url), "utf8");
	assert.match(DRAWER_SOURCE, /对外接口/);
	assert.match(DRAWER_SOURCE, /externalAppsApi[\s\S]*\.apiUsage\(/);
	assert.match(DRAWER_SOURCE, /已授权应用/);
	assert.doesNotMatch(DATA_PRODUCTS_SOURCE, /consumerEntry|DEFAULT_CONSUMER_ENTRY/);
});

test("Sprint-49 F2 routes business consumption into the single personalized workbench", () => {
	assert.match(WORKBENCH_SOURCE, /activeSection === "data-management" \|\| activeSection === "consumption"/);
	assert.match(WORKBENCH_SOURCE, /const productId = searchParams\.get\("productId"\)/);
	assert.match(WORKBENCH_SOURCE, /focus=\{activeSection === "consumption" \? "consumption" : "data-management"\}/);
	assert.match(DATA_MANAGEMENT_SOURCE, /focus\?:\s*"data-management" \| "consumption"/);
	assert.match(DATA_MANAGEMENT_SOURCE, /productId\?:\s*string \| null/);
	assert.match(DATA_MANAGEMENT_SOURCE, /data-testid=\{isConsumptionFocus/);
	assert.match(DATA_MANAGEMENT_SOURCE, /"data-consumption-workbench-section"/);
	assert.match(DATA_MANAGEMENT_SOURCE, /消费发布/);
	assert.match(DATA_MANAGEMENT_SOURCE, /productId/);
});

test("Sprint-49 F2 preserves legacy services consumption query context during redirects", () => {
	assert.match(STATIC_ROUTES, /WorkbenchSectionRedirect/);
	assert.match(STATIC_ROUTES, /section="consumption"/);
	assert.match(STATIC_ROUTES, /next\.set\("section", section\)/);
	assert.match(DYNAMIC_RESOLVER, /buildDirectRedirectPath/);
	assert.match(DYNAMIC_RESOLVER, /next\.set\("section", section\)/);
	assert.match(DYNAMIC_RESOLVER, /location\.search/);
});
