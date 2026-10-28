// @vitest-environment node
import { describe, expect, it } from "vitest";
import { buildPlainGanttOption } from "./plainGanttOption";

const theme = { textPrimary: "#fff", textSecondary: "#aaa", echarts: { splitLineColor: "#333" } };
const tasks = [
	{ name: "完成", planDate: "2026-01-01", actualDate: "2026-02-01" },
	{ name: "进行中", planDate: "2026-03-01" },
];
const DAY = 86_400_000;
type Series = { data: Array<{ value: number[] }>; markLine?: { data: Array<{ xAxis: number }> } };

describe("plain gantt option (F3-T06)", () => {
	it("draws the today line and ends open bars at the database day", () => {
		const today = new Date(2026, 9, 28, 12).getTime();
		const option = buildPlainGanttOption(tasks, {}, theme, today) as { series: Series[]; xAxis: { max: string } };
		expect(option.series[0].markLine?.data[0].xAxis).toBe(Date.parse("2026-10-28"));
		const open = option.series[0].data[1].value;
		expect(open[0] + open[2]).toBe(today);
		expect(option.xAxis.max).toBe("2026-10-28");
	});

	it("has no today line without a database day and draws an open bar one day wide", () => {
		const option = buildPlainGanttOption(tasks, {}, theme, undefined) as { series: Series[]; xAxis: { max: string } };
		expect(option.series[0].markLine).toBeUndefined();
		expect(option.series[0].data[1].value[2]).toBe(DAY);
		expect(option.xAxis.max).toBe("2026-03-01");
	});

	it("keeps the empty and no-date messages", () => {
		expect(JSON.stringify(buildPlainGanttOption([], {}, theme, undefined))).toContain("暂无数据");
		expect(JSON.stringify(buildPlainGanttOption([{ name: "x" }], {}, theme, undefined))).toContain("无有效日期数据");
	});
});
