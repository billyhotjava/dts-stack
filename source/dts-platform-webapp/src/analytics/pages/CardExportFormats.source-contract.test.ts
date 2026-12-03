import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

// Protocol 2.3.2.8-6: self-built reports export to EXCEL, PDF and WORD.
const CARD_PAGES = {
	"CardDetailPage.tsx": "handleExportCard",
	"CardEditorPage.tsx": "handleExportCard",
	"semantic/SemanticCardEditorPage.tsx": "exportSavedCard",
};

describe("card report export formats", () => {
	for (const [page, handler] of Object.entries(CARD_PAGES)) {
		it(`${page} offers CSV, Excel, Word and PDF downloads`, () => {
			const source = readFileSync(new URL(`./${page}`, import.meta.url), "utf8");
			for (const format of ["csv", "xlsx", "docx", "pdf"]) {
				expect(source).toContain(`void ${handler}("${format}")`);
			}
			expect(source).toContain("导出 Word");
		});
	}
});
