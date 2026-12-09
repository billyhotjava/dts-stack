import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const readSource = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");

const submenus = [
	["records", "MasterDataRecordsPage", "governanceMasterDataRecords", "业务记录", "Business records"],
	["objects", "MasterDataObjectsPage", "governanceMasterDataObjects", "业务对象", "Business objects"],
	["approvals", "MasterDataApprovalsPage", "governanceMasterDataApprovals", "审批任务", "Approvals"],
	["directory", "MasterDataDirectoryPage", "governanceMasterDataDirectory", "组织人员", "Organizations & people"],
	["sources", "MasterDataSourcesPage", "governanceMasterDataSources", "数据域与来源", "Domains & sources"],
] as const;

test("master data is one data governance menu with five translated submenus", () => {
	const seed = JSON.parse(readSource("../../../../dts-admin/src/main/resources/config/data/portal-menu-seed.json"));
	const governance = seed.portalNavSections.find((section: { key: string }) => section.key === "governance");
	const entries = governance.children.filter((entry: { key: string }) => entry.key === "master-data");
	assert.equal(entries.length, 1);
	assert.equal(entries[0].externalLink, undefined);
	assert.equal(entries[0].titleKey, "sys.nav.portal.governanceMasterData");
	assert.deepEqual(
		entries[0].children.map((child: { key: string; externalLink: string; titleKey: string }) => [
			child.key,
			child.externalLink,
			child.titleKey,
		]),
		submenus.map(([key, , titleKey]) => [key, `/governance/master-data/${key}`, `sys.nav.portal.${titleKey}`]),
	);
	const menuService = readSource(
		"../../../../dts-admin/src/main/java/com/yuzhi/dts/admin/service/PortalMenuService.java",
	);
	for (const [key, page] of submenus) {
		assert.match(
			menuService,
			new RegExp(`"governance\\.master-data\\.${key}"[^;]*MASTER_DATA_COMPONENTS \\+ "${page}"`),
		);
		assert.match(readSource(`./${page}.tsx`), new RegExp(`export default function ${page}\\b`));
	}
	for (const [locale, title, index] of [
		["zh_CN", "主数据管理", 3],
		["en_US", "Master data management", 4],
	] as const) {
		const portal = JSON.parse(readSource(`../../locales/lang/${locale}/sys.json`)).sys.nav.portal;
		assert.equal(portal.governanceMasterData, title);
		for (const submenu of submenus) assert.equal(portal[submenu[2]], submenu[index]);
	}
	assert.doesNotMatch(readSource("../../routes/sections/dashboard/static-routes.tsx"), /governance\/master-data/);
});

test("object creation, detail and editing are routed pages instead of drawers", () => {
	const resolver = readSource("../../routes/sections/dashboard/dynamic-resolver.tsx");
	for (const [path, page] of [
		["/governance/master-data", "MasterDataPage"],
		["/governance/master-data/objects/new", "MasterDataObjectCreatePage"],
		["/governance/master-data/objects/:domainId/:objectCode", "MasterDataObjectDetailPage"],
		["/governance/master-data/objects/:domainId/:objectCode/edit", "MasterDataObjectEditPage"],
	]) {
		assert.ok(resolver.includes(`"${path}": "/pages/master-data/${page}"`), path);
	}
	assert.match(
		resolver,
		/startsWith\("\/governance\/master-data\/objects\/"\)\) return "\/governance\/master-data\/objects"/,
	);
	assert.match(readSource("./MasterDataPage.tsx"), /<Navigate to=\{legacyMasterDataTarget\(search\)\} replace \/>/);
	for (const page of [
		"MasterDataObjectsPage",
		"MasterDataObjectCreatePage",
		"MasterDataObjectDetailPage",
		"MasterDataObjectEditPage",
		"ObjectDefinitionsPanel",
	]) {
		assert.doesNotMatch(readSource(`./${page}.tsx`), /\bDrawer\b/, page);
	}
	assert.match(readSource("./MasterDataObjectCreatePage.tsx"), /parseObjectDefinitionFile\(await file\.text\(\)\)/);
	assert.match(readSource("./MasterDataObjectEditPage.tsx"), /<ObjectDefinitionEditor\b/);
	assert.match(readSource("./MasterDataObjectDetailPage.tsx"), /<ObjectDefinitionsPanel\b/);
});

test("business records and approvals use the domain-scoped business API", () => {
	const businessApi = readSource("../../api/services/masterDataBusinessService.ts");
	assert.match(businessApi, /const base = "\/master-data\/business-domains"/);
	assert.match(businessApi, /url: `\$\{base\}\/approvals`,\s*params: provider \? \{ scope, provider \} : \{ scope \}/);
	assert.doesNotMatch(businessApi, /\/templates/);
	assert.match(readSource("./masterDataScope.tsx"), /listMasterDataBusinessObjects\(domainId/);
	const records = readSource("./MasterDataRecordsPage.tsx");
	assert.match(records, /object\.currentVersion != null && object\.definition != null/);
	assert.match(records, /<BusinessRecordPanel\b/);
	assert.match(readSource("./MasterDataApprovalsPage.tsx"), /listMasterDataApprovals\(scope/);
	for (const page of ["MasterDataRecordsPage", "MasterDataObjectsPage", "MasterDataApprovalsPage"]) {
		assert.doesNotMatch(readSource(`./${page}.tsx`), /PROJECT_ARCHIVE|domain_prj|objectChoices\[0\]/, page);
	}
});

test("read-only directory and source pages reuse existing readers", () => {
	const sources = readSource("./MasterDataSourcesPage.tsx");
	assert.match(sources, /<DataDomainsPanel\s*\/>/);
	assert.match(sources, /<ErpSourcesPanel\s*\/>/);
	assert.match(readSource("./DataDomainsPanel.tsx"), /\bgetDomainTree\(\)/);
	assert.match(
		readSource("./ErpSourcesPanel.tsx"),
		/dataSourcesService\.selections\(\{ capability: "INGESTION_SOURCE" \}\)/,
	);
});
