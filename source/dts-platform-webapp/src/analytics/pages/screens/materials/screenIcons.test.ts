import { describe, expect, it } from "vitest";
import { findScreenIcon, SCREEN_ICON_CATEGORIES, searchScreenIcons } from "./screenIcons";

describe("screen icon library", () => {
	it("gives every icon a unique name and a renderable component", () => {
		const names = SCREEN_ICON_CATEGORIES.flatMap((category) => category.icons.map(([name]) => name));
		expect(new Set(names).size).toBe(names.length);
		for (const category of SCREEN_ICON_CATEGORIES) {
			for (const [name, label, icon] of category.icons) {
				expect(label, name).toBeTruthy();
				expect(icon, name).toBeTruthy();
			}
		}
	});

	it("finds icons by stored name and searches by Chinese label or category", () => {
		expect(findScreenIcon("server")?.[1]).toBe("服务器");
		expect(findScreenIcon("missing")).toBeUndefined();
		expect(findScreenIcon(42)).toBeUndefined();
		expect(searchScreenIcons("服务器").flatMap((c) => c.icons.map(([name]) => name))).toEqual(["server"]);
		expect(searchScreenIcons("交通")[0]?.icons.length).toBeGreaterThan(5);
		expect(searchScreenIcons("找不到的图标")).toEqual([]);
	});
});
