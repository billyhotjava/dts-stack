/* eslint-disable @typescript-eslint/no-explicit-any */
/**
 * ECharts option of the plain gantt (no renderMode), moved out of specialCharts.tsx in sprint108 F3-T06. `today` is
 * the database day: it draws the today line and ends open bars. Without it there is no today line and an open bar
 * is one day wide; the PC clock is never used (D20).
 */
const DAY_MS = 86_400_000;

function dayString(timestamp: number): string {
	const day = new Date(timestamp);
	const pad = (value: number) => String(value).padStart(2, "0");
	return `${day.getFullYear()}-${pad(day.getMonth() + 1)}-${pad(day.getDate())}`;
}

export function buildPlainGanttOption(
	tasks: Array<Record<string, any>>,
	themeOptions: Record<string, unknown>,
	t: { textPrimary: string; textSecondary: string; echarts: { splitLineColor: string } },
	today: number | undefined,
): Record<string, unknown> {
	if (!tasks.length) {
		return {
			...themeOptions,
			title: { text: "暂无数据", left: "center", top: "center", textStyle: { color: t.textSecondary, fontSize: 14 } },
		};
	}

	const sorted = [...tasks].sort((a, b) => String(a.planDate ?? "").localeCompare(String(b.planDate ?? "")));
	const categories = sorted.map((tk) => String(tk.name ?? ""));

	const allDates = sorted.flatMap((tk) => [tk.planDate, tk.actualDate].filter(Boolean).map(String));
	if (!allDates.length) {
		return {
			...themeOptions,
			title: {
				text: "无有效日期数据",
				left: "center",
				top: "center",
				textStyle: { color: t.textSecondary, fontSize: 14 },
			},
		};
	}
	const minDate = allDates.reduce((a, b) => (a < b ? a : b));
	const maxDate = allDates.reduce((a, b) => (a > b ? a : b));
	const todayText = today == null ? null : dayString(today);

	const getBarColor = (tk: Record<string, any>) => {
		if (tk.isCompleted && !tk.isOverdue) return "#52c41a";
		if (tk.isCompleted && tk.isOverdue) return "#faad14";
		if (tk.isIncomplete) return "#ff4d4f";
		return "#1890ff";
	};

	// Build bar data: each bar is [startTime, endTime, categoryIndex]
	// Using xAxis=time, yAxis=category, bar series type for compatibility
	const barSeries: any[] = [];
	sorted.forEach((tk, idx) => {
		const startRaw = tk.planDate ? new Date(String(tk.planDate)).getTime() : Number.NaN;
		if (Number.isNaN(startRaw)) return; // 跳过无效日期的任务，避免黑色条
		const openEnd = today ?? startRaw + DAY_MS;
		const end = tk.actualDate ? new Date(String(tk.actualDate)).getTime() : openEnd;
		const endSafe = Number.isNaN(end) ? openEnd : end;
		barSeries.push({
			value: [startRaw, idx, endSafe - startRaw, tk.delayDays],
			itemStyle: { color: getBarColor(tk) },
			_task: tk,
		});
	});

	const xMax = todayText != null && todayText > maxDate ? todayText : maxDate;
	return {
		...themeOptions,
		tooltip: {
			trigger: "item",
			formatter: (params: any) => {
				const tk = params.data?._task;
				if (!tk) return "";
				return [
					`<b>${tk.name}</b>`,
					tk.majorProjectName ? `重大项目: ${tk.majorProjectName}` : "",
					tk.subprojectName ? `子项目: ${tk.subprojectName}` : "",
					`类型: ${tk.type}`,
					`责任人: ${tk.owner}`,
					tk.status ? `状态: ${tk.status}` : "",
					`计划: ${tk.planDate}`,
					tk.actualDate ? `实际: ${tk.actualDate}` : "实际: 未完成",
					tk.delayDays ? `超期: ${tk.delayDays}天` : "",
					`风险: ${tk.riskLevel}`,
				]
					.filter(Boolean)
					.join("<br/>");
			},
		},
		grid: { left: 120, right: 40, top: 30, bottom: 50 },
		xAxis: {
			type: "time",
			min: minDate,
			max: xMax,
			axisLabel: { color: t.textSecondary, fontSize: 11 },
			splitLine: { lineStyle: { color: t.echarts.splitLineColor, type: "dashed" } },
		},
		yAxis: {
			type: "category",
			data: categories,
			inverse: true,
			axisLabel: {
				color: t.textPrimary,
				fontSize: 11,
				width: 100,
				overflow: "truncate" as const,
			},
			splitLine: { show: false },
		},
		dataZoom: [{ type: "inside", xAxisIndex: 0 }],
		series: [
			{
				type: "custom",
				renderItem: (params: any, api: any) => {
					const startVal = api.value(0);
					const catIdx = api.value(1);
					const duration = api.value(2);
					const endVal = startVal + duration;
					const startPx = api.coord([startVal, catIdx]);
					const endPx = api.coord([endVal, catIdx]);
					const categoryHeight = typeof api.size === "function" ? api.size([0, 1])[1] : 30;
					const barHeight = categoryHeight * 0.6;
					const baseStyle = typeof api.style === "function" ? api.style() : {};
					const fillColor =
						(typeof api.visual === "function" ? api.visual("color") : null) ||
						baseStyle.fill ||
						barSeries[params.dataIndex]?.itemStyle?.color ||
						"#1890ff";
					const style = { ...baseStyle, fill: fillColor };
					// 里程碑节点画菱形
					if (params.data?._task?.type === "里程碑节点") {
						const sz = Math.min(categoryHeight * 0.7, 16);
						return {
							type: "diamond",
							shape: { cx: startPx[0], cy: startPx[1], width: sz, height: sz },
							style,
						};
					}
					return {
						type: "rect",
						shape: {
							x: startPx[0],
							y: startPx[1] - barHeight / 2,
							width: Math.max(endPx[0] - startPx[0], 4),
							height: barHeight,
							r: [2, 2, 2, 2],
						},
						style,
					};
				},
				encode: { x: [0], y: 1 },
				data: barSeries,
				...(todayText == null
					? {}
					: {
							markLine: {
								silent: true,
								symbol: "none",
								lineStyle: { color: "#ff4d4f", type: "dashed", width: 2 },
								data: [{ xAxis: new Date(todayText).getTime() }],
								label: { formatter: "今日", position: "start", color: "#ff4d4f", fontSize: 11 },
							},
						}),
			},
		],
	};
}
