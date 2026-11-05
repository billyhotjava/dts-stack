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

export type GanttTone = "normal" | "warn" | "high";

/**
 * Screen-editable look of the hierarchical gantt (gantt-chart config gantt*). Every field is optional;
 * an omitted one keeps the built-in look that existing screens rely on.
 */
export type GanttStyleOptions = {
	toneColors?: Partial<Record<GanttTone, string>>;
	headerBg?: string;
	rowBg?: string;
	leftWidth?: number;
	rowHeight?: number;
	barHeight?: number;
	fontScale?: number;
	/** Timeline tick labels (时间轴字号), px; wins over fontScale there. */
	axisFontSize?: number;
	/** Left grid text and its header row (任务列字号), px; wins over fontScale there. */
	labelFontSize?: number;
};

const configText = (value: unknown): string | undefined =>
	typeof value === "string" && value.trim() ? value.trim() : undefined;

const configNumber = (value: unknown, min: number, max: number): number | undefined => {
	const parsed = typeof value === "number" ? value : typeof value === "string" && value.trim() ? Number(value) : NaN;
	return Number.isFinite(parsed) ? Math.min(max, Math.max(min, parsed)) : undefined;
};

export function resolveGanttStyleOptions(config: Record<string, unknown>): GanttStyleOptions {
	const toneColors: Partial<Record<GanttTone, string>> = {};
	for (const [tone, key] of [
		["normal", "ganttNormalColor"],
		["warn", "ganttWarnColor"],
		["high", "ganttHighColor"],
	] as const) {
		const color = configText(config[key]);
		if (color) toneColors[tone] = color;
	}
	return {
		toneColors: Object.keys(toneColors).length ? toneColors : undefined,
		headerBg: configText(config.ganttHeaderBg),
		rowBg: configText(config.ganttRowBg),
		leftWidth: configNumber(config.ganttLeftWidth, 200, 1600),
		rowHeight: configNumber(config.ganttRowHeight, 40, 160),
		barHeight: configNumber(config.ganttBarHeight, 8, 60),
		fontScale: configNumber(config.ganttFontScale, 0.6, 2),
		axisFontSize: configNumber(config.ganttAxisFontSize, 10, 40),
		labelFontSize: configNumber(config.ganttLabelFontSize, 10, 40),
	};
}

/** Left-grid columns of the hierarchical gantt after the name column. */
export type GanttGridColumnKey = "unit" | "rate" | "date";

export type GanttLegendLabelKey = "title" | GanttTone | "today";

/**
 * Screen-editable toolbar, left grid, wording and line colors of the hierarchical gantt (the other gantt-chart
 * config gantt* keys). Like GanttStyleOptions, an omitted field keeps the built-in behaviour.
 */
export type GanttViewOptions = {
	hideZoom?: boolean;
	zoomLabel?: string;
	hideExpandButtons?: boolean;
	hideLegend?: boolean;
	hideDateRange?: boolean;
	nameHeader?: string;
	/** A width is in px; the name column takes the rest. */
	columns: Partial<Record<GanttGridColumnKey, { header?: string; hidden?: boolean; width?: number }>>;
	hideSubline?: boolean;
	indent?: number;
	barLabel?: "name" | "none";
	hideToday?: boolean;
	colors: {
		headerText?: string;
		text?: string;
		hoverBg?: string;
		line?: string;
		today?: string;
		barText?: string;
		toolbarText?: string;
	};
	legendLabels: Partial<Record<GanttLegendLabelKey, string>>;
	emptyText?: string;
	noPlanText?: string;
};

const configFlag = (value: unknown): true | undefined => (value === true ? true : undefined);

/** Drops unset entries, so an untouched config resolves to empty groups. */
function definedOnly<T extends Record<string, unknown>>(entries: T): Partial<T> {
	return Object.fromEntries(Object.entries(entries).filter(([, value]) => value !== undefined)) as Partial<T>;
}

export function resolveGanttViewOptions(config: Record<string, unknown>): GanttViewOptions {
	const columns: GanttViewOptions["columns"] = {};
	for (const [column, headerKey, hideKey, widthKey] of [
		["unit", "ganttUnitHeader", "ganttHideUnitColumn", "ganttUnitColumnWidth"],
		["rate", "ganttRateHeader", "ganttHideRateColumn", "ganttRateColumnWidth"],
		["date", "ganttDateHeader", "ganttHideDateColumn", "ganttDateColumnWidth"],
	] as const) {
		const options = definedOnly({
			header: configText(config[headerKey]),
			hidden: configFlag(config[hideKey]),
			width: configNumber(config[widthKey], 40, 400),
		});
		if (Object.keys(options).length) columns[column] = options;
	}
	const barLabel = config.ganttBarLabel;
	return {
		...definedOnly({
			hideZoom: configFlag(config.ganttHideZoom),
			zoomLabel: configText(config.ganttZoomLabel),
			hideExpandButtons: configFlag(config.ganttHideExpandButtons),
			hideLegend: configFlag(config.ganttHideLegend),
			hideDateRange: configFlag(config.ganttHideDateRange),
			nameHeader: configText(config.ganttNameHeader),
			hideSubline: configFlag(config.ganttHideSubline),
			indent: configNumber(config.ganttIndent, 0, 60),
			barLabel: barLabel === "name" || barLabel === "none" ? barLabel : undefined,
			hideToday: configFlag(config.ganttHideToday),
			emptyText: configText(config.ganttEmptyText),
			noPlanText: configText(config.ganttNoPlanText),
		}),
		columns,
		colors: definedOnly({
			headerText: configText(config.ganttHeaderTextColor),
			text: configText(config.ganttTextColor),
			hoverBg: configText(config.ganttHoverBg),
			line: configText(config.ganttLineColor),
			today: configText(config.ganttTodayColor),
			barText: configText(config.ganttBarTextColor),
			toolbarText: configText(config.ganttToolbarTextColor),
		}),
		legendLabels: definedOnly({
			title: configText(config.ganttLegendTitle),
			normal: configText(config.ganttNormalLabel),
			warn: configText(config.ganttWarnLabel),
			high: configText(config.ganttHighLabel),
			today: configText(config.ganttTodayLabel),
		}),
	};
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
