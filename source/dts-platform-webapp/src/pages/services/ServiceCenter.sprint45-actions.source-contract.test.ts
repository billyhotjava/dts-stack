import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import test from "node:test";

const API_SOURCE = readFileSync(new URL("./ApiServicesPage.tsx", import.meta.url), "utf8");
const DYNAMIC_RESOLVER = readFileSync(
	new URL("../../routes/sections/dashboard/dynamic-resolver.tsx", import.meta.url),
	"utf8",
);
const MENU_SEED = readFileSync(
	new URL("../../../../dts-admin/src/main/resources/config/data/portal-menu-seed.json", import.meta.url),
	"utf8",
);
const TOKENS_SOURCE = readFileSync(new URL("./TokensPage.tsx", import.meta.url), "utf8");

test("Sprint-111 API service page publishes data APIs and previews real rows", () => {
	for (const action of ["新建 API", "试查", "发布", "下线", "对外地址", "/openapi/data/v1/"]) {
		assert.match(API_SOURCE, new RegExp(action));
	}
	assert.match(API_SOURCE, /apiServicesService\.tryInvoke/);
	assert.match(API_SOURCE, /apiServicesService\.publish/);
	assert.match(API_SOURCE, /apiServicesService\.disable/);
	// The code is the external address and the grant key: format-checked and locked after creation.
	assert.match(API_SOURCE, /CODE_PATTERN/);
	assert.match(API_SOURCE, /disabled=\{Boolean\(editing\)\}/);
	assert.match(API_SOURCE, /suggestApiCode/);
	// D4: limits are per external application only; no fake or always-disabled actions remain.
	for (const removed of [/QPS 限制/, /日调用限制/, /HTTP 方法/, /测试调用/, /查看审计/, /查看调用/, /新增 API/]) {
		assert.doesNotMatch(API_SOURCE, removed);
	}
});

test("the data push prototype is retired; data products live only under the asset catalog", () => {
	assert.equal(existsSync(new URL("./DataProductsPage.tsx", import.meta.url)), false);
	assert.doesNotMatch(DYNAMIC_RESOLVER, /"\/services\/products"/);
	assert.doesNotMatch(MENU_SEED, /serviceOutbound|"\/services\/products"/);
	assert.match(MENU_SEED, /"externalLink": "\/catalog\/data-products"/);
});

test("Sprint-111 sharing page only manages external applications (no personal tokens)", () => {
	assert.match(TOKENS_SOURCE, /ExternalAppsPanel/);
	assert.match(TOKENS_SOURCE, /hasInstituteAdminRole/);
	assert.match(TOKENS_SOURCE, /无权限/);
	for (const removed of [/我的令牌"/, /生成令牌/, /listMyTokens/, /createToken/, /deleteToken/, /<Tabs/]) {
		assert.doesNotMatch(TOKENS_SOURCE, removed);
	}
});
