export type GanttOwnerLabelPlacement = "inside" | "outside-left" | "outside-right";

export function getGanttOwnerLabelPlacement(leftPercent: number, widthPercent: number): GanttOwnerLabelPlacement {
	const safeLeft = Math.max(0, Math.min(leftPercent, 100));
	const safeWidth = Math.max(widthPercent, 0);
	if (safeWidth >= 11) {
		return "inside";
	}
	return safeLeft + safeWidth > 82 ? "outside-left" : "outside-right";
}

type BaselineRangeSource = {
	planDate?: string;
	baselineStartDate?: string;
	baselineEndDate?: string;
};

export function resolveGanttBaselineRange(source: BaselineRangeSource): { startDate?: string; endDate?: string } {
	const startDate = source.baselineStartDate?.trim() || source.planDate?.trim();
	const endDate = source.baselineEndDate?.trim() || startDate;
	if (!startDate && !endDate) {
		return {};
	}
	if (!startDate) {
		return { startDate: endDate, endDate };
	}
	if (!endDate) {
		return { startDate, endDate: startDate };
	}
	return startDate <= endDate
		? { startDate, endDate }
		: { startDate: endDate, endDate: startDate };
}

export function resolveGanttSideTextStyle(sideTextColor?: string): { color: string } | undefined {
	const normalizedColor = sideTextColor?.trim();
	return normalizedColor ? { color: normalizedColor } : undefined;
}

/**
 * Left-grid columns of the flat (detail) gantt. "default" keeps the PJM layout every existing screen uses;
 * "planRange" shows 计划开始 / 计划完成 / 实际完成 for screens whose nodes only carry those three dates.
 */
export type GanttFlatColumnMode = "default" | "planRange";
export type GanttFlatColumnKey = "task" | "owner" | "planStart" | "planEnd" | "actualEnd" | "delay";

export type GanttFlatColumnLayout = {
	width: number;
	template: string;
	columns: Array<{ key: GanttFlatColumnKey; label: string }>;
};

const FLAT_COLUMN_LAYOUTS: Record<GanttFlatColumnMode, GanttFlatColumnLayout> = {
	default: {
		width: 480,
		template: "1.4fr 0.9fr 0.9fr 0.9fr 0.7fr",
		columns: [
			{ key: "task", label: "任务" },
			{ key: "owner", label: "责任人" },
			{ key: "planEnd", label: "计划" },
			{ key: "actualEnd", label: "实际" },
			{ key: "delay", label: "延期" },
		],
	},
	planRange: {
		width: 600,
		template: "1.3fr 0.7fr 0.85fr 0.85fr 0.85fr 0.55fr",
		columns: [
			{ key: "task", label: "任务" },
			{ key: "owner", label: "责任人" },
			{ key: "planStart", label: "计划开始" },
			{ key: "planEnd", label: "计划完成" },
			{ key: "actualEnd", label: "实际完成" },
			{ key: "delay", label: "延期" },
		],
	},
};

export function resolveGanttFlatColumns(mode?: unknown): GanttFlatColumnLayout {
	return mode === "planRange" ? FLAT_COLUMN_LAYOUTS.planRange : FLAT_COLUMN_LAYOUTS.default;
}

export type GanttLegendKey = "plan" | "actual" | "baseline" | "milestone" | "today";
const GANTT_LEGEND_KEYS: GanttLegendKey[] = ["plan", "actual", "baseline", "milestone", "today"];

/** Legend entries of the detail gantt in their fixed order; an absent or unusable list keeps all of them. */
export function resolveGanttLegend(items?: unknown): GanttLegendKey[] {
	if (!Array.isArray(items)) return GANTT_LEGEND_KEYS;
	const wanted = new Set(items.filter((item): item is string => typeof item === "string"));
	const picked = GANTT_LEGEND_KEYS.filter((key) => wanted.has(key));
	return picked.length ? picked : GANTT_LEGEND_KEYS;
}
