import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const read = (relativePath: string) => readFileSync(new URL(relativePath, import.meta.url), "utf8");

const CONVERTED_NO_DRAWER_FILES = [
	"./workbench/WorkflowCenterPage.tsx",
	"../features/data-quality/QualityCleansingModal.tsx",
	"../features/data-quality/QualityWorkflowEvidenceDrawer.tsx",
	"./ops/OpsAlertLogPage.tsx",
	"./ops/OpsStructuredAuditLogPanel.tsx",
	"./security/SecurityBaselineTabPanel.tsx",
	"./security/SecurityClassificationPage.tsx",
	"./security/SecuritySensitiveDetectionPage.tsx",
	"./security/SecurityMaskingPage.tsx",
	"./security/SecurityPermissionMatrixPage.tsx",
	"./security/SecurityBaselinePage.tsx",
	"./security/DatasetAccessApprovalPage.tsx",
	"./security/BatchMaskingJobsPanel.tsx",
	"./governance/ElementsPage.tsx",
	"./governance/GlossaryPage.tsx",
	"./governance/StandardDocumentsPage.tsx",
	"./governance/StandardDocumentsPanel.tsx",
	"./governance/StandardDocumentFiles.tsx",
	"./data-modeling/prototype/StandardsPage.tsx",
	"./data-modeling/prototype/PlanningPage.tsx",
	"./data-modeling/prototype/ModelAccessDrawer.tsx",
	"./data-modeling/prototype/OdsTemplateCatalogPanel.tsx",
	"./catalog/assets/AssetLifecycleWorkbenchDrawer.tsx",
	"./catalog/assets/AssetLedgerView.tsx",
	"./catalog/MetadataChangeApprovalDrawer.tsx",
	"./catalog/MetamodelManagementPanel.tsx",
	"./catalog/data-products/DataProductDetailDrawer.tsx",
	"./catalog/lineageShared.tsx",
	"./services/ApiServicesPage.tsx",
	"./services/external-apps/ExternalAppDetailDrawer.tsx",
	"./foundation/ConnectorRegistryPage.tsx",
	"./foundation/access/shared/ExecutionHistoryTable.tsx",
	"../components/table/RecordDetailDrawer.tsx",
];

test("protocol-covered pages do not use right-side Drawer popups", () => {
	for (const file of CONVERTED_NO_DRAWER_FILES) {
		const source = read(file);
		assert.doesNotMatch(source, /<Drawer\b/, `${file} must render a normal page/panel instead of <Drawer>`);
	}
});

test("T004 portal exposes new-report notifications, SSO links, todos and requirement feedback on normal pages", () => {
	const workflow = read("./workbench/WorkflowCenterPage.tsx");
	const bell = read("../components/NotificationBell.tsx");

	assert.match(workflow, /新增报表与消息通知/);
	assert.match(workflow, /NEW_REPORT/);
	assert.match(workflow, /\/notifications/);
	assert.match(workflow, /关联业务系统单点登录入口/);
	assert.match(workflow, /用户需求反馈/);
	assert.doesNotMatch(workflow, /<Modal\b/);
	assert.match(bell, /\/workbench\/todo\?tab=notifications/);
});

test("T029 rule-matched data cleansing is exposed as an inline normal page workspace without Modal", () => {
	const cleansing = read("../features/data-quality/QualityCleansingModal.tsx");
	const runs = read("../features/data-quality/RunPages.tsx");

	assert.doesNotMatch(cleansing, /<Modal\b/);
	assert.match(cleansing, /quality-cleansing-panel/);
	assert.match(runs, /规则清洗工作台/);
	assert.match(runs, /内置数据清洗模型目录/);
	assert.match(runs, /listCleansingFunctions/);
});

test("T051 & T052 screen management exposes template & image asset libraries and multi-terminal presets", () => {
	const screens = read("../analytics/pages/screens/ScreensPage.tsx");
	const marketplace = read("../analytics/pages/screens/ScreenMarketplacePage.tsx");
	const resourceLib = read("../analytics/pages/screens/components/ScreenResourceLibraryPanel.tsx");
	const scaleControl = read("../analytics/pages/screens/components/PreviewScaleControl.tsx");
	const publicScreen = read("../analytics/pages/screens/PublicScreenPage.tsx");
	const previewScreen = read("../analytics/pages/screens/ScreenPreviewPage.tsx");

	assert.match(screens, /模板资源库/);
	assert.match(screens, /图片素材库/);
	assert.match(screens, /ScreenResourceLibraryPanel/);
	assert.match(marketplace, /图片素材资源库/);
	assert.match(marketplace, /ScreenImageAssetLibraryPanel/);
	assert.match(resourceLib, /一键复制创建/);
	assert.match(resourceLib, /listScreenTemplates/);
	for (const label of ["自动终端", "PC 桌面", "电视/大屏", "超宽屏", "平板", "移动端"]) {
		assert.match(scaleControl, new RegExp(label));
	}
	assert.match(publicScreen, /handleSelectTerminalPreset/);
	assert.match(previewScreen, /handleSelectTerminalPreset/);
});

test("T054 monitoring exposes alert rules and structured error/API logs with all protocol fields on normal tabs", () => {
	const alerts = read("./ops/OpsAlertLogPage.tsx");
	const auditLogPanel = read("./ops/OpsStructuredAuditLogPanel.tsx");

	assert.doesNotMatch(alerts, /<Drawer\b|<Modal\b/);
	assert.match(alerts, /告警规则管理/);
	assert.match(alerts, /系统错误与调用日志/);
	assert.match(alerts, /OpsStructuredAuditLogPanel/);
	for (const field of ["时间", "源IP", "目标IP", "操作", "受影响的功能", "异常原因"]) {
		assert.match(auditLogPanel, new RegExp(field));
	}
	assert.match(auditLogPanel, /listAuditLogs/);
});

test("T055 data security exposes BMB17 security baseline checks and remediation on a dedicated normal page", () => {
	const securityRedirect = read("./security/data-security.tsx");
	const baselinePage = read("./security/SecurityBaselinePage.tsx");
	const baselinePanel = read("./security/SecurityBaselineTabPanel.tsx");

	assert.match(securityRedirect, /legacySecurityTarget/);
	assert.match(baselinePage, /安全保密基线/);
	assert.match(baselinePage, /SecurityBaselineTabPanel/);
	assert.match(baselinePanel, /\/security\/baseline\/checks/);
	assert.match(baselinePanel, /\/security\/baseline\/report/);
	assert.match(baselinePanel, /BMB17/);
	assert.doesNotMatch(baselinePanel, /<Drawer\b|<Modal\b/);
});
