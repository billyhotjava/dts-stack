import { resolveToneBackground } from "./GanttTimeline";
import type { GanttLegendLabelKey, GanttTone } from "./projectGanttBoard.helpers";

export function GanttRiskLegend({
	dark,
	toneColors,
	fontSize = 14,
	labels,
	textColor,
	todayColor,
	hideToday,
}: {
	dark?: boolean;
	toneColors?: Partial<Record<GanttTone, string>>;
	fontSize?: number;
	/** Screen wording of the title and entries (gantt-chart config ganttLegendTitle and gantt*Label). */
	labels?: Partial<Record<GanttLegendLabelKey, string>>;
	textColor?: string;
	todayColor?: string;
	/** Goes with the hidden today line it explains. */
	hideToday?: boolean;
}) {
	return (
		<div
			role="group"
			aria-label="甘特条颜色说明"
			style={{
				display: "flex",
				flexWrap: "wrap",
				alignItems: "center",
				gap: "6px 14px",
				fontSize,
				color: textColor ?? (dark ? "#e8ecf2" : "#475569"),
			}}
		>
			<span>{labels?.title ?? "条形颜色："}</span>
			{[
				{ tone: "normal", label: labels?.normal ?? "正常", description: "节点按计划推进，或已按期完成。" },
				{ tone: "warn", label: labels?.warn ?? "关注", description: "有临期节点、延期记录或逾期完成节点。" },
				{
					tone: "high",
					label: labels?.high ?? "滞后",
					description: "有逾期未完成节点。父设备采用本级及下级中的最高风险颜色。",
				},
			].map(({ tone, label, description }) => (
				<span
					key={tone}
					title={description}
					style={{ display: "inline-flex", alignItems: "center", gap: 6, whiteSpace: "nowrap" }}
				>
					<span
						aria-hidden="true"
						style={{
							display: "inline-block",
							width: 22,
							height: 10,
							borderRadius: 5,
							background: resolveToneBackground(tone, toneColors),
						}}
					/>
					{label}
				</span>
			))}
			{hideToday ? null : (
				<span
					title="竖线标记当前日期；条形长度表示节点计划范围，父设备汇总下级计划范围。"
					style={{ display: "inline-flex", alignItems: "center", gap: 6, whiteSpace: "nowrap" }}
				>
					<span
						aria-hidden="true"
						style={{
							display: "inline-block",
							width: 2,
							height: 16,
							background: todayColor ?? "rgba(239,68,68,0.6)",
						}}
					/>
					{labels?.today ?? "今日（竖线）"}
				</span>
			)}
		</div>
	);
}
