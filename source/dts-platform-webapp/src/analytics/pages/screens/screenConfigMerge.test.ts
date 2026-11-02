import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";
import {
	applyMergeChoices,
	categorizePath,
	chooseCategory,
	DATABASE_PLACEHOLDER,
	MergeInputError,
	mergeScreenConfigs,
	resolveSingleDatabase,
	stableEqual,
} from "./screenConfigMerge";
import { buildScreenPayload, normalizeScreenConfig, validateScreenPayload } from "./screenSpec";
import type { ScreenComponent, ScreenConfig } from "./types";

function component(id: string, patch: Partial<ScreenComponent> = {}): ScreenComponent {
	return {
		id,
		type: "title",
		name: id,
		x: 0,
		y: 0,
		width: 100,
		height: 40,
		zIndex: 1,
		locked: false,
		visible: true,
		config: { color: "#fff" },
		...patch,
	};
}

function screen(components: ScreenComponent[], patch: Partial<ScreenConfig> = {}): ScreenConfig {
	return {
		id: "1",
		name: "大屏",
		width: 1920,
		height: 1080,
		backgroundColor: "#000",
		components,
		globalVariables: [],
		...patch,
	};
}

function sqlComponent(id: string, databaseId: number | string, query = "select 1"): ScreenComponent {
	return component(id, {
		type: "table",
		dataSource: { type: "sql", sqlConfig: { databaseId, query } } as ScreenComponent["dataSource"],
	});
}

const byKey = (items: { key: string }[], key: string) => items.find((item) => item.key === key);
const ids = (config: ScreenConfig) => config.components.map((item) => item.id);

describe("property rules (§3, TC05)", () => {
	const base = screen([component("a", { name: "旧名", config: { color: "#1", tasks: [1] } })]);

	it("leaves a path alone when nobody changed it, or both changed it the same way", () => {
		const same = mergeScreenConfigs(base, base, base);
		expect(same.items).toEqual([]);

		const both = screen([component("a", { name: "新名", config: { color: "#1", tasks: [1] } })]);
		expect(mergeScreenConfigs(base, both, both).items).toEqual([]);
	});

	it("takes the file where only the file changed and keeps the site where only the site changed", () => {
		const local = screen([component("a", { name: "现场名", config: { color: "#1", tasks: [1] } })]);
		const incoming = screen([component("a", { name: "旧名", config: { color: "#2", tasks: [1] } })]);
		const result = mergeScreenConfigs(base, local, incoming);

		expect(byKey(result.items, "component:a:name")).toMatchObject({ decision: "keep-local", category: "look" });
		expect(byKey(result.items, "component:a:config.color")).toMatchObject({ decision: "take-incoming" });
		expect(result.counts).toMatchObject({ takeIncoming: 1, keepLocal: 1, conflicts: 0 });

		const merged = applyMergeChoices(local, incoming, result, {});
		expect(merged.components[0]).toMatchObject({ name: "现场名", config: { color: "#2", tasks: [1] } });
	});

	it("marks a conflict with the category default and applies the chosen side", () => {
		const local = screen([component("a", { name: "现场名", config: { color: "#1", tasks: [2] } })]);
		const incoming = screen([component("a", { name: "新版名", config: { color: "#1", tasks: [3] } })]);
		const result = mergeScreenConfigs(base, local, incoming);

		expect(byKey(result.items, "component:a:name")).toMatchObject({ decision: "conflict", defaultChoice: "local" });
		expect(byKey(result.items, "component:a:config.tasks")).toMatchObject({
			decision: "conflict",
			category: "data",
			defaultChoice: "incoming",
		});

		expect(applyMergeChoices(local, incoming, result, {}).components[0]).toMatchObject({
			name: "现场名",
			config: { tasks: [3] },
		});
		const flipped = applyMergeChoices(local, incoming, result, {
			"component:a:name": "incoming",
			"component:a:config.tasks": "local",
		});
		expect(flipped.components[0]).toMatchObject({ name: "新版名", config: { tasks: [2] } });
	});

	it("treats arrays as one value, null as a value and a missing key as undefined", () => {
		const local = screen([component("a", { name: "旧名", config: { color: null, tasks: [1] } })]);
		const incoming = screen([component("a", { name: "旧名", config: { color: "#1", tasks: [1, 2] } })]);
		const result = mergeScreenConfigs(base, local, incoming);

		expect(byKey(result.items, "component:a:config.tasks")).toMatchObject({ decision: "take-incoming" });
		expect(byKey(result.items, "component:a:config.tasks.0")).toBeUndefined();
		expect(byKey(result.items, "component:a:config.color")).toMatchObject({ decision: "keep-local", local: null });

		expect(stableEqual({ a: 1, b: undefined }, { a: 1 })).toBe(true);
		expect(stableEqual({ a: null }, {})).toBe(false);
		expect(stableEqual({ a: 1, b: 2 }, { b: 2, a: 1 })).toBe(true);
		expect(stableEqual([1, 2], [1])).toBe(false);
		expect(stableEqual(Number.NaN, Number.NaN)).toBe(true);
	});

	it("skips keys that start with an underscore", () => {
		const local = screen([component("a", { name: "旧名", config: { color: "#1", tasks: [1], _fieldMapping: 1 } })]);
		const incoming = screen([component("a", { name: "旧名", config: { color: "#1", tasks: [1], _fieldMapping: 2 } })]);
		expect(mergeScreenConfigs(base, local, incoming).items).toEqual([]);
	});

	it("compares the whole value where one side is an object and another is not", () => {
		const local = screen([component("a", { name: "旧名", config: { color: { r: 1 }, tasks: [1] } })]);
		const incoming = screen([component("a", { name: "旧名", config: { color: "#3", tasks: [1] } })]);
		const result = mergeScreenConfigs(base, local, incoming);

		expect(byKey(result.items, "component:a:config.color")).toMatchObject({ decision: "conflict" });
		expect(
			applyMergeChoices(local, incoming, result, { "component:a:config.color": "incoming" }).components[0].config,
		).toMatchObject({ color: "#3" });
	});

	it("merges the canvas properties one by one", () => {
		const local = screen([], { name: "现场标题", width: 1920 });
		const incoming = screen([], { name: "大屏", width: 2560, backgroundColor: "#111" });
		const result = mergeScreenConfigs(screen([]), local, incoming);

		expect(byKey(result.items, "canvas::name")).toMatchObject({ decision: "keep-local" });
		expect(byKey(result.items, "canvas::width")).toMatchObject({ decision: "take-incoming", category: "layout" });
		expect(applyMergeChoices(local, incoming, result, {})).toMatchObject({
			name: "现场标题",
			width: 2560,
			backgroundColor: "#111",
		});
	});
});

