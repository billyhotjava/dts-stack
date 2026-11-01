import { readFileSync } from "node:fs";
import { expect, it } from "vitest";

it("keeps department initialization separate from source registration", () => {
	const source = readFileSync(new URL("./ModelSourceInventoryDialog.tsx", import.meta.url), "utf8");
	expect(source).toContain("initializeModelSpecCreationContext");
	expect(source).not.toContain("createWarehousePlan");
	expect(source).not.toContain("name: selectedAssetName");
});
it("exposes the offline kit scope as a department public layer", () => {
	const source = readFileSync(new URL("./ReverseImportOfflineKit.tsx", import.meta.url), "utf8");
	expect(source).toContain('aria-label="离线开发包部门公共层"');
});
