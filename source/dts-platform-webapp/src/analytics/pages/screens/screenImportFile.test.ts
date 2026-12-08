// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { bindDatabasePlaceholders, DATABASE_PLACEHOLDER } from "./screenConfigMerge";
import {
	countDatabasePlaceholders,
	countFilePlaceholders,
	countRequiredDatabasePlaceholders,
	countRequiredFilePlaceholders,
	readScreenImportFile,
} from "./screenImportFile";
import { normalizeScreenConfig } from "./screenSpec";

const sql = (id: string, databaseId: number | string) => ({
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
	config: {},
	dataSource: { type: "sql", sqlConfig: { databaseId, query: "select 1" } },
});
const screenJson = {
	id: "gpmc-eqp-tracking",
	name: "设备跟踪",
	components: [sql("a", DATABASE_PLACEHOLDER), sql("b", 7)],
	pages: [{ id: "p1", name: "第二页", components: [sql("c", DATABASE_PLACEHOLDER)] }],
};
const file = new File([JSON.stringify(screenJson)], "gpmc-eqp-tracking-20261028-r4.json", { type: "application/json" });

describe("screen import file", () => {
	it("keeps the text, the source key and the revision, and counts placeholders on the parsed object", async () => {
		const parsed = await readScreenImportFile(file);
		expect(parsed.text).toBe(JSON.stringify(screenJson));
		expect(parsed.sourceKey).toBe("gpmc-eqp-tracking");
		expect(parsed.revision).toBe("gpmc-eqp-tracking-20261028-r4");
		expect(parsed.placeholderCount).toBe(2);
		expect(await countFilePlaceholders(file)).toBe(2);
	});

	it("drops a source key that does not follow the rule", async () => {
		const bad = new File([JSON.stringify({ ...screenJson, id: "Bad Key" })], "x.json", { type: "application/json" });
		expect((await readScreenImportFile(bad)).sourceKey).toBeNull();
	});

	it("binds every placeholder to one database, page components included, without touching bound ones", () => {
		const config = normalizeScreenConfig(screenJson, { id: "" }).config;
		bindDatabasePlaceholders(config, 9);
		expect(countDatabasePlaceholders(config)).toBe(0);
		expect(config.components.map((item) => item.dataSource?.sqlConfig?.databaseId)).toEqual([9, 7]);
		expect(config.pages?.[0].components[0].dataSource?.sqlConfig?.databaseId).toBe(9);
	});

	it("does not require a database at import when placeholders only live on static standby sqlConfig", async () => {
		const hybrid = {
			id: "s10-om-overview",
			name: "运维总览",
			components: [
				{
					...sql("static-standby", DATABASE_PLACEHOLDER),
					dataSource: {
						type: "static",
						sourceType: "static",
						sqlConfig: { databaseId: DATABASE_PLACEHOLDER, query: "select 1" },
					},
				},
			],
		};
		const hybridFile = new File([JSON.stringify(hybrid)], "01-om-overview.json", { type: "application/json" });
		const parsed = await readScreenImportFile(hybridFile);
		expect(parsed.placeholderCount).toBe(1);
		expect(parsed.requiredPlaceholderCount).toBe(0);
		expect(await countRequiredFilePlaceholders(hybridFile)).toBe(0);
		const config = normalizeScreenConfig(hybrid, { id: "" }).config;
		expect(countRequiredDatabasePlaceholders(config)).toBe(0);
		bindDatabasePlaceholders(config, 12);
		expect(countDatabasePlaceholders(config)).toBe(0);
		expect(config.components[0].dataSource?.sqlConfig?.databaseId).toBe(12);
	});
});