describe("component, variable and page rules (§4, TC06)", () => {
	const a = component("a");
	const changed = component("a", { name: "改过" });

	it("adds a component only the file has and keeps one only the site has", () => {
		const result = mergeScreenConfigs(screen([]), screen([component("site")]), screen([component("file")]));

		expect(byKey(result.items, "component:file:")).toMatchObject({ kind: "added", decision: "take-incoming" });
		expect(byKey(result.items, "component:site:")).toMatchObject({ kind: "added", decision: "keep-local" });
		expect(result.counts).toMatchObject({ added: 1, localOnly: 1 });
		// "site" has no neighbour before it in the draft, so it goes first.
		expect(ids(applyMergeChoices(screen([component("site")]), screen([component("file")]), result, {}))).toEqual([
			"site",
			"file",
		]);
	});

	it("deletes a component the file removed when the site did not touch it", () => {
		const result = mergeScreenConfigs(screen([a]), screen([a]), screen([]));
		expect(byKey(result.items, "component:a:")).toMatchObject({ kind: "removed-incoming", decision: "take-incoming" });
		expect(result.counts.removedIncoming).toBe(1);
		expect(ids(applyMergeChoices(screen([a]), screen([]), result, {}))).toEqual([]);
	});

	it("keeps a component the file removed when the site changed it, unless the user picks the file", () => {
		const result = mergeScreenConfigs(screen([a]), screen([changed]), screen([]));
		expect(byKey(result.items, "component:a:")).toMatchObject({
			kind: "removed-incoming",
			decision: "conflict",
			defaultChoice: "local",
		});
		expect(ids(applyMergeChoices(screen([changed]), screen([]), result, {}))).toEqual(["a"]);
		expect(ids(applyMergeChoices(screen([changed]), screen([]), result, { "component:a:": "incoming" }))).toEqual([]);
	});

	it("keeps a site deletion, and asks when the file changed the deleted component", () => {
		const untouched = mergeScreenConfigs(screen([a]), screen([]), screen([a]));
		expect(byKey(untouched.items, "component:a:")).toMatchObject({ kind: "removed-local", decision: "keep-local" });
		expect(ids(applyMergeChoices(screen([]), screen([a]), untouched, {}))).toEqual([]);

		const result = mergeScreenConfigs(screen([a]), screen([]), screen([changed]));
		expect(byKey(result.items, "component:a:")).toMatchObject({
			kind: "removed-local",
			decision: "conflict",
			defaultChoice: "local",
		});
		expect(ids(applyMergeChoices(screen([]), screen([changed]), result, {}))).toEqual([]);
		expect(applyMergeChoices(screen([]), screen([changed]), result, { "component:a:": "incoming" }).components).toEqual(
			[changed],
		);
	});

	it("handles a type change as a whole component", () => {
		const table = component("a", { type: "table" });
		const takeFile = mergeScreenConfigs(screen([a]), screen([a]), screen([table]));
		expect(byKey(takeFile.items, "component:a:")).toMatchObject({ kind: "type-changed", decision: "take-incoming" });
		expect(applyMergeChoices(screen([a]), screen([table]), takeFile, {}).components[0].type).toBe("table");

		const keepSite = mergeScreenConfigs(screen([a]), screen([table]), screen([a]));
		expect(byKey(keepSite.items, "component:a:")).toMatchObject({ kind: "type-changed", decision: "keep-local" });

		const conflict = mergeScreenConfigs(screen([a]), screen([table]), screen([component("a", { type: "shape" })]));
		expect(byKey(conflict.items, "component:a:")).toMatchObject({
			kind: "type-changed",
			decision: "conflict",
			defaultChoice: "incoming",
		});
	});

	it("drops a component both sides deleted", () => {
		expect(mergeScreenConfigs(screen([a]), screen([]), screen([])).items).toEqual([]);
	});

	it("applies the same rules to variables and pages", () => {
		const dept = { key: "dept", label: "部门", type: "string" as const };
		const base = screen([], { globalVariables: [dept], pages: [{ id: "p1", name: "首页", components: [] }] });
		const local = screen([], {
			globalVariables: [dept, { key: "site", label: "现场", type: "string" }],
			pages: [{ id: "p1", name: "现场首页", components: [] }],
		});
		const incoming = screen([], { globalVariables: [], pages: [{ id: "p1", name: "首页", components: [] }] });
		const result = mergeScreenConfigs(base, local, incoming);

		expect(byKey(result.items, "variable:dept:")).toMatchObject({
			kind: "removed-incoming",
			decision: "take-incoming",
		});
		expect(byKey(result.items, "variable:site:")).toMatchObject({ kind: "added", decision: "keep-local" });
		expect(byKey(result.items, "page:p1:name")).toMatchObject({ decision: "keep-local", category: "look" });

		const merged = applyMergeChoices(local, incoming, result, {});
		expect(merged.globalVariables?.map((item) => item.key)).toEqual(["site"]);
		expect(merged.pages?.[0].name).toBe("现场首页");
	});

	it("orders by the file and puts site additions after their neighbour in the draft", () => {
		const base = screen([component("a"), component("b")]);
		const local = screen([component("a"), component("s1"), component("s2"), component("b")]);
		const incoming = screen([component("n"), component("b"), component("a")]);
		const result = mergeScreenConfigs(base, local, incoming);
		expect(ids(applyMergeChoices(local, incoming, result, {}))).toEqual(["n", "b", "a", "s1", "s2"]);

		const first = screen([component("s0"), component("a")]);
		expect(
			ids(
				applyMergeChoices(
					first,
					screen([component("a")]),
					mergeScreenConfigs(screen([component("a")]), first, screen([component("a")])),
					{},
				),
			),
		).toEqual(["s0", "a"]);
	});
});

