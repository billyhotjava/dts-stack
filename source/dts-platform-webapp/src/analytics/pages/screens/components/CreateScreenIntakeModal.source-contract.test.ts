import assert from "node:assert/strict";
import test from "node:test";
import { readFile } from "node:fs/promises";

const modalPath = new URL("./CreateScreenIntakeModal.tsx", import.meta.url);

test("CreateScreenIntakeModal collects data-domain metadata for create and import flows", async () => {
	const source = await readFile(modalPath, "utf8");

	assert.match(source, /mode\?:\s*['"]create['"]\s*\|\s*['"]import['"]/);
	assert.match(source, /domainOptions/);
	assert.match(source, /domainId\?:\s*string/);
	assert.match(source, /defaultDomainId/);
	assert.match(source, /数据域/);
	assert.match(source, /未归类/);
});

test("CreateScreenIntakeModal owns the screen package file picker in import mode", async () => {
	const source = await readFile(modalPath, "utf8");

	assert.match(source, /file\?:\s*File/);
	assert.match(source, /setFile/);
	assert.match(source, /accept="application\/json,\s*application\/zip,\s*text\/html,\s*\.json,\s*\.zip,\s*\.html,\s*\.htm"/);
	assert.match(source, /mode\s*===\s*['"]import['"]/);
	assert.match(source, /请选择大屏包 \(\.zip\)、旧版 JSON 文件或单页 HTML 文件 \(\.html\)/);
});
