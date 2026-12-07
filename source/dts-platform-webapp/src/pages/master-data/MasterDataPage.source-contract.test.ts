import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const readSource = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");

test("master data uses one authorized data governance menu and its translated title", () => {
	const seed = JSON.parse(readSource("../../../../dts-admin/src/main/resources/config/data/portal-menu-seed.json"));
	const governance = seed.portalNavSections.find((section: { key: string }) => section.key === "governance");
	const entries = governance.children.filter((entry: { key: string }) => entry.key === "master-data");
	assert.equal(entries.length, 1);
	assert.equal(entries[0].externalLink, "/governance/master-data");
	assert.equal(entries[0].titleKey, "sys.nav.portal.governanceMasterData");
	for (const [locale, title] of [
		["zh_CN", "主数据管理"],
		["en_US", "Master data management"],
	]) {
		const resources = JSON.parse(readSource(`../../locales/lang/${locale}/sys.json`));
		assert.equal(resources.sys.nav.portal.governanceMasterData, title);
	}
	for (const file of ["static-routes.tsx", "dynamic-resolver.tsx"]) {
		assert.doesNotMatch(readSource(`../../routes/sections/dashboard/${file}`), /governance\/master-data/);
	}
});

test("read-only master data tabs use existing directory and source selection readers", () => {
	const page = readSource("./MasterDataPage.tsx");
	assert.match(page, /<DataDomainsPanel\s*\/>/);
	assert.match(page, /<ErpSourcesPanel\s*\/>/);
	assert.match(readSource("./DataDomainsPanel.tsx"), /\bgetDomainTree\(\)/);
	assert.match(
		readSource("./ErpSourcesPanel.tsx"),
		/dataSourcesService\.selections\(\{ capability: "INGESTION_SOURCE" \}\)/,
	);
});

test("the existing master data page hosts domain-scoped definitions and business records", () => {
	const page = readSource("./MasterDataPage.tsx");
	const workspace = readSource("./BusinessMasterDataWorkspace.tsx");
	const businessApi = readSource("../../api/services/masterDataBusinessService.ts");
	assert.match(page, /BusinessMasterDataWorkspace[^>]+mode="records"/);
	assert.match(page, /BusinessMasterDataWorkspace[^>]+mode="objects"/);
	assert.match(workspace, /listMasterDataBusinessObjects\(domain\?\.id/);
	assert.match(workspace, /object\.currentVersion != null && object\.definition != null/);
	assert.match(businessApi, /const base = "\/master-data\/business-domains"/);
	assert.match(workspace, /parseObjectDefinitionFile\(content\)/);
	assert.match(workspace, /<ObjectDefinitionsPanel\b/);
	assert.doesNotMatch(workspace, /PROJECT_ARCHIVE|domain_prj|listBusinessObjectTemplates|objectChoices\[0\]/);
	assert.doesNotMatch(businessApi, /\/templates/);
});