describe("no base: two-way comparison (§7, TC07)", () => {
	it("turns every difference into a conflict with category defaults", () => {
		const local = screen([component("a", { y: 10, config: { color: "#1", tasks: [1] } }), component("site")]);
		const incoming = screen([component("a", { y: 20, config: { color: "#2", tasks: [2] } }), component("file")]);
		const result = mergeScreenConfigs(null, local, incoming);

		expect(result.hasBase).toBe(false);
		expect(byKey(result.items, "component:a:y")).toMatchObject({ decision: "conflict", defaultChoice: "local" });
		expect(byKey(result.items, "component:a:config.tasks")).toMatchObject({ defaultChoice: "incoming" });
		expect(byKey(result.items, "component:file:")).toMatchObject({ decision: "take-incoming" });
		expect(byKey(result.items, "component:site:")).toMatchObject({ decision: "keep-local" });
		expect(result.counts.conflicts).toBe(3);

		const defaults = applyMergeChoices(local, incoming, result, {});
		expect(defaults.components.find((item) => item.id === "a")).toMatchObject({
			y: 10,
			config: { color: "#1", tasks: [2] },
		});

		const looks = chooseCategory(result, "look", "incoming");
		expect(Object.keys(looks)).toEqual(["component:a:config.color"]);
		const layout = chooseCategory(result, "layout", "incoming");
		const merged = applyMergeChoices(local, incoming, result, { ...looks, ...layout });
		expect(merged.components.find((item) => item.id === "a")).toMatchObject({ y: 20, config: { color: "#2" } });
		expect(ids(merged)).toEqual(["a", "site", "file"]);
	});

	it("treats components with a different type as one whole conflict", () => {
		const result = mergeScreenConfigs(null, screen([component("a")]), screen([component("a", { type: "table" })]));
		expect(byKey(result.items, "component:a:")).toMatchObject({ kind: "type-changed", defaultChoice: "incoming" });
	});
});

