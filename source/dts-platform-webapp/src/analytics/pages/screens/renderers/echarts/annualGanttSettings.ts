export interface AnnualGanttColumn {
	field: string;
	title?: string;
	width?: number;
	hidden?: boolean;
}

export const ANNUAL_GANTT_DEFAULT_FIELDS = {
	project: "项目",
	task: "阶段事项",
	start: "开始月份",
	acceptance: "验收月份",
};

export const ANNUAL_GANTT_LABELS = {
	implementation: "实施",
	acceptance: "验收",
	ongoing: "进行中",
	reportCutoff: "统计截至",
	completed: "已验收",
	missingAcceptance: "未验收",
	leftHeader: "项目 / 阶段事项",
	project: "项目",
	start: "开始月份",
	acceptanceMonth: "验收月份",
	status: "状态",
	countUnit: "项",
	expandAll: "展开全部",
	collapseAll: "收起全部",
	empty: "暂无阶段事项",
	monthSuffix: "月",
};

const COLOR_KEYS = ["implementation", "acceptance", "ongoing", "text", "secondary", "header", "surface", "grid", "tooltip", "tooltipBorder"] as const;
const DISPLAY_KEYS = ["showLegend", "showReportCutoff", "showGroupCounts", "showGroupStatus", "showTooltip", "showOngoingLabel", "showGridLines", "showFoldControls", "freezeColumns", "freezeHeader"] as const;

export interface AnnualGanttSettings extends Partial<Record<(typeof DISPLAY_KEYS)[number], boolean>> {
	viewMode?: "fit" | "scroll";
	periodMode?: "year-month";
	startMonth?: number;
	endMonth?: number;
	reportMonth?: number;
	startYearMonth?: string;
	endYearMonth?: string;
	reportYearMonth?: string;
	monthWidth?: number;
	rowHeight?: number;
	barHeight?: number;
	barRadius?: number;
	implementationOpacity?: number;
	taskFontSize?: number;
	monthFontSize?: number;
	legendFontSize?: number;
	tooltipFontSize?: number;
	ongoingFontSize?: number;
	fields?: Partial<typeof ANNUAL_GANTT_DEFAULT_FIELDS>;
	labels?: Partial<typeof ANNUAL_GANTT_LABELS>;
	columns?: AnnualGanttColumn[];
	colors?: Partial<Record<(typeof COLOR_KEYS)[number], string>>;
	projectColors?: Record<string, string>;
	collapsible?: boolean;
	defaultCollapsed?: boolean;
	tooltipFields?: string[];
}

export const ANNUAL_GANTT_LIMITS = {
	month: { min: 1, max: 12 },
	monthWidth: { min: 48, max: 180, defaultValue: 86 },
	columnWidth: { min: 70, max: 420 },
	rowHeight: { min: 18, max: 64 },
	barHeight: { min: 6, max: 40 },
	barRadius: { min: 0, max: 20 },
	implementationOpacity: { min: 0, max: 100 },
	taskFontSize: { min: 8, max: 32 },
	monthFontSize: { min: 8, max: 32 },
	legendFontSize: { min: 8, max: 32 },
	tooltipFontSize: { min: 8, max: 32 },
	ongoingFontSize: { min: 8, max: 32 },
} as const;

function asRecord(value: unknown): Record<string, unknown> {
	return value && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : {};
}

function readText(value: unknown): string {
	return typeof value === "string" ? value.trim() : "";
}

export function parseAnnualGanttYearMonth(value: unknown): number | null {
	const match = /^(\d{4})-(\d{1,2})$/.exec(readText(value));
	if (!match) return null;
	const year = Number(match[1]);
	const month = Number(match[2]);
	if (year < 1 || month < ANNUAL_GANTT_LIMITS.month.min || month > ANNUAL_GANTT_LIMITS.month.max) return null;
	return year * 12 + month - 1;
}

export function formatAnnualGanttYearMonth(monthIndex: number): string {
	const year = Math.floor(monthIndex / 12);
	const month = monthIndex % 12 + 1;
	return `${String(year).padStart(4, "0")}-${String(month).padStart(2, "0")}`;
}

function readYearMonth(value: unknown): string | undefined {
	const monthIndex = parseAnnualGanttYearMonth(value);
	return monthIndex === null ? undefined : formatAnnualGanttYearMonth(monthIndex);
}

function readSize(value: unknown, limits: { min: number; max: number }): number | undefined {
	if (typeof value !== "number" || !Number.isFinite(value)) return undefined;
	return Math.round(Math.min(limits.max, Math.max(limits.min, value)));
}

function readColor(value: unknown): string | undefined {
	const text = readText(value);
	return /^#(?:[\da-f]{3,4}|[\da-f]{6}|[\da-f]{8})$/i.test(text) ? text : undefined;
}

export { readColor as readAnnualGanttColor };

