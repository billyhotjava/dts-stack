// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { jsonLineText, toJsonLines } from "./JsonView";

const sample = {
	channel: 2,
	batchSize: 1024.5,
	enabled: true,
	retry: false,
	note: 'say "hi"\nnext',
	owner: null,
	skipped: undefined,
	tags: ["ods", 3, { nested: [] }],
	empty: {},
	writer: { type: "postgresqlwriter", options: { preSql: [] } },
};

describe("toJsonLines", () => {
	it("joins back to exactly the standard two-space JSON text", () => {
		const text = toJsonLines(sample).map(jsonLineText).join("\n");

		expect(text).toBe(JSON.stringify(sample, null, 2));
	});

	it("colors keys, strings, numbers, booleans and null separately", () => {
		const tokens = toJsonLines(sample).flatMap((line) => line.tokens);
		const kindOf = (text: string) => tokens.find((token) => token.text === text)?.kind;

		expect(kindOf('"channel"')).toBe("key");
		expect(kindOf('"postgresqlwriter"')).toBe("string");
		expect(kindOf("1024.5")).toBe("number");
		expect(kindOf("true")).toBe("boolean");
		expect(kindOf("null")).toBe("null");
		expect(tokens.some((token) => token.text === '"skipped"')).toBe(false);
	});

	it("renders a bare primitive as one line", () => {
		expect(toJsonLines("x").map(jsonLineText)).toEqual(['"x"']);
	});
});
