const DAY_MS = 86_400_000;

export type EquipmentTaskDates = {
	planDate?: string;
	planStartDate?: string;
	planEndDate?: string;
	actualDate?: string;
};

/** Calendar dates only: no inferred actual start or baseline participates in equipment details. */
export function equipmentDateValue(value?: string): number | null {
	if (!value || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return null;
	const timestamp = Date.parse(value);
	return Number.isFinite(timestamp) && new Date(timestamp).toISOString().slice(0, 10) === value ? timestamp : null;
}

/** `now` is the database day (sprint108 D19/D20); without one nothing is judged against "today". */
export function resolveEquipmentTaskDates(task: EquipmentTaskDates, now: number | undefined) {
	const today = now == null ? null : new Date(now);
	const todayDate = today == null ? null : Date.UTC(today.getFullYear(), today.getMonth(), today.getDate());
	const start = equipmentDateValue(task.planStartDate ?? task.planDate);
	const finish = equipmentDateValue(task.planEndDate);
	const actual = equipmentDateValue(task.actualDate);
	const invalidActual = !!task.actualDate && actual == null;
	const overdue = todayDate != null && !invalidActual && actual == null && finish != null && finish < todayDate;
	const deviation =
		finish != null && actual != null
			? Math.round((actual - finish) / DAY_MS)
			: overdue && todayDate != null
				? Math.round((todayDate - finish!) / DAY_MS)
				: null;
	const deviationLabel =
		deviation == null
			? "—"
			: overdue
				? `逾期${deviation}天`
				: deviation > 0
					? `延期${deviation}天`
					: deviation < 0
						? `提前${-deviation}天`
						: "按期";
	const color = overdue ? "#dc2626" : deviation != null && deviation > 0 ? "#d97706" : "#059669";
	return {
		start,
		finish,
		actual,
		overdue,
		deviation,
		deviationLabel,
		color,
		actualLabel: actual != null ? task.actualDate! : invalidActual ? "日期无效" : overdue ? "已逾期" : "未完成",
		invalidPlan: start != null && finish != null && start > finish,
	};
}