function readNamedText(value: unknown, defaults: Record<string, string>) {
	const values = asRecord(value);
	return Object.fromEntries(Object.keys(defaults).flatMap((key) => {
		const text = readText(values[key]);
		return text ? [[key, text]] : [];
	}));
}

export function resolveAnnualGanttFields(fields?: AnnualGanttSettings["fields"]) {
	return { ...ANNUAL_GANTT_DEFAULT_FIELDS, ...readNamedText(fields, ANNUAL_GANTT_DEFAULT_FIELDS) };
}

export function resolveAnnualGanttLabels(labels?: AnnualGanttSettings["labels"]) {
	const configured = readNamedText(labels, ANNUAL_GANTT_LABELS);
	const acceptance = configured.acceptance ?? ANNUAL_GANTT_LABELS.acceptance;
	return {
		...ANNUAL_GANTT_LABELS,
		completed: `已${acceptance}`,
		missingAcceptance: `未${acceptance}`,
		acceptanceMonth: `${acceptance}月份`,
		...configured,
	};
}

export function readAnnualGanttSettings(value: unknown): AnnualGanttSettings {
	const settings = asRecord(value);
	const viewMode = settings.viewMode === "fit" || settings.viewMode === "scroll" ? settings.viewMode : undefined;
	const columnFields = new Set<string>();
	const columns = Array.isArray(settings.columns)
		? settings.columns.flatMap((value): AnnualGanttColumn[] => {
				const column = asRecord(value);
				const field = readText(column.field);
				if (!field || columnFields.has(field)) return [];
				columnFields.add(field);
				return [
					{
						field,
						title: readText(column.title) || undefined,
						width: readSize(column.width, ANNUAL_GANTT_LIMITS.columnWidth),
						hidden: column.hidden === true ? true : undefined,
					},
				];
			})
		: undefined;
	const colors = asRecord(settings.colors);
	const startMonth = readSize(settings.startMonth, ANNUAL_GANTT_LIMITS.month);
	const endMonth = readSize(settings.endMonth, ANNUAL_GANTT_LIMITS.month);
	const projectColors = Object.entries(asRecord(settings.projectColors)).flatMap(
		([project, value]): [string, string][] => {
			const name = project.trim();
			const color = readColor(value);
			return name && color ? [[name, color]] : [];
		},
	);
	const tooltipFields = Array.isArray(settings.tooltipFields)
		? Array.from(new Set(settings.tooltipFields.map(readText).filter(Boolean)))
		: undefined;

	return {
		viewMode,
		periodMode: settings.periodMode === "year-month" ? "year-month" : undefined,
		startMonth,
		endMonth: endMonth === undefined ? undefined : Math.max(startMonth ?? ANNUAL_GANTT_LIMITS.month.min, endMonth),
		reportMonth: readSize(settings.reportMonth, ANNUAL_GANTT_LIMITS.month),
		startYearMonth: readYearMonth(settings.startYearMonth),
		endYearMonth: readYearMonth(settings.endYearMonth),
		reportYearMonth: readYearMonth(settings.reportYearMonth),
		monthWidth: readSize(settings.monthWidth, ANNUAL_GANTT_LIMITS.monthWidth),
		rowHeight: readSize(settings.rowHeight, ANNUAL_GANTT_LIMITS.rowHeight),
		barHeight: readSize(settings.barHeight, ANNUAL_GANTT_LIMITS.barHeight),
		barRadius: readSize(settings.barRadius, ANNUAL_GANTT_LIMITS.barRadius),
		implementationOpacity: readSize(settings.implementationOpacity, ANNUAL_GANTT_LIMITS.implementationOpacity),
		taskFontSize: readSize(settings.taskFontSize, ANNUAL_GANTT_LIMITS.taskFontSize),
		monthFontSize: readSize(settings.monthFontSize, ANNUAL_GANTT_LIMITS.monthFontSize),
		legendFontSize: readSize(settings.legendFontSize, ANNUAL_GANTT_LIMITS.legendFontSize),
		tooltipFontSize: readSize(settings.tooltipFontSize, ANNUAL_GANTT_LIMITS.tooltipFontSize),
		ongoingFontSize: readSize(settings.ongoingFontSize, ANNUAL_GANTT_LIMITS.ongoingFontSize),
		fields: readNamedText(settings.fields, ANNUAL_GANTT_DEFAULT_FIELDS),
		labels: readNamedText(settings.labels, ANNUAL_GANTT_LABELS),
		columns,
		colors: Object.fromEntries(COLOR_KEYS.map((key) => [key, readColor(colors[key])])),
		...Object.fromEntries(DISPLAY_KEYS.map((key) => [key, typeof settings[key] === "boolean" ? settings[key] : undefined])),
		projectColors: Object.fromEntries(projectColors),
		collapsible: typeof settings.collapsible === "boolean" ? settings.collapsible : undefined,
		defaultCollapsed: settings.defaultCollapsed === true ? true : undefined,
		tooltipFields,
	};
}
