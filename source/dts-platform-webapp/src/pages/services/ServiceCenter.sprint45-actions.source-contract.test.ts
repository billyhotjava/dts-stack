import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const API_SOURCE = readFileSync(new URL("./ApiServicesPage.tsx", import.meta.url), "utf8");
const PRODUCTS_SOURCE = readFileSync(new URL("./DataProductsPage.tsx", import.meta.url), "utf8");
const TOKENS_SOURCE = readFileSync(new URL("./TokensPage.tsx", import.meta.url), "utf8");

test("Sprint-111 API service page publishes data APIs and previews real rows", () => {
	for (const action of ["新建 API", "试查", "发布", "下线", "对外地址", "/openapi/data/v1/"]) {
		assert.match(API_SOURCE, new RegExp(action));
	}
	assert.match(API_SOURCE, /apiServicesService\.tryInvoke/);
	assert.match(API_SOURCE, /apiServicesService\.publish/);
	assert.match(API_SOURCE, /apiServicesService\.disable/);
	// D4: limits are per external application only; no fake or always-disabled actions remain.
	for (const removed of [/QPS 限制/, /日调用限制/, /HTTP 方法/, /测试调用/, /查看审计/, /查看调用/, /新增 API/]) {
		assert.doesNotMatch(API_SOURCE, removed);
	}
});

test("Sprint-45 service data product page uses unified data product lifecycle wording", () => {
	for (const action of ["新建数据产品", "查看来源资产", "配置消费方式", "发布", "下线"]) {
		assert.match(PRODUCTS_SOURCE, new RegExp(action));
	}
	assert.doesNotMatch(PRODUCTS_SOURCE, /新增数据产品/);
});

test("Sprint-111 sharing page only manages external applications (no personal tokens)", () => {
	assert.match(TOKENS_SOURCE, /ExternalAppsPanel/);
	assert.match(TOKENS_SOURCE, /hasInstituteAdminRole/);
	assert.match(TOKENS_SOURCE, /无权限/);
	for (const removed of [/我的令牌"/, /生成令牌/, /listMyTokens/, /createToken/, /deleteToken/, /<Tabs/]) {
		assert.doesNotMatch(TOKENS_SOURCE, removed);
	}
});
