import { Space, Typography } from "antd";
import EChartsReact from "echarts-for-react";
import type { ResSeriesResult, ResStats, ResTrace } from "./resSeries";

export type ResPoint = { revisionId: string; sourceLine: number; variable: string };
const colors = [
	"#2272bb",
	"#cf5b26",
	"#038272",
	"#8c58ac",
	"#a76904",
	"#c64972",
	"#4351a4",
	"#478222",
	"#b43832",
	"#577183",
];

export function ResSeriesCharts({
	result,
	from,
	to,
	onPoint,
}: {
	result: ResSeriesResult;
	from: string;
	to: string;
	onPoint: (point: ResPoint) => void;
}) {
	const ids = [...new Set(result.stats.map((s) => s.revisionId))];
	const names = new Map(result.stats.map((s) => [s.revisionId, s.caseKey]));
	const lines = result.series.filter((s) => s.totalPoints > 0);
	const units = [...new Set(lines.map((s) => s.unit))];
	const variables = [...new Set(lines.map((s) => s.variable))];
	const color = (id: string) => colors[ids.indexOf(id)];
	const label = (s: ResTrace) => `${names.get(s.revisionId)} · ${s.variable}`;
	const scatter = result.stats
		.filter((s) => s.variable === "Wind1VelX" && s.mean !== null)
		.flatMap((wind) => {
			const power = result.stats.find((s: ResStats) => s.revisionId === wind.revisionId && s.variable === "GenPwr");
			if (power?.mean == null) return [];
			return [{ name: wind.caseKey, value: [wind.mean, power.mean], itemStyle: { color: color(wind.revisionId) } }];
		});
	const chartHeight = units.length * 205 + 93;
	const lineOption = {
		animation: false,
		legend: { type: "scroll", top: 0 },
		tooltip: { trigger: "axis", renderMode: "richText" },
		axisPointer: { link: [{ xAxisIndex: "all" }] },
		grid: units.map((_, index) => ({ top: 45 + index * 205, left: 88, right: 60, height: 155 })),
		xAxis: units.map((_, gridIndex) => ({
			type: "value",
			gridIndex,
			name: "秒",
			scale: true,
			...(Number(from) < Number(to) ? { min: Number(from), max: Number(to) } : {}),
		})),
		yAxis: units.map((unit, gridIndex) => ({ type: "value", name: unit, scale: true, gridIndex })),
		dataZoom: ["slider", "inside"].map((type) => ({
			type,
			xAxisIndex: units.map((_, i) => i),
			filterMode: "none",
			bottom: 5,
		})),
		series: lines.map((s) => ({
			type: "line",
			name: label(s),
			xAxisIndex: units.indexOf(s.unit),
			yAxisIndex: units.indexOf(s.unit),
			symbol: "circle",
			symbolSize: s.displayedPoints < 150 ? 6 : 3,
			connectNulls: false,
			itemStyle: { color: color(s.revisionId) },
			lineStyle: { width: 1.7, type: ["solid", "dashed", "dotted"][variables.indexOf(s.variable) % 3] },
			encode: { x: 0, y: 1, tooltip: [1] },
			data: s.points.flatMap(([time, value, sourceLine, gap]) => {
				const point = [Number(time), value, sourceLine];
				return gap ? [[Number(time), null, null], point] : [point];
			}),
		})),
	};
	return (
		<Space direction="vertical" className="w-full">
			<Typography.Text strong>同窗时序对比</Typography.Text>
			<Typography.Text type="secondary">
				按单位分图，颜色区分算例。拖动滑块同步缩放，点击曲线上的采样点可回查原值。缩放仅调整图示范围。
			</Typography.Text>
			<EChartsReact
				option={lineOption}
				notMerge
				style={{ height: chartHeight }}
				onEvents={{
					click: ({ seriesIndex, data }: { seriesIndex: number; data: number[] }) => {
						const series = lines[seriesIndex];
						if (series && data?.[2])
							onPoint({ revisionId: series.revisionId, sourceLine: data[2], variable: series.variable });
					},
				}}
			/>
			<Space wrap>
				{lines.map((s) => (
					<Typography.Text key={label(s)} style={{ color: color(s.revisionId) }}>
						{label(s)} · {s.downsampled ? "保留极值降采样" : "全部显示"} {s.displayedPoints}/{s.totalPoints} 点
						{s.gaps.length > 0 && ` · ${s.gaps.length} 处缺口，首处 ${s.gaps[0].left} 至 ${s.gaps[0].right} 秒`}
					</Typography.Text>
				))}
			</Space>
			{scatter.length > 0 && (
				<>
					<Typography.Text strong>区间均值散点 · 每个算例一个点，仅供对比</Typography.Text>
					<EChartsReact
						notMerge
						style={{ height: 280 }}
						option={{
							animation: false,
							tooltip: { trigger: "item", renderMode: "richText" },
							grid: { left: 88, right: 100, top: 42, bottom: 45 },
							xAxis: { type: "value", name: "风速 (m/s)", scale: true },
							yAxis: { type: "value", name: "发电功率 (kW)", scale: true },
							series: [
								{
									type: "scatter",
									symbolSize: 12,
									label: { show: true, position: "top", formatter: "{b}" },
									data: scatter,
								},
							],
						}}
					/>
				</>
			)}
		</Space>
	);
}
