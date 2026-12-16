import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const SOURCE = readFileSync(new URL("./DataProductsPage.tsx", import.meta.url), "utf8");
const FORM = readFileSync(new URL("./data-products/DataProductFormModal.tsx", import.meta.url), "utf8");
const DRAWER = readFileSync(new URL("./data-products/DataProductDetailDrawer.tsx", import.meta.url), "utf8");
const MENU_SEED = readFileSync(
	new URL("../../../../dts-admin/src/main/resources/config/data/portal-menu-seed.json", import.meta.url),
	"utf8",
);
const ROLE_DEFAULTS = readFileSync(
	new URL("../../../../dts-admin/src/main/resources/config/data/role-menu-defaults.json", import.meta.url),
	"utf8",
);

test("data products page is a paged table with a detail drawer, publish and offline", () => {
	assert.match(SOURCE, /<CompactTable/);
	assert.match(SOURCE, /publishDataProduct/);
	assert.match(SOURCE, /offlineDataProduct/);
	assert.match(SOURCE, /至少需要一个成员资产才能发布/);
	assert.match(SOURCE, /DataProductDetailDrawer/);
});

test("members are picked from the asset catalog and indicator list, not typed as free text", () => {
	assert.match(FORM, /listCatalogAssetsV2/);
	assert.match(FORM, /listIndicators/);
	assert.match(FORM, /name="assetIds"/);
	assert.match(FORM, /name="indicatorIds"/);
	assert.doesNotMatch(FORM, /mode="tags"/);
});

test("new products default to internal without a level selector; department comes from the directory", () => {
	assert.match(FORM, /name="classification" hidden/);
	assert.match(FORM, /classification: product .*"INTERNAL"/);
	assert.match(FORM, /PRODUCT_LEVEL_OPTIONS/);
	assert.doesNotMatch(FORM, /SENSITIVE/);
	assert.match(FORM, /name="ownerDept"[\s\S]*<Select/);
	assert.doesNotMatch(FORM, /name="lifecycleStatus"|name="visibility"|name="consumerEntry"/);
});

test("detail drawer shows members and the data APIs that serve them", () => {
	for (const label of ["基本信息", "成员", "对外接口", "已删除或无权查看的资产"]) {
		assert.match(DRAWER, new RegExp(label));
	}
});

test("data products page is reachable from the data asset portal menu", () => {
	assert.match(MENU_SEED, /"title": "数据产品"/);
	assert.match(MENU_SEED, /"externalLink": "\/catalog\/data-products"/);
	assert.match(ROLE_DEFAULTS, /"code": "sys\.nav\.portal\.dataPortalProducts"/);
	assert.match(ROLE_DEFAULTS, /"route": "\/catalog\/data-products"/);
});

test("product sharing uses the existing asset and external-app pages", () => {
	assert.match(FORM, /全选当前筛选结果/);
	assert.match(FORM, /getMemberFields/);
	assert.match(FORM, /移除不符合产品访问要求的字段/);
	assert.match(SOURCE, /checkDataProduct/);
	assert.match(SOURCE, /审批系统未接入，操作直接生效/);
	assert.match(DRAWER, /随产品授权/);
});

test("batch publication is reachable from the existing data API page", () => {
	const servicePage = readFileSync(new URL("../services/ApiServicesPage.tsx", import.meta.url), "utf8");
	assert.match(servicePage, /DATA_PRODUCTS_PATH = "\/catalog\/data-products"/);
	assert.match(servicePage, /<Button href=\{productsHref\} onClick=\{openProducts\}>\s*按产品批量发布/);
});
