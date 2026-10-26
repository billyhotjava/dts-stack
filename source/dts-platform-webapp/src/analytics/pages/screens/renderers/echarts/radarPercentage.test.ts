import { expect, it } from "vitest";
import { formatRadarPercentage } from "./radarPercentage";

it("labels each funding channel as a percentage", () => {
	expect(formatRadarPercentage([{ name: "国家" }, { name: "自筹" }], [25, 75])).toBe("国家: 25.00%\n自筹: 75.00%");
});
it("handles missing and non-numeric values as text without rendering HTML", () => {
	expect(formatRadarPercentage([{ name: "<b>渠道</b>" }], ["bad"])).toBe("<b>渠道</b>: 0.00%");
	expect(formatRadarPercentage([], null)).toBe("");
});
