// @vitest-environment jsdom
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it } from "vitest";
import SchemaConfigRenderer from "./editors/SchemaConfigRenderer";
import { COMPONENT_CONFIG_SCHEMAS, schemaHasGroup } from "./schemas";

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		configurable: true,
		value: () => ({ matches: false, addListener() {}, removeListener() {}, addEventListener() {}, removeEventListener() {} }),
	});
});

let root: Root | undefined;
afterEach(() => {
	act(() => root?.unmount());
	document.body.innerHTML = "";
});

function render(groups: { onlyGroups?: string[]; hideGroups?: string[] }) {
	const host = document.createElement("div");
	document.body.append(host);
	const schema = COMPONENT_CONFIG_SCHEMAS["scroll-board"];
	if (!schema) throw new Error("scroll-board schema missing");
	const current = createRoot(host);
	root = current;
	act(() => current.render(createElement(SchemaConfigRenderer, {
		schema,
		config: { header: ["项目"], data: [["A"]] },
		onChange: () => {},
		...groups,
	})));
	return host.textContent ?? "";
}

describe("component data is edited apart from display settings", () => {
	it("keeps data fields out of the style view", () => {
		const text = render({ hideGroups: ["advanced", "data"] });
		expect(text).toContain("表头背景色");
		expect(text).not.toContain("表体数据");
	});

	it("shows only data fields in the data view, even when the schema does not declare the group", () => {
		expect(COMPONENT_CONFIG_SCHEMAS["scroll-board"]?.groups?.some((group) => group.key === "data")).toBe(false);
		const text = render({ onlyGroups: ["data"] });
		expect(text).toContain("表体数据");
		expect(text).toContain("表头数据");
		expect(text).not.toContain("表头背景色");
	});

	it("knows which components carry their own data", () => {
		expect(schemaHasGroup("scroll-board", "data")).toBe(true);
		expect(schemaHasGroup("gauge-chart", "data")).toBe(true);
		expect(schemaHasGroup("icon", "data")).toBe(false);
	});
});