describe("database placeholder (§6, TC08)", () => {
	it("keeps the site binding of an existing component", () => {
		const base = screen([sqlComponent("t", DATABASE_PLACEHOLDER, "q1")]);
		const local = screen([sqlComponent("t", 7, "q1")]);
		const incoming = screen([sqlComponent("t", DATABASE_PLACEHOLDER, "q2")]);
		const result = mergeScreenConfigs(base, local, incoming);

		expect(result.pendingDatabaseBindings).toEqual([]);
		expect(applyMergeChoices(local, incoming, result, {}).components[0].dataSource).toMatchObject({
			sqlConfig: { databaseId: 7, query: "q2" },
		});
	});

	it("binds new components to the only database the screen uses", () => {
		const base = screen([sqlComponent("t", DATABASE_PLACEHOLDER)]);
		const local = screen([sqlComponent("t", 7)]);
		const incoming = screen([sqlComponent("t", DATABASE_PLACEHOLDER), sqlComponent("n", DATABASE_PLACEHOLDER)]);
		const result = mergeScreenConfigs(base, local, incoming);

		expect(result.autoDatabaseBinding).toEqual({ databaseId: 7, componentIds: ["n"] });
		const merged = applyMergeChoices(local, incoming, result, {});
		expect(merged.components.map((item) => item.dataSource?.sqlConfig?.databaseId)).toEqual([7, 7]);
	});

	it("asks for a database when the screen uses several or none", () => {
		const local = screen([sqlComponent("t", 7), sqlComponent("u", 8)]);
		const incoming = screen([sqlComponent("t", 7), sqlComponent("u", 8), sqlComponent("n", DATABASE_PLACEHOLDER)]);
		const result = mergeScreenConfigs(screen([]), local, incoming);

		expect(result.pendingDatabaseBindings).toEqual(["n"]);
		expect(result.autoDatabaseBinding).toBeUndefined();
		expect(() => applyMergeChoices(local, incoming, result, {})).toThrow(MergeInputError);
		expect(applyMergeChoices(local, incoming, result, {}, 9).components[2].dataSource?.sqlConfig?.databaseId).toBe(9);

		expect(resolveSingleDatabase(screen([sqlComponent("t", DATABASE_PLACEHOLDER)]))).toBeUndefined();
		expect(resolveSingleDatabase(local)).toBeUndefined();
		expect(
			resolveSingleDatabase(
				screen([], { pages: [{ id: "p", name: "页", components: [sqlComponent("t", "5"), sqlComponent("u", 5)] }] }),
			),
		).toBe("5");
	});
});

