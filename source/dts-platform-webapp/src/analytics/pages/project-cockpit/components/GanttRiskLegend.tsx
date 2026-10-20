import { resolveToneBackground } from "./GanttTimeline";
import type { GanttTone } from "./projectGanttBoard.helpers";

export function GanttRiskLegend({
	dark,
	toneColors,
	fontSize = 14,
}: {
	dark?: boolean;
	toneColors?: Partial<Record<GanttTone, string>>;
	fontSize?: number;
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
				color: dark ? "#e8ecf2" : "#475569",
			}}
		>
			<span>条形颜色：</span>
			{[
				{ tone: "normal", label: "正常", description: "节点按计划推进，或已按期完成。" },
				{ tone: "warn", label: "关注", description: "有临期节点、延期记录或逾期完成节点。" },
				{
					tone: "high",
					label: "逾期 / 高风险",
					description: "有逾期未完成或高风险未完成节点。父设备采用本级及下级中的最高风险颜色。",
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
			<span
				title="竖线标记当前日期；条形长度表示节点计划范围，父设备汇总下级计划范围。"
				style={{ display: "inline-flex", alignItems: "center", gap: 6, whiteSpace: "nowrap" }}
			>
				<span
					aria-hidden="true"
					style={{ display: "inline-block", width: 2, height: 16, background: "rgba(239,68,68,0.6)" }}
				/>
				今日（竖线）
			</span>
		</div>
	);
}
