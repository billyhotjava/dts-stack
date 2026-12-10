import { describe, expect, it } from "vitest";
import { blockInstance, buildScreenBlock, decodeScreenBlock, detachScreenBlock, insertScreenBlock, previewScreenBlockRefresh, refreshScreenBlock } from "./screenBlocks";
import type { ScreenComponent, ScreenConfig } from "./types";

const shape = (id: string, props: Partial<ScreenComponent> = {}): ScreenComponent => ({
	id, type: "shape", name: id, x: 20, y: 30, width: 50, height: 60, zIndex: 1, locked: false, visible: true,
	config: { color: "#ff9900" }, ...props,
});
const variable = { key: "period", label: "期间", type: "string" } as const;
const config: ScreenConfig = {
	id: "origin", name: "运维", width: 400, height: 300, backgroundColor: "#112233",
	components: [
		shape("child", { parentContainerId: "root", groupId: "g", x: 60, y: 60, zIndex: 3, config: { text: "{{period}}" } }),
		shape("root", { type: "container", groupId: "g", x: 40, y: 50, width: 160, height: 120 }),
		shape("other"),
	],
	globalVariables: [variable, { ...variable, key: "unused" }],
};

describe("reusable screen blocks", () => {
	it("saves a container subtree in layer order and includes used variables", () => {
		const block = buildScreenBlock(config, ["root"]);
		expect(block.components.map(c => [c.id, c.x, c.y])).toEqual([["root", 0, 0], ["child", 20, 10]]);
		expect(block.variables).toEqual([variable]);
		expect(buildScreenBlock(config, ["child"]).components[0].parentContainerId).toBeUndefined();
	});
	it("maps container and group references within each independent drop", () => {
		const block = buildScreenBlock(config, ["root"]);
		let next = 0;
		const id = (prefix = "cmp") => prefix + ++next;
		const target = { ...config, components: [], globalVariables: [] };
		const first = insertScreenBlock(target, block, 390, 300, id);
		const second = insertScreenBlock(first.config, block, 90, 60, id);
		expect(first.inserted[0]).toMatchObject({ x: 240, y: 180 });
		for (const { inserted } of [first, second]) {
			expect(inserted[1].parentContainerId).toBe(inserted[0].id);
			expect(inserted[1].groupId).toBe(inserted[0].groupId);
			expect(inserted[1].x - inserted[0].x).toBe(20);
			expect(inserted[1].y - inserted[0].y).toBe(10);
		}
		expect(second.inserted[0].groupId).not.toBe(first.inserted[0].groupId);
		expect(new Set(second.config.components.map(c => c.id)).size).toBe(4);
		expect(second.config.globalVariables).toEqual([variable]);
		second.inserted[1].config.text = "改变";
		expect(first.inserted[1].config.text).toBe("{{period}}");
		expect(block.components[1].config.text).toBe("{{period}}");
	});
});

it("refreshes just the chosen instance and reuses matching member IDs", () => {
	const source = { ...buildScreenBlock(config, ["root"]), source: { id: "7", version: 1 } };
	let next = 0;
	const id = (prefix = "cmp") => prefix + ++next;
	const a = insertScreenBlock(config, source, 100, 100, id);
	const b = insertScreenBlock(a.config, source, 260, 160, id);
	const ref = blockInstance(a.inserted[0])!;
	const revised = {
		...source, source: { id: "7", version: 2 },
		components: source.components.map(c => c.id === "child" ? { ...c, config: { text: "第二版" } } : c),
	};
	const result = refreshScreenBlock(b.config, ref.instanceId, revised, id)!;
	expect(result.inserted.map(c => c.id)).toEqual(a.inserted.map(c => c.id));
	expect(result.inserted[1].parentContainerId).toBe(result.inserted[0].id);
	expect(result.inserted[1].config.text).toBe("第二版");
	expect(blockInstance(result.inserted[1])?.version).toBe(2);
	expect(result.config.components.filter(c => b.inserted.some(item => item.id === c.id))).toEqual(b.inserted);
	expect(blockInstance(detachScreenBlock(result.inserted[0]))).toBeUndefined();
});