describe("same id added on both sides (§10.1, TC28)", () => {
	const base = screen([]);

	it("ignores identical additions", () => {
		expect(mergeScreenConfigs(base, screen([component("x")]), screen([component("x")])).items).toEqual([]);
	});

	it("compares the same type property by property, every difference a conflict", () => {
		const local = screen([component("x", { y: 5, config: { color: "#1" } })]);
		const incoming = screen([component("x", { y: 9, config: { color: "#1", tasks: [1] } })]);
		const result = mergeScreenConfigs(base, local, incoming);

		expect(byKey(result.items, "component:x:y")).toMatchObject({ kind: "both-added", defaultChoice: "local" });
		expect(byKey(result.items, "component:x:config.tasks")).toMatchObject({
			kind: "both-added",
			defaultChoice: "incoming",
		});
		expect(applyMergeChoices(local, incoming, result, {}).components[0]).toMatchObject({
			y: 5,
			config: { tasks: [1] },
		});
	});

	it("has no default for a different type and can keep both components", () => {
		const local = screen([component("x", { x: 10, y: 10 })]);
		const incoming = screen([component("x", { type: "table" })]);
		const result = mergeScreenConfigs(base, local, incoming);
		const item = byKey(result.items, "component:x:");

		expect(item).toMatchObject({ kind: "both-added", decision: "conflict", allowKeepBoth: true });
		expect(item).not.toHaveProperty("defaultChoice");
		expect(() => applyMergeChoices(local, incoming, result, {})).toThrow(/x/);
		expect(applyMergeChoices(local, incoming, result, { "component:x:": "local" }).components[0].type).toBe("title");

		const both = applyMergeChoices(local, incoming, result, { "component:x:": "both" });
		expect(both.components).toHaveLength(2);
		expect(both.components[0]).toMatchObject({ id: "x", type: "table" });
		expect(both.components[1]).toMatchObject({ type: "title", x: 30, y: 30 });
		expect(both.components[1].id).not.toBe("x");
	});

	it("offers only one side for variables and pages", () => {
		const local = screen([], {
			globalVariables: [{ key: "v", label: "现场", type: "string" }],
			pages: [{ id: "p", name: "现场页", components: [] }],
		});
		const incoming = screen([], {
			globalVariables: [{ key: "v", label: "新版", type: "number" }],
			pages: [{ id: "p", name: "新版页", components: [] }],
		});
		const result = mergeScreenConfigs(base, local, incoming);

		expect(byKey(result.items, "variable:v:")).not.toHaveProperty("allowKeepBoth");
		expect(() => applyMergeChoices(local, incoming, result, { "variable:v:": "both", "page:p:": "local" })).toThrow(
			MergeInputError,
		);
		const merged = applyMergeChoices(local, incoming, result, { "variable:v:": "incoming", "page:p:": "local" });
		expect(merged.globalVariables?.[0]).toMatchObject({ label: "新版", type: "number" });
		expect(merged.pages?.[0].name).toBe("现场页");
	});
});

describe("classification (§10.5)", () => {
	it("only raises a notice when the file is marked above the floor, and never writes classification", () => {
		const local = screen([], { classification: "INTERNAL" });
		const higher = screen([], { classification: "SECRET" });
		const result = mergeScreenConfigs(screen([], { classification: "PUBLIC" }), local, higher);

		expect(result.classificationNotice).toEqual({ floor: "INTERNAL", incoming: "SECRET" });
		expect(result.items.some((item) => item.path === "classification")).toBe(false);
		expect(applyMergeChoices(local, higher, result, {})).not.toHaveProperty("classification");

		expect(
			mergeScreenConfigs(null, local, screen([], { classification: "PUBLIC" })).classificationNotice,
		).toBeUndefined();
	});
});

