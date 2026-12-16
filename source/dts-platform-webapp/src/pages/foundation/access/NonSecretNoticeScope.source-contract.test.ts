import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

/**
 * S10DC-394 的边界：提示语只属于「非密模块」。
 *
 * 能声明或校验密级的入口（离线文件接入、数据源 Excel、模型 Excel/大屏包导入）本身
 * 允许处理涉密数据，必须保持无此提示；否则用户会以为这些入口不能传涉密文件。
 */
const SHARED_UPLOAD = readFileSync(
	new URL("../../../components/upload/upload.tsx", import.meta.url),
	"utf8",
);
const FILE_ACCESS_STEP = readFileSync(new URL("./FileAccessStep.tsx", import.meta.url), "utf8");
const FILE_CLASSIFICATION_INTAKE = readFileSync(new URL("./shared/FileClassificationIntake.tsx", import.meta.url), "utf8");
const CONNECTION_PROFILE_FORM = readFileSync(new URL("./ConnectionProfileFormModal.tsx", import.meta.url), "utf8");
const MODEL_METADATA_IMPORT = readFileSync(
	new URL("../../data-modeling/prototype/ModelMetadataImportDialog.tsx", import.meta.url),
	"utf8",
);
const SCREEN_INTAKE = readFileSync(
	new URL("../../../analytics/pages/screens/components/CreateScreenIntakeModal.tsx", import.meta.url),
	"utf8",
);

const NOTICE = "非密模块禁止处理涉密数据";

test("共享上传组件不再自带非密提示，避免出现在可处理涉密的入口", () => {
	assert.equal(SHARED_UPLOAD.includes(NOTICE), false);
});

test("允许声明密级的上传入口不展示非密提示", () => {
	assert.equal(FILE_ACCESS_STEP.includes(NOTICE), false);
	assert.equal(FILE_CLASSIFICATION_INTAKE.includes(NOTICE), false);
	assert.equal(CONNECTION_PROFILE_FORM.includes(NOTICE), false);
	assert.equal(MODEL_METADATA_IMPORT.includes(NOTICE), false);
	assert.equal(SCREEN_INTAKE.includes(NOTICE), false);
});

test("离线文件接入隐藏默认值并保留安全上传", () => {
	assert.doesNotMatch(FILE_ACCESS_STEP, /label="数据密级"/);
	assert.match(FILE_ACCESS_STEP, /name="fileClassification" hidden/);
	assert.match(FILE_ACCESS_STEP, /<SecureUpload[\s\S]{0,240}secretModule/);
	assert.match(FILE_ACCESS_STEP, /userClassificationRank=\{userClassificationRank\}/);
});
