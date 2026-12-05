import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const PAGE_SOURCE = readFileSync(new URL("./ConnectorRegistryPage.tsx", import.meta.url), "utf8");
const CONNECTOR_SERVICE_SOURCE = readFileSync(
	new URL("../../api/services/connectorsService.ts", import.meta.url),
	"utf8",
);

test("connector registry lists the ELT incremental modes instead of a truncated capability list", () => {
	assert.doesNotMatch(PAGE_SOURCE, /title:\s*"能力"/);
	assert.match(PAGE_SOURCE, /<span>增量同步<\/span>[\s\S]*width:\s*INCREMENTAL_COLUMN_WIDTH/);
	assert.match(PAGE_SOURCE, /key: "timestampIncremental"[\s\S]*key: "primaryKeyIncremental"[\s\S]*key: "cdc"/);
	assert.match(PAGE_SOURCE, /仅全量/);
	assert.match(PAGE_SOURCE, /<CapabilityMatrix connector=\{selected\} \/>/);
	assert.match(PAGE_SOURCE, /CONNECTOR_TABLE_SCROLL_X\s*=\s*1215/);
	assert.match(PAGE_SOURCE, /scroll=\{\{\s*x:\s*CONNECTOR_TABLE_SCROLL_X\s*\}\}/);
});

test("connector registry action column stays stable for Chrome95 table rendering", () => {
	assert.match(PAGE_SOURCE, /CONNECTOR_ACTION_COLUMN_WIDTH\s*=\s*220/);
	// actionColumn 统一提供「操作」标题和右侧固定，这里只约束宽度。
	assert.match(PAGE_SOURCE, /actionColumn<InfraConnector>\([\s\S]*\{ width: CONNECTOR_ACTION_COLUMN_WIDTH \}/);
	assert.match(PAGE_SOURCE, /className="connector-registry-table"/);
	assert.match(PAGE_SOURCE, /tableLayout="fixed"/);
});

test("connector registry separates connector definition from configuration requirements", () => {
	assert.match(PAGE_SOURCE, /type ConnectorDrawerMode\s*=\s*"detail"\s*\|\s*"config"/);
	assert.match(PAGE_SOURCE, /const \[drawerMode,\s*setDrawerMode\]\s*=\s*useState<ConnectorDrawerMode>\("detail"\)/);
	assert.match(
		PAGE_SOURCE,
		/const openConnectorDrawer = useCallback\(\(connector: InfraConnector,\s*mode: ConnectorDrawerMode\) => \{/,
	);
	assert.match(PAGE_SOURCE, /onClick=\{\(\) => openConnectorDrawer\(record,\s*"detail"\)\}/);
	assert.match(PAGE_SOURCE, /onClick: \(\) => openConnectorDrawer\(record,\s*"config"\)/);
	// 详情看定义与能力矩阵，配置要求只看字段、默认值和部署兼容性。
	assert.match(
		PAGE_SOURCE,
		/drawerMode === "detail" \?[\s\S]*?能力矩阵[\s\S]*?\) : \([\s\S]*?配置要求[\s\S]*?部署兼容性/,
	);
	assert.match(PAGE_SOURCE, />\s*配置要求\s*</);
	assert.doesNotMatch(PAGE_SOURCE, /"template"|查看模板|配置模板/);
	assert.match(PAGE_SOURCE, /connector-registry-detail-panel/);
	assert.doesNotMatch(PAGE_SOURCE, /<Drawer/);
	assert.match(PAGE_SOURCE, /openDataSourceCreate\(selected\.connectorKey\)/);
});

test("connector registry does not expose unavailable enable or disable controls", () => {
	assert.doesNotMatch(PAGE_SOURCE, /当前连接器目录接口未开放启用动作/);
	assert.doesNotMatch(PAGE_SOURCE, /当前连接器目录接口未开放停用动作/);
	assert.doesNotMatch(PAGE_SOURCE, /<Switch/);
	assert.doesNotMatch(PAGE_SOURCE, /includeDisabled/);
	assert.doesNotMatch(PAGE_SOURCE, />启用</);
	assert.doesNotMatch(PAGE_SOURCE, />停用</);
});

test("connector registry exposes actual driver readiness and blocks unusable database connectors", () => {
	assert.match(CONNECTOR_SERVICE_SOURCE, /export type ConnectorDriverBinding/);
	assert.match(CONNECTOR_SERVICE_SOURCE, /driver\?: ConnectorDriverBinding/);
	assert.match(PAGE_SOURCE, /function DriverStatusTag/);
	assert.match(PAGE_SOURCE, /title:\s*"驱动"/);
	assert.match(PAGE_SOURCE, /record\.driver\?\.status === "MISSING"/);
	assert.match(PAGE_SOURCE, /disabled=\{selected\.driver\?\.status === "MISSING"\}/);
	assert.match(PAGE_SOURCE, /label="驱动策略"/);
	assert.match(PAGE_SOURCE, /label="驱动文件"/);
});

test("connector registry labels catalog availability without implying a successful connection", () => {
	assert.match(PAGE_SOURCE, /ACTIVE:\s*"可选用"/);
	assert.match(PAGE_SOURCE, /title:\s*"目录状态"/);
	assert.match(PAGE_SOURCE, /label="目录状态"/);
	assert.match(PAGE_SOURCE, /CONNECTOR_STATUS_LABELS\[value\]\s*\|\|\s*value\s*\|\|\s*"-"/);
	assert.match(PAGE_SOURCE, /<Text type=\{value === "ACTIVE" \? "success" : "secondary"\}>/);
	// 预留连接器只登记能力，不能写成“可选用”。
	assert.match(PAGE_SOURCE, /isReservedConnector\(record\) \?[\s\S]*?预留/);
	assert.doesNotMatch(PAGE_SOURCE, /title:\s*"状态"[\s\S]*dataIndex:\s*"status"/);
});
