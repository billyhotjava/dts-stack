import { HealthScoreCard } from "./HealthScoreCard";

type Props = {
	overdueTaskCount: number;
	maxDelayDays: number;
	nextMilestoneName: string;
	dueSoonCount: number;
	busiestDept: string;
	onDrillOverdue?: () => void;
	onDrillMilestone?: () => void;
};

export function ExecutionKpiPanel(props: Props) {
	return (
		<div className="project-cockpit__metric-grid project-cockpit__metric-grid--execution">
			<HealthScoreCard
				label="延期任务"
				value={String(props.overdueTaskCount)}
				unit="个"
				tone={props.overdueTaskCount > 0 ? "error" : "success"}
				onDrill={props.onDrillOverdue}
			/>
			<HealthScoreCard
				label="最大延期"
				value={String(props.maxDelayDays)}
				unit="天"
				tone={props.maxDelayDays > 0 ? "warning" : "success"}
			/>
			<HealthScoreCard
				label="下一里程碑"
				value={props.nextMilestoneName || "--"}
				tone="info"
				onDrill={props.onDrillMilestone}
			/>
			<HealthScoreCard
				label="近期节点"
				value={String(props.dueSoonCount)}
				unit="项"
				hint={`最忙责任科室：${props.busiestDept || "--"}`}
				tone="default"
			/>
		</div>
	);
}
