import { describe, expect, it } from "vitest";
import { resolveComponentHover } from "./componentHover";

describe("resolveComponentHover", () => {
	it("resolves the tooltip text from runtime variables", () => {
		const hover = resolveComponentHover(
			{ cursorStyle: "pointer", tooltipEnabled: true, tooltipText: "{{region}} 完成率", tooltipPlacement: "left" },
			{ region: "华东" },
		);
		expect(hover).toEqual({ cursor: "pointer", tooltip: { text: "华东 完成率", placement: "left" } });
	});

	it("shows nothing when the tooltip is off or empty, and ignores unknown cursors", () => {
		expect(resolveComponentHover({ tooltipText: "说明" }, {})).toEqual({ cursor: undefined, tooltip: undefined });
		expect(resolveComponentHover({ tooltipEnabled: true, tooltipText: "{{missing}}" }, {}).tooltip).toBeUndefined();
		expect(resolveComponentHover({ cursorStyle: "url(evil.cur)" }, {}).cursor).toBeUndefined();
		expect(resolveComponentHover({ tooltipEnabled: true, tooltipText: "说明", tooltipPlacement: "middle" }, {}).tooltip?.placement)
			.toBe("top");
	});
});
