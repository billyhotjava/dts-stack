import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";

const pagePath = new URL("./DataPortalPage.tsx", import.meta.url);
const previewPath = new URL("./ScreenPreviewPage.tsx", import.meta.url);
const apiPath = new URL("../../api/analyticsApi.ts", import.meta.url);
const routesPath = new URL("../../../routes/sections/dashboard/static-routes.tsx", import.meta.url);
const menuSeedPath = new URL(
	"../../../../../dts-admin/src/main/resources/config/data/portal-menu-seed.json",
	import.meta.url,
);
const roleDefaultsPath = new URL(
	"../../../../../dts-admin/src/main/resources/config/data/role-menu-defaults.json",
	import.meta.url,
);
const zhLocalePath = new URL("../../../locales/lang/zh_CN/sys.json", import.meta.url);
const enLocalePath = new URL("../../../locales/lang/en_US/sys.json", import.meta.url);

type MenuNode = {
	key?: string;
	title?: string;
	titleKey?: string;
	externalLink?: string;
	children?: MenuNode[];
};

function child(nodes: MenuNode[] | undefined, key: string): MenuNode | undefined {
	return nodes?.find((node) => node.key === key);
}

test("portal uses the management domain filter and previews published screens by ID", async () => {
	const [page, api, routes] = await Promise.all([pagePath, apiPath, routesPath].map((path) => readFile(path, "utf8")));
	assert.match(page, /listScreens\(\{ publishedOnly: true \}\)/);
	assert.match(page, /Number\(row\.publishedVersionNo\) > 0 && row\.canRead !== false/);
	assert.match(page, /if \(bindingId\) \{\s*const portal = await analyticsApi\.getDataPortal/);
	assert.doesNotMatch(page, /listDashboards|DataPortalEditorDrawer|buildDataPortalTree|screenListColumns\(/);
	assert.match(page, /PortalScreenTree/);
	assert.match(page, /useScreenDomainCatalog/);
	assert.doesNotMatch(page, /CompactTable|返回大屏列表|大屏管理/);
	assert.match(page, /<div className="flex h-full min-h-\[680px\] flex-col">/);
	assert.match(page, /className="min-h-\[620px\] w-full flex-1 border-0 bg-\[#08121f\]"/);
	assert.match(page, /mode=published&fallbackDraft=false/);
	assert.match(api, /updateScreenDisplayOrder/);
	assert.match(routes, /bi\/portal\/item\/:bindingId/);
});

test("screen preview preserves draft default and supports fail-closed published embed mode", async () => {
	const preview = await readFile(previewPath, "utf8");

	assert.match(preview, /previewMode/);
	assert.match(preview, /mode:\s*requestMode/);
	assert.match(preview, /fallbackDraft:\s*explicitModeParam\s*!==\s*["']published["']/);
	assert.match(preview, /isEmbedded/);
	assert.match(preview, /!isEmbedded\s*&&/);
});

test("screen management and data portal keep separate audiences and canonical menu locations", async () => {
	const [seedSource, defaultsSource, zhLocale, enLocale] = await Promise.all([
		readFile(menuSeedPath, "utf8"),
		readFile(roleDefaultsPath, "utf8"),
		readFile(zhLocalePath, "utf8"),
		readFile(enLocalePath, "utf8"),
	]);
	const seed = JSON.parse(seedSource) as { portalNavSections: MenuNode[] };
	const defaults = JSON.parse(defaultsSource) as Array<{ code: string; title: string; route: string }>;
	const consumption = child(seed.portalNavSections, "consumption");
	const screens = child(seed.portalNavSections, "screens");
	const biAnalysis = child(child(consumption?.children, "bi-apps")?.children, "bi");
	const portal = child(biAnalysis?.children, "portal");

	assert.ok(consumption);
	assert.ok(screens);
	assert.equal(child(consumption.children, "screens"), undefined);
	assert.equal(seed.portalNavSections.indexOf(screens), seed.portalNavSections.indexOf(consumption) + 1);
	assert.deepEqual(
		{ title: screens?.title, titleKey: screens?.titleKey, route: screens?.externalLink },
		{ title: "数据大屏", titleKey: "sys.nav.portal.biScreens", route: "/bi/screens" },
	);
	assert.deepEqual(
		{ title: portal?.title, titleKey: portal?.titleKey, route: portal?.externalLink },
		{ title: "数据门户", titleKey: "sys.nav.portal.biPortal", route: "/bi/portal" },
	);
	assert.deepEqual(
		defaults.find((item) => item.code === "sys.nav.portal.biScreens"),
		{ code: "sys.nav.portal.biScreens", title: "数据大屏", route: "/bi/screens", requiredRoles: [] },
	);
	assert.deepEqual(
		defaults.find((item) => item.code === "sys.nav.portal.biPortal"),
		{ code: "sys.nav.portal.biPortal", title: "数据门户", route: "/bi/portal", requiredRoles: [] },
	);
	assert.match(zhLocale, /"biScreens":\s*"数据大屏"/);
	assert.match(zhLocale, /"biPortal":\s*"数据门户"/);
	assert.match(enLocale, /"biScreens":\s*"Data screens"/);
	assert.match(enLocale, /"biPortal":\s*"Data portal"/);
	const dynamicRoutes = await readFile(
		new URL("../../../routes/sections/dashboard/dynamic-resolver.tsx", import.meta.url),
		"utf8",
	);
	assert.match(dynamicRoutes, /"\/consumption\/screens":\s*"\/bi\/screens"/);
});
