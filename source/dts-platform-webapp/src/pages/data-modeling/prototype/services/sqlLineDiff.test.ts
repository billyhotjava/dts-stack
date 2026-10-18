import { describe, expect, it } from "vitest";
import { diffSqlLines, foldUnchanged, normalizeSqlLines } from "./sqlLineDiff";

describe("SQL line comparison (S106 F5-T01)", () => {
	it("ignores whitespace-only differences", () => {
		expect(normalizeSqlLines("select  a,\r\n\tb   \n\n")).toEqual(["select a,", " b"]);
		expect(diffSqlLines("select a\nfrom t", "select  a \nfrom t").every((line) => line.kind === "same")).toBe(true);
	});

	it("marks removed and added lines around unchanged ones", () => {
		const lines = diffSqlLines("select a\n, b\nfrom t\nwhere x = 1", "select a\n, c\nfrom t\nwhere x = 1");
		expect(lines).toEqual([
			{ kind: "same", text: "select a" },
			{ kind: "removed", text: ", b" },
			{ kind: "added", text: ", c" },
			{ kind: "same", text: "from t" },
			{ kind: "same", text: "where x = 1" },
		]);
		expect(diffSqlLines(null, "select 1")).toEqual([{ kind: "added", text: "select 1" }]);
	});

	it("folds long unchanged runs but keeps context around changes", () => {
		const same = Array.from({ length: 20 }, (_, index) => `line ${index}`).join("\n");
		const blocks = foldUnchanged(diffSqlLines(`${same}\nold`, `${same}\nnew`));
		expect(blocks[0]).toEqual({ kind: "folded", count: 17 });
		expect(blocks.slice(1, 4).map((block) => block.kind)).toEqual(["same", "same", "same"]);
		expect(blocks.slice(4)).toEqual([
			{ kind: "removed", text: "old" },
			{ kind: "added", text: "new" },
		]);
	});
});
