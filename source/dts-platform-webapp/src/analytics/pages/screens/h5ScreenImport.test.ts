// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { applyMergeChoices, mergeScreenConfigs } from "./screenConfigMerge";
import { normalizeImportText, readScreenImportFile } from "./screenImportFile";

const h5File = (html: string, name = "pm-home.html") => new File([html], name, { type: "text/html" });

describe("H5 page import", () => {
	it("stores a JSON base for later revision imports and passes validation", async () => {
		const html = "<!DOCTYPE html><html><body><script>window.v=1</script>v1</body></html>";

		const parsed = await readScreenImportFile(h5File(html));

		expect(parsed.raw.kind).toBe("html");
		expect(parsed.validation.errors).toEqual([]);
		expect(parsed.normalized.components).toHaveLength(1);
		expect(parsed.normalized.components[0]).toMatchObject({ id: "h5-page", type: "iframe", config: { html } });
		expect(normalizeImportText(parsed.text).components[0].config).toEqual({ html });
	});

	it("updates the html of the existing screen through import-new-revision without conflicts", async () => {
		const v1 = await readScreenImportFile(h5File("<html><body>v1</body></html>"));
		const v2 = await readScreenImportFile(h5File("<html><body>v2</body></html>"));
		const base = normalizeImportText(v1.text);
		const local = normalizeImportText(v1.text);

		const result = mergeScreenConfigs(base, local, v2.normalized);
		const merged = applyMergeChoices(local, v2.normalized, result, {});

		expect(result.counts.conflicts).toBe(0);
		expect(result.counts.takeIncoming).toBeGreaterThan(0);
		expect(merged.components[0].config).toEqual({ html: "<html><body>v2</body></html>" });
	});
});
