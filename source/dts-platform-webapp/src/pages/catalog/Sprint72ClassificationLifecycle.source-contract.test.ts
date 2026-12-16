import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const LEDGER = readFileSync(new URL("./assets/AssetLedgerView.tsx", import.meta.url), "utf8");
const SEARCH = readFileSync(new URL("./DataSearchPage.tsx", import.meta.url), "utf8");
const DATASET_DETAIL = readFileSync(new URL("./DatasetDetailPage.tsx", import.meta.url), "utf8");
const GOVERNANCE_EXTENSION = readFileSync(new URL("./OpenMetadataGovernanceTab.tsx", import.meta.url), "utf8");
const WORKBENCH = readFileSync(new URL("./assets/AssetLifecycleWorkbenchDrawer.tsx", import.meta.url), "utf8");
const FACTS = readFileSync(new URL("./assets/AssetClassificationFactPanel.tsx", import.meta.url), "utf8");
const SCREEN_CLASSIFICATION = readFileSync(
	new URL("../../analytics/pages/screens/components/ClassificationSelect.tsx", import.meta.url),
	"utf8",
);
const SCREEN_SOURCE = readFileSync(
	new URL("../../analytics/pages/screens/components/propertyPanel/DataSourceConfigSection.tsx", import.meta.url),
	"utf8",
);
const API = readFileSync(new URL("../../api/platformApi.ts", import.meta.url), "utf8");

test("asset details defer global lifecycle reports until the matching tab is selected", () => {
	assert.match(WORKBENCH, /useAssetLifecycleWorkspace/);
	assert.match(WORKBENCH, /activeKey=\{activeTab\}/);
	assert.doesNotMatch(WORKBENCH, /getCatalogLifecycleMetrics\(/);
	assert.match(WORKBENCH, /if \(!open \|\| activeTab !== "migration"\) return/);
});

test("CEPRI keeps lifecycle access and hides classification facts and controls", () => {
	for (const label of ["来源声明", "识别结果", "人工下限", "字段有效密级", "继承来源"]) {
		assert.match(FACTS, new RegExp(label));
	}
	assert.doesNotMatch(FACTS, /降低密级|降密原因/);
	assert.doesNotMatch(DATASET_DETAIL, /AssetClassificationFactPanel/);
	assert.match(DATASET_DETAIL, /AssetLifecycleWorkbenchDrawer/);
	assert.doesNotMatch(LEDGER, /title: "密级"/);
	assert.doesNotMatch(LEDGER, /getCatalogClassificationFacts|有效密级|最高来源|待封存/);
	assert.doesNotMatch(SEARCH, /view === "table"|Segmented/);
	assert.match(SEARCH, /records=\{assetRows\}/);
});

test("Sprint-72 lifecycle workbench closes approval, trash, restoration and proof journeys", () => {
	for (const label of ["申请归档", "申请临时销毁", "申请恢复", "申请永久销毁", "批准", "驳回", "销毁证明"]) {
		assert.match(WORKBENCH, new RegExp(label));
	}
	assert.match(WORKBENCH, /永久销毁不可恢复/);
	assert.match(WORKBENCH, /只删除 DTS 管理副本/);
});

test("Sprint-72 lifecycle workbench exposes the six-stage timeline, events and verifiable destruction proof", () => {
	for (const label of ["创建", "存储", "使用", "共享", "归档", "销毁"]) {
		assert.match(WORKBENCH, new RegExp(label));
	}
	for (const label of ["生命周期时间轴", "生命周期事件", "第一审批人", "第二审批人", "证明校验和", "外部源未触碰"]) {
		assert.match(WORKBENCH, new RegExp(label));
	}
	assert.match(WORKBENCH, /lifecycle\.stages/);
	assert.match(WORKBENCH, /lifecycle\.events/);
	assert.match(WORKBENCH, /objectManifest/);
});

test("Sprint-72 dataset governance only raises a manual floor and routes lifecycle changes through approval", () => {
	const governanceSource = `${DATASET_DETAIL}\n${GOVERNANCE_EXTENSION}`;
	for (const label of ["当前有效密级", "人工密级下限", "生命周期管理", "生命周期变更需要审批"]) {
		assert.match(governanceSource, new RegExp(label));
	}
	assert.match(governanceSource, /SHOW_CLASSIFICATION_CONTROLS && \(\s*<Collapse/);
	assert.match(governanceSource, /raiseCatalogClassificationManualFloor/);
	assert.doesNotMatch(governanceSource, /<Form\.Item label="密级" name="classification">/);
	assert.doesNotMatch(governanceSource, /name="lifecycleStatus"/);
	assert.doesNotMatch(governanceSource, /name="enabled"/);
});

test("Sprint-72 migration UI keeps dry-run, batch apply, reconciliation and freeze ordered", () => {
	for (const label of ["新建试跑", "应用下一批", "暂停", "恢复", "双读对账", "冻结旧降密入口"]) {
		assert.match(WORKBENCH, new RegExp(label));
	}
	for (const apiName of [
		"createClassificationMigrationDryRun",
		"applyClassificationMigrationBatch",
		"reconcileClassificationMigration",
		"freezeLegacyClassificationWrites",
	]) {
		assert.match(API, new RegExp(apiName));
	}
});

test("Sprint-72 screen classification is derived and API sources require a canonical asset key", () => {
	assert.match(SCREEN_CLASSIFICATION, /人工密级下限/);
	assert.match(SCREEN_CLASSIFICATION, /所有展示数据最高密级/);
	assert.match(SCREEN_CLASSIFICATION, /不能降低/);
	assert.doesNotMatch(SCREEN_CLASSIFICATION, /降级原因|确认降级/);
	assert.match(SCREEN_SOURCE, /密级资产键/);
	assert.match(SCREEN_SOURCE, /未绑定时禁止发布和导出/);
});
