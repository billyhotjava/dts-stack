import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const STEP_SOURCE = readFileSync(new URL("./FileAccessStep.tsx", import.meta.url), "utf8");
const GRID_SOURCE = readFileSync(new URL("./FileFieldMappingEditor.tsx", import.meta.url), "utf8");
const HELPER_SOURCE = readFileSync(new URL("./shared/filePreview.ts", import.meta.url), "utf8");

test("offline file upload spans the source form width", () => {
	assert.match(STEP_SOURCE, /<Space direction="vertical" size=\{10\} className="w-full">[\s\S]*?<SecureUpload/);
});

// Original row retrieval, failures and stale file/sheet responses are exercised in FileSourceRowLookup.test.tsx.
// The parsed sample preview below remains inside the existing field grid.
test("offline file preview stays inside the existing horizontal field grid", () => {
	assert.match(STEP_SOURCE, /<FileFieldMappingEditor/);
	assert.match(STEP_SOURCE, /key=\{.*\$\{fileUploadResult\.fileId\}.*\$\{fileUploadResult\.sheetIndex/);
	assert.match(STEP_SOURCE, /preview=\{fileUploadResult\.preview\}/);
	assert.doesNotMatch(STEP_SOURCE, /<FileDataPreview/);
	assert.doesNotMatch(STEP_SOURCE, /fileUploadResult\.rowCount\s*(\|\||\?\?)\s*0/);
});

test("preview row selection is presentation-only and bounded to the parsed sample", () => {
	assert.match(GRID_SOURCE, /useState\(DEFAULT_FILE_PREVIEW_LIMIT\)/);
	assert.match(GRID_SOURCE, /min=\{1\}/);
	assert.match(GRID_SOURCE, /max=\{MAX_FILE_PREVIEW_LIMIT\}/);
	assert.match(GRID_SOURCE, /buildFilePreviewRows\(preview, rowLimit\)/);
	assert.doesNotMatch(GRID_SOURCE, /uploadAndParseFile|ingestionTaskAPI|sourceConfig|destinationConfig/);
	assert.match(HELPER_SOURCE, /DEFAULT_FILE_PREVIEW_LIMIT = 10/);
	assert.match(HELPER_SOURCE, /MAX_FILE_PREVIEW_LIMIT = 20/);
});

test("field mapping preview carries no per-field classification setting (S10DC-100)", () => {
	assert.doesNotMatch(STEP_SOURCE, /renderClassification/);
	assert.doesNotMatch(STEP_SOURCE, /FileFieldClassificationSelect/);
});

test("offline file landing removes model-binding fork and uses optional ODS template alignment (F2/S14/T03)", () => {
	assert.match(STEP_SOURCE, /<OdsTemplateBindingPicker/);
	assert.doesNotMatch(STEP_SOURCE, /fileAppendToModel|写入已有模型表|追加写入已有模型表|modelTargetArchived/);
});
