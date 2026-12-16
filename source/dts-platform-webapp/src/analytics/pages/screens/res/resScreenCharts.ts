import type { EChartsOption } from "echarts";
import type { ResCatalogItem } from "@/pages/foundation/access/resCatalog";
import type { ResSeriesResult } from "@/pages/foundation/access/resSeries";

export const RESPONSE_CHANNELS = [
	{ code: "Wind1VelX", label: "纵向风速", unit: "m/s" },
	{ code: "GenPwr", label: "发电功率", unit: "kW" },
	{ code: "RtSpeed", label: "风轮转速", unit: "rpm" },
];
export const LOAD_CHANNELS = [
	{ code: "TwrBsMyt", label: "塔底 My", unit: "kN·m" },
	{ code: "TwrBsMxt", label: "塔底 Mx", unit: "kN·m" },
	{ code: "RootMyb1", label: "叶根 1 My", unit: "kN·m" },
	{ code: "RootMyb2", label: "叶根 2 My", unit: "kN·m" },
	{ code: "RootMyb3", label: "叶根 3 My", unit: "kN·m" },
	{ code: "LSShftMxa", label: "固定轮毂 Mx", unit: "kN·m" },
	{ code: "GenTq", label: "发电机扭矩", unit: "kN·m" },
];
export const CASE_COLORS = ["#54dced", "#ffbb77"];
const axisColor = "#afc1d6";
const axisLabel = { color: axisColor };
const splitLine = { lineStyle: { color: "#33475c" } };
const tooltip = { renderMode: "richText" as const };

export function scatterOption(items: ResCatalogItem[], selected: ResCatalogItem[]): EChartsOption {
	const points = items.flatMap((item) => {
		const wind = item.summary?.channels.Wind1VelX;
		const power = item.summary?.channels.GenPwr;
		if (!wind || !power) return [];
		const index = selected.findIndex((s) => item.revisionId === s.revisionId);
		return [
			{
				name: item.caseKey,
				revisionId: item.revisionId,
				value: [wind.mean, power.mean],
				symbolSize: index < 0 ? 7 : 13,
				itemStyle: { color: CASE_COLORS[index] ?? "#87a1bb", opacity: index < 0 ? 0.7 : 1 },
			},
		];
	});
	return {
		animation: false,
		textStyle: { color: axisColor },
		grid: { left: 70, right: 21, top: 35, bottom: 67 },
		tooltip: {
			...tooltip,
			trigger: "item",
			valueFormatter: (value) =>
				typeof value === "number" ? value.toLocaleString("zh-CN", { maximumFractionDigits: 3 }) : String(value),
		},
		xAxis: {
			type: "value",
			scale: true,
			name: "平均纵向风速 (m/s)",
			nameLocation: "middle",
			nameGap: 30,
			splitLine,
			axisLabel,
		},
		yAxis: { type: "value", name: "平均发电功率 (kW)", nameGap: 15, splitLine, axisLabel },
		series: [{ type: "scatter", data: points }],
	};
}

export function responseOption(
	result: ResSeriesResult,
	selected: ResCatalogItem[],
	channels: typeof RESPONSE_CHANNELS,
	timeFrom: string,
	timeTo: string,
): EChartsOption {
	const grid = channels.map((_, i) => ({ top: 26 + i * 106, height: 69, left: 72, right: 15 }));
	const indices = grid.map((_, i) => i);
	const series = result.series.flatMap((trace) => {
		const axisIndex = channels.findIndex((channel) => channel.code === trace.variable);
		const comparisonIndex = selected.findIndex((item) => item.revisionId === trace.revisionId);
		if (axisIndex < 0 || comparisonIndex < 0 || !trace.totalPoints) return [];
		return [
			{
				type: "line" as const,
				name: selected[comparisonIndex].caseKey,
				xAxisIndex: axisIndex,
				yAxisIndex: axisIndex,
				showSymbol: false,
				connectNulls: false,
				lineStyle: {
					color: CASE_COLORS[comparisonIndex],
					width: 1.55,
					type: comparisonIndex === 0 ? ("solid" as const) : ("dashed" as const),
				},
				itemStyle: { color: CASE_COLORS[comparisonIndex] },
				data: trace.points.flatMap(([time, value, , gap]): [number, number | null][] => {
					const point: [number, number] = [Number(time), value];
					return gap ? [[Number(time), null], point] : [point];
				}),
			},
		];
	});
	return {
		animation: false,
		textStyle: { color: axisColor },
		tooltip: {
			...tooltip,
			trigger: "axis",
			valueFormatter: (value) =>
				typeof value === "number" ? value.toLocaleString("zh-CN", { maximumFractionDigits: 3 }) : String(value),
		},
		axisPointer: { link: [{ xAxisIndex: "all" }] },
		grid,
		xAxis: indices.map((i) => ({
			type: "value",
			gridIndex: i,
			...(Number(timeFrom) < Number(timeTo) ? { min: Number(timeFrom), max: Number(timeTo) } : {}),
			axisLabel: { ...axisLabel, show: i === grid.length - 1 },
			name: i === grid.length - 1 ? "仿真相对时间 (s)" : "",
			nameLocation: "middle",
			nameGap: 27,
			splitLine,
		})),
		yAxis: channels.map((channel, i) => ({
			type: "value",
			gridIndex: i,
			scale: true,
			name: `${channel.label} (${channel.unit})`,
			nameGap: 9,
			splitNumber: 3,
			axisLabel,
			splitLine,
		})),
		dataZoom: [{ type: "inside", xAxisIndex: indices, filterMode: "none", zoomOnMouseWheel: "ctrl" }],
		series,
	};
}
