import { equipmentDateValue, resolveEquipmentTaskDates } from "../components/equipmentGanttDates.helpers";

/** Date-bearing equipment queries are evaluated on the viewing day, independent of the last dbt build. */
export function equipmentRuntimeStatus(planFinish: string, actualFinish: string, now: number) {
	const dates = resolveEquipmentTaskDates({ planEndDate: planFinish, actualDate: actualFinish }, now);
	const completed = dates.actual !== null;
	const delay = Math.max(0, dates.deviation ?? 0);
	const today = new Date(now);
	const day = Date.UTC(today.getFullYear(), today.getMonth(), today.getDate());
	const finish = equipmentDateValue(planFinish);
	const dueSoon = !completed && !actualFinish && finish !== null && finish >= day && finish - day <= 30 * 86400000;
	return {
		completed,
		delay,
		overdue: dates.overdue,
		completedLate: completed && delay > 0,
		risk: dates.overdue ? "高" : dueSoon ? "中" : "低",
		label: completed
			? delay > 0
				? "逾期完成"
				: "已完成"
			: dates.overdue
				? "逾期未完成"
				: dueSoon
					? "临期未完成"
					: "未完成",
	};
}
