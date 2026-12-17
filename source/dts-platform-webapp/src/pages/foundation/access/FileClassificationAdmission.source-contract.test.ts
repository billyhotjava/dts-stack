import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const API_SOURCE = readFileSync(new URL("../../../api/ingestion.ts", import.meta.url), "utf8");
const FILE_STEP_SOURCE = readFileSync(new URL("./FileAccessStep.tsx", import.meta.url), "utf8");
const WIZARD_SOURCE = readFileSync(new URL("./useAccessPlanWizard.ts", import.meta.url), "utf8");
const PAYLOAD_SOURCE = readFileSync(new URL("./accessPlanPayload.ts", import.meta.url), "utf8");
const DETAIL_SOURCE = readFileSync(new URL("./AccessPlanDetailPage.tsx", import.meta.url), "utf8");
const GOVERNANCE_SOURCE = readFileSync(new URL("./AccessGovernancePanels.tsx", import.meta.url), "utf8");

test("offline file upload requires classification on the secure upload-and-parse path", () => {
	assert.match(API_SOURCE, /formData\.append\("classification"/);
	assert.match(FILE_STEP_SOURCE, /<SecureUpload[\s\S]{0,240}secretModule/);
	assert.match(FILE_STEP_SOURCE, /userClassificationRank=\{userClassificationRank\}/);
	assert.match(FILE_STEP_SOURCE, /validateOfflineFile/);
	assert.match(WIZARD_SOURCE, /uploadTransformFileWithAdmission/);
	assert.match(WIZARD_SOURCE, /uploadAndParseFile/);
	assert.doesNotMatch(WIZARD_SOURCE, /excelPrepare/);
});

test("file task activation follows successful pre-check without a manual admission action", () => {
	// 断言取值范围到 buildFileRequest 结尾即可：固定字符窗口会随字段增减而失效。
	assert.match(PAYLOAD_SOURCE, /const buildFileRequest[\s\S]*?runNow:\s*false,\s*draft:\s*true/);
	assert.match(PAYLOAD_SOURCE, /buildManagedFileAdmissionFields/);
	// 激活（保存计划）这一步就完成准入，界面不提供单独的「准入」动作。
	assert.match(WIZARD_SOURCE, /await ingestionTaskAPI\.admitTask\(taskId\)/);
	assert.match(WIZARD_SOURCE, /AccessPlanAdmissionError/);
	assert.doesNotMatch(GOVERNANCE_SOURCE, /admitTask/);
	assert.doesNotMatch(DETAIL_SOURCE, /runAccessPlanOperation\("admit"/);
	assert.doesNotMatch(DETAIL_SOURCE, /准入草稿|密级准入|TaskAdmissionBasis/);
	assert.doesNotMatch(GOVERNANCE_SOURCE, /当前 Revision|准入 Revision/);
	assert.match(
		DETAIL_SOURCE.replace(/\s+/g, " "),
		/disabled=\{\s*taskDeleted \|\| !canExecuteActiveRevision \|\| storageApprovalBlocked \|\| operation !== null \|\| \(resTask && latestExecution\?\.status\?\.toLowerCase\(\) === "success"\)\s*\}/,
	);
	assert.match(API_SOURCE, /async admitTask\([\s\S]{0,240}url: `\/ingestion\/tasks\/\$\{id\}\/admit`/);
});

test("registered RES drafts can continue without a storage approval panel or admission request", () => {
	assert.match(DETAIL_SOURCE, /const canExecuteActiveRevision = activeReady \|\| registeredResDraft/);
	assert.match(DETAIL_SOURCE, /!resTask && \(\s*<AccessStorageApprovalPanel/);
	for (const path of [
		"ResTaskSummary.tsx",
		"ResLandingPanel.tsx",
		"ResUploadQueue.tsx",
		"resBatchApi.ts",
		"ResBatchProgress.tsx",
	]) {
		assert.doesNotMatch(readFileSync(new URL(path, import.meta.url), "utf8"), /admitTask|准入|存储审批/);
	}
});
