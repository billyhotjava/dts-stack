import assert from "node:assert/strict";
import test from "node:test";
import { readFile } from "node:fs/promises";

const fontHookPath = new URL("../hooks/useScreenFontFaces.ts", import.meta.url);
const designerCanvasPath = new URL("./DesignerCanvas.tsx", import.meta.url);

test("DesignerCanvas keeps core canvas code under TypeScript checks", async () => {
	const [source, fontHook] = await Promise.all([readFile(designerCanvasPath, "utf8"), readFile(fontHookPath, "utf8")]);

	assert.equal(source.includes("@ts-nocheck"), false);
	assert.equal(source.includes("apiClient.get<any>"), false);
	assert.equal(source.includes("(f: any)"), false);
	assert.equal(source.includes("if (node && resizeObserver)"), false);
	assert.match(source, /resizeObserver\.observe\(containerNode\)/);
	assert.match(source, /useScreenFontFaces\(\)/);
	assert.doesNotMatch(fontHook, /@ts-nocheck/);
	assert.match(fontHook, /type ScreenFontAsset =/);
	assert.match(fontHook, /function resolveScreenFontAssets/);
	assert.match(source, /type MouseEvent, type MutableRefObject/);
});
