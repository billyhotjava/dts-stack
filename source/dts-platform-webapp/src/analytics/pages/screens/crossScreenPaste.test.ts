// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from "vitest";
import { finishPaste, parseComponentSnippet, preparePaste } from "./crossScreenPaste";
import {
	buildScreenClipboard,
	CLIPBOARD_KEY,
	hasScreenClipboard,
	readScreenClipboard,
	writeScreenClipboard,
} from "./screenClipboard";
import { DATABASE_PLACEHOLDER } from "./screenConfigMerge";
import type { ScreenComponent, ScreenConfig } from "./types";

const table = (id: string, databaseId: number | string, query = "select * from t where d = {{dept}}") =>
	({
		id,
		type: "table",
		name: id,
		x: 0,
		y: 0,
		width: 100,
		height: 40,
		zIndex: 1,
		locked: false,
		visible: true,
		config: { visibilityVariableKey: "mode" },
		dataSource: { type: "sql", sqlConfig: { databaseId, query } },
	}) as unknown as ScreenComponent;

const screen = (components: ScreenComponent[], patch: Partial<ScreenConfig> = {}): ScreenConfig => ({
	id: "B",
	name: "设备风险屏",
	width: 1920,
	height: 1080,
	backgroundColor: "#000",
	components,
	globalVariables: [{ key: "mode", label: "模式", type: "string", defaultValue: "" }],
	...patch,
});

afterEach(() => {
	window.localStorage.clear();
	vi.restoreAllMocks();
});

describe("parseComponentSnippet (F2-T03)", () => {
	it("accepts the copied clipboard, one component or an array", () => {
		const clip = buildScreenClipboard(screen([table("a", 7)], { id: "A", name: "设备跟踪屏" }), [table("a", 7)]);
		expect(parseComponentSnippet(JSON.stringify(clip))).toMatchObject({
			sourceScreenName: "设备跟踪屏",
			components: [{ id: "a" }],
		});
		expect(parseComponentSnippet(JSON.stringify(table("a", 7)))).toMatchObject({ components: [{ id: "a" }] });
		expect(parseComponentSnippet(JSON.stringify([table("a", 7), table("b", 7)]))).toMatchObject({
			components: [{}, {}],
		});
	});

	it("names the formats it understands", () => {
		expect(parseComponentSnippet('{"hello":1}')).toEqual({
			error: "不认识的格式。可以粘贴：复制组件得到的内容、单个组件对象、组件数组",
		});
		expect(parseComponentSnippet("{oops")).toHaveProperty("error");
	});
});

describe("preparePaste", () => {
	it("skips invalid components and offers the missing variables with the snippet's definitions", () => {
		const prepared = preparePaste(
			{
				components: [table("a", 7), { id: "x", type: "no-such-type" }],
				variables: [{ key: "dept", label: "部门", type: "string", defaultValue: "研发" }],
			},
			screen([table("t", 7)]),
		);
		expect(prepared.components.map((item) => item.id)).toEqual(["a"]);
		expect(prepared.invalid[0]).toContain("第 2 个组件无效");
		expect(prepared.missingVariables).toEqual([{ key: "dept", label: "部门", type: "string", defaultValue: "研发" }]);
	});

	it("adds an undefined variable as an empty string variable", () => {
		const prepared = preparePaste({ components: [table("a", 7)], variables: [] }, screen([]));
		expect(prepared.missingVariables).toEqual([{ key: "dept", label: "dept", type: "string", defaultValue: "" }]);
	});

	it("binds placeholders to the screen's only database, or asks when there are several", () => {
		const single = preparePaste(
			{ components: [table("a", DATABASE_PLACEHOLDER)], variables: [] },
			screen([table("t", 7)]),
		);
		expect(single).toMatchObject({ autoDatabase: 7, pendingDatabase: [] });
		expect(finishPaste(single, screen([table("t", 7)]))[0].dataSource?.sqlConfig?.databaseId).toBe(7);

		const several = screen([table("t", 7), table("u", 8)]);
		const pending = preparePaste({ components: [table("a", DATABASE_PLACEHOLDER)], variables: [] }, several);
		expect(pending.pendingDatabase).toEqual(["a"]);
		expect(finishPaste(pending, several, 9)[0].dataSource?.sqlConfig?.databaseId).toBe(9);
	});
});

describe("screen clipboard storage", () => {
	it("keeps only the variables the copied components use, and reads them back", () => {
		const source = screen([table("a", 7)], {
			id: "A",
			name: "设备跟踪屏",
			globalVariables: [
				{ key: "dept", label: "部门", type: "string" },
				{ key: "unused", label: "没用到", type: "string" },
			],
		});
		writeScreenClipboard(buildScreenClipboard(source, [table("a", 7)]));
		expect(readScreenClipboard()?.variables.map((item) => item.key)).toEqual(["dept"]);
		expect(hasScreenClipboard()).toBe(true);
		window.localStorage.setItem(CLIPBOARD_KEY, "{oops");
		expect(readScreenClipboard()).toBeNull();
	});

	it("never throws when storage refuses", () => {
		vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
			throw new Error("QuotaExceededError");
		});
		vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
			throw new Error("SecurityError");
		});
		expect(() => writeScreenClipboard(buildScreenClipboard(screen([]), []))).not.toThrow();
		expect(readScreenClipboard()).toBeNull();
	});
});
