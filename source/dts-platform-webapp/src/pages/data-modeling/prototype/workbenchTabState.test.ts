import { describe, it, expect } from "vitest";
import {
	openWorkbenchTab,
	persistedWorkbenchTabs,
	restoreWorkbenchTabs,
	safeWorkbenchQuery,
} from "./workbenchTabState";
describe("isolated workbench tab navigation", () => {
    it("retains the selected design section when reopening a model and discards retired definition tabs", () => {
        const query = "modelSpecId=a&step=definition&section=business";
        const tabs = [{id:"a",query},{id:"legacy",query:"dimensionDefinitionId=old"}];
        expect(restoreWorkbenchTabs(JSON.stringify(persistedWorkbenchTabs(tabs)))).toEqual([{id:"a",query}]);
        expect(restoreWorkbenchTabs(JSON.stringify(tabs))).toEqual([{id:"a",query}]);
    });

	it("opens different models without replacing another tab's query and deduplicates an existing object", () => {
		const initial = [{ id: "directory", query: "" }];
		const first = openWorkbenchTab(initial, "modelSpecId=a&view=visual", "a");
		const second = openWorkbenchTab(first.tabs, "modelSpecId=b&view=code", "b");
		expect(second.tabs.map((t) => t.query)).toEqual(["", "modelSpecId=a&view=visual", "modelSpecId=b&view=code"]);
		expect(openWorkbenchTab(second.tabs, "modelSpecId=a&view=code", "unused").activeId).toBe("a");
		expect(openWorkbenchTab(second.tabs, "modelSpecId=a&revision=1", "old").tabs).toHaveLength(4);
	});
	it("does not evict a dirty or clean tab at the explicit eight-tab bound", () => {
		let tabs = [{ id: "directory", query: "" }];
		for (let n = 0; n < 7; n++) tabs = openWorkbenchTab(tabs, "modelSpecId=" + n, String(n)).tabs;
		const failed = openWorkbenchTab(tabs, "modelSpecId=new", "new");
		expect(failed.error).toContain("最多打开8个标签");
		expect(failed.tabs).toBe(tabs);
	});
	it("persists only lightweight references, excludes new unsaved objects and tolerates corrupt preferences", () => {
		expect(safeWorkbenchQuery("modelSpecId=a&sql=secret&password=hidden&fieldData=rows")).toBe("modelSpecId=a");
		const saved = persistedWorkbenchTabs([
			{ id: "directory", query: "" },
			{ id: "draft", query: "createKind=FACT" },
			{ id: "a", query: "modelSpecId=a&sql=hidden" },
		]);
		expect(saved).toEqual([{ id: "a", query: "modelSpecId=a" }]);
		expect(restoreWorkbenchTabs(JSON.stringify(saved))).toEqual(saved);
		expect(restoreWorkbenchTabs("{")).toEqual([]);
		expect(restoreWorkbenchTabs(JSON.stringify([saved[0], saved[0], { id: "x", query: "password=hidden" }]))).toEqual(
			saved,
		);
	});
});
