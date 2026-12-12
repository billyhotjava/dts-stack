import { describe, expect, it } from "vitest";
import type { ScreenComponent } from "../../types";
import { collectVariableUsage, nextVariableKey } from "./GlobalVariableSection";

const component = (id: string, name: string, config: Record<string, unknown>): ScreenComponent => ({
	id, name, type: "title", x: 0, y: 0, width: 10, height: 10, zIndex: 1, locked: false, visible: true, config,
});

describe("global variable section helpers", () => {
	it("lists the components that read or write each variable", () => {
		const usage = collectVariableUsage([
			component("a", "地区筛选", { variableKey: "region" }),
			component("b", "标题", { text: "{{region}} {{year}} 概览" }),
		]);
		expect(usage.get("region")).toEqual(["地区筛选", "标题"]);
		expect(usage.get("year")).toEqual(["标题"]);
	});

	it("proposes a key that is not taken", () => {
		expect(nextVariableKey([])).toBe("var_1");
		expect(nextVariableKey([{ key: "var_2", label: "", type: "string" }])).toBe("var_3");
		expect(nextVariableKey([{ key: "x", label: "", type: "string" }, { key: "var_3", label: "", type: "string" }])).toBe("var_4");
	});
});