describe("input checks", () => {
	it("rejects duplicate component ids in either side", () => {
		const duplicated = screen([component("a"), component("a")]);
		expect(() => mergeScreenConfigs(null, screen([]), duplicated)).toThrow("新版文件里有重复的组件 ID：a");
		expect(() =>
			mergeScreenConfigs(
				null,
				screen([], {
					globalVariables: [
						{ key: "v", label: "1", type: "string" },
						{ key: "v", label: "2", type: "string" },
					],
				}),
				screen([]),
			),
		).toThrow(MergeInputError);
	});

	it("categorizes paths by the key table", () => {
		expect(categorizePath("component", "x")).toBe("layout");
		expect(categorizePath("component", "style.color")).toBe("look");
		expect(categorizePath("component", "config.ganttLeftWidth")).toBe("look");
		expect(categorizePath("component", "config.ganttFields")).toBe("data");
		expect(categorizePath("component", "config.variableKey")).toBe("interaction");
		expect(categorizePath("component", "dataSource.sqlConfig.query")).toBe("data");
		expect(categorizePath("component", "actions")).toBe("interaction");
		expect(categorizePath("component", "type")).toBe("other");
		expect(categorizePath("component", "")).toBe("other");
		expect(categorizePath("canvas", "height")).toBe("layout");
		expect(categorizePath("canvas", "theme")).toBe("look");
		expect(categorizePath("canvas", "domainId")).toBe("other");
		expect(categorizePath("variable", "label")).toBe("look");
		expect(categorizePath("variable", "defaultValue")).toBe("data");
		expect(categorizePath("variable", "other")).toBe("other");
		expect(categorizePath("page", "name")).toBe("look");
		expect(categorizePath("page", "components")).toBe("other");
	});
});

const load = (path: string) =>
	normalizeScreenConfig(JSON.parse(readFileSync(resolve(process.cwd(), path), "utf8"))).config;

describe("delivered screens (TC09, TC10)", () => {
	it("merges equipment tracking r2 → r3 over on-site changes without a conflict", () => {
		const r2 = load("../../worklog/v2.2.3/sprint108/it/fixtures/gpmc-eqp-tracking-20261026-r2.json");
		const r3 = load("../../worklog/v2.2.3/s10/datagovernance/05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json");
		const site = JSON.parse(JSON.stringify(r2).split(`"${DATABASE_PLACEHOLDER}"`).join("7")) as ScreenConfig;
		const gantt = site.components.find((item) => item.id === "eqp-gantt") as ScreenComponent;
		gantt.y += 12;
		gantt.config.titleColor = "#ffd666";
		(site.components.find((item) => item.id === "eqp-kpi-devices") as ScreenComponent).config.valueColor = "#5cdbd3";

		const result = mergeScreenConfigs(r2, site, r3);
		expect(result.counts.conflicts).toBe(0);
		expect(result.pendingDatabaseBindings).toEqual([]);

		const merged = applyMergeChoices(site, r3, result, {});
		const mergedGantt = merged.components.find((item) => item.id === "eqp-gantt") as ScreenComponent;
		const r3Gantt = r3.components.find((item) => item.id === "eqp-gantt") as ScreenComponent;
		expect(mergedGantt.y).toBe(gantt.y);
		expect(mergedGantt.height).toBe(r3Gantt.height);
		expect(mergedGantt.config.titleColor).toBe("#ffd666");
		expect(mergedGantt.dataSource?.sqlConfig?.query).toBe(r3Gantt.dataSource?.sqlConfig?.query);
		expect(merged.components.find((item) => item.id === "eqp-kpi-devices")?.config.valueColor).toBe("#5cdbd3");
		expect(ids(merged)).toEqual(ids(r3));
		expect(JSON.stringify(merged)).not.toContain(DATABASE_PLACEHOLDER);
		expect(validateScreenPayload(buildScreenPayload(merged)).errors).toEqual([]);
	});

	it("merges the 66-component overview screen within 200 ms", () => {
		const base = load("../../worklog/v2.2.3/s10/datagovernance/05-applications/pjm/current/gpmc-overview-v4.json");
		expect(base.components.length).toBeGreaterThanOrEqual(60);
		const local = JSON.parse(JSON.stringify(base)) as ScreenConfig;
		const incoming = JSON.parse(JSON.stringify(base)) as ScreenConfig;
		local.components.forEach((item, index) => {
			item.y += 4;
			if (index % 3 === 0) item.config.color = "#abcdef";
		});
		incoming.components.forEach((item) => {
			item.height += 2;
			if (item.dataSource?.sqlConfig) item.dataSource.sqlConfig.query += " -- r2";
		});

		const started = performance.now();
		const result = mergeScreenConfigs(base, local, incoming);
		const merged = applyMergeChoices(local, incoming, result, {}, 7);
		const elapsed = performance.now() - started;

		expect(result.counts.conflicts).toBe(0);
		expect(merged.components).toHaveLength(base.components.length);
		expect(elapsed).toBeLessThan(200);
	});
});