it("updates style and geometry while keeping the instance's data and interaction bindings", () => {
	let sequence = 0;
	const id = () => `component-${++sequence}`;
	const source = { source: { id: "7", version: 1 }, variables: [], components: [
		shape("list", { type: "table", config: { header: ["系统"], data: [["旧示例"]], columns: [{ source: "系统" }], backgroundColor: "#222" } }),
	] };
	const { config: inserted, inserted: [row] } = insertScreenBlock(config, source, 120, 100, id);
	const instanceId = blockInstance(row)!.instanceId;
	row.dataSource = { type: "sql", sqlConfig: { databaseId: 2, query: "select region from local_table", parameterBindings: [{ name: "dept", variableKey: "region" }] } };
	row.config = { ...row.config, header: ["区域"], data: [["现场填报"]], columns: [{ source: "区域" }], _fieldMapping: { dimension: "区域" } };
	row.actions = [{ type: "set-variable", mappings: [{ variableKey: "region", sourcePath: "区域" }] }];
	const next = { ...source, source: { id: "7", version: 2 }, components: [
		shape("list", { type: "table", config: { header: ["平台"], data: [["新版示例"]], columns: [{ source: "平台" }], backgroundColor: "#555" }, dataSource: { type: "static" } }),
	] };
	const result = refreshScreenBlock(inserted, instanceId, next, id)!;
	expect(result.inserted[0]).toMatchObject({ id: row.id, dataSource: row.dataSource, actions: row.actions, config: {
		header: ["区域"], data: [["现场填报"]], columns: [{ source: "区域" }], _fieldMapping: { dimension: "区域" }, backgroundColor: "#555",
	} });
	const replaced = refreshScreenBlock(inserted, instanceId, next, id, "replace")!;
	expect(replaced.inserted[0]).toMatchObject({ dataSource: { type: "static" }, config: { header: ["平台"], data: [["新版示例"]] } });
	expect(replaced.inserted[0].actions).toBeUndefined();
});
	it("previews structural changes and refuses a data-losing refresh without explicit replacement", () => {
	let sequence = 0;
	const id = () => `component-${++sequence}`;
	const source = { source: { id: "8", version: 1 }, variables: [], components: [
		shape("sales", { type: "table", config: { data: [[10]] } }),
		shape("keep", { config: { fillColor: "#333" } }),
		shape("erase", { type: "number-card", dataSource: { type: "card", cardConfig: { cardId: 7 } } }),
	] };
	const { config: inserted, inserted: [row] } = insertScreenBlock(config, source, 120, 100, id);
	const instanceId = blockInstance(row)!.instanceId;
	const next = { ...source, source: { id: "8", version: 2 }, components: [shape("sales", { type: "bar-chart" }), shape("keep"), shape("new")] };
	const preview = previewScreenBlockRefresh(inserted, instanceId, next)!;
	expect(preview.members.map(item => [item.name, item.change, item.keepsData])).toEqual([
		["sales", "type-changed", true], ["keep", "update", false], ["erase", "removed", true], ["new", "added", false],
	]);
	expect(preview.requiresReplacement).toBe(true);
	expect(refreshScreenBlock(inserted, instanceId, next, id)).toBeUndefined();
	const replaced = refreshScreenBlock(inserted, instanceId, next, id, "replace")!;
	expect(replaced.inserted.map(item => item.name)).toEqual(["sales", "keep", "new"]);
	expect(replaced.inserted[0].id).not.toBe(row.id);
});

it("decodes pinned releases from their snapshots without inheriting the draft's components or variables", () => {
	const detail = { id: "9", templateVersion: 12, components: [shape("draft")], globalVariables: [variable] };
	const published = { versionNo: 5, snapshot: { componentsJson: JSON.stringify([shape("released")]) } };
	expect(decodeScreenBlock(detail, published)).toMatchObject({
		source: { id: "9", version: 5 }, components: [{ id: "released" }], variables: [],
	});
	expect(() => decodeScreenBlock(detail, { versionNo: 5, snapshot: {} })).toThrow("此版本缺少组件配置");
});
