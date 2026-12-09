export interface AnnualGanttColumn {
	field: string;
	title?: string;
	width?: number;
	hidden?: boolean;
}

export interface AnnualGanttSettings {
	viewMode?: "fit" | "scroll";
	monthWidth?: number;
	rowHeight?: number;
	barHeight?: number;
	taskFontSize?: number;
	monthFontSize?: number;
	columns?: AnnualGanttColumn[];
	colors?: Partial<Record<"implementation" | "acceptance" | "ongoing", string>>;
	projectColors?: Record<string, string>;
	collapsible?: boolean;
	defaultCollapsed?: boolean;
	tooltipFields?: string[];
}

export const ANNUAL_GANTT_LIMITS = {
	monthWidth: { min: 48, max: 180, defaultValue: 86 },
	columnWidth: { min: 70, max: 420 },
	rowHeight: { min: 18, max: 64 },
	barHeight: { min: 6, max: 40 },
	taskFontSize: { min: 8, max: 32 },
	monthFontSize: { min: 8, max: 32 },
} as const;

function asRecord(value: unknown): Record<string, unknown> {
	return value && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : {};
}

function readText(value: unknown): string {
	return typeof value === "string" ? value.trim() : "";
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
		monthWidth: readSize(settings.monthWidth, ANNUAL_GANTT_LIMITS.monthWidth),
		rowHeight: readSize(settings.rowHeight, ANNUAL_GANTT_LIMITS.rowHeight),
		barHeight: readSize(settings.barHeight, ANNUAL_GANTT_LIMITS.barHeight),
		taskFontSize: readSize(settings.taskFontSize, ANNUAL_GANTT_LIMITS.taskFontSize),
		monthFontSize: readSize(settings.monthFontSize, ANNUAL_GANTT_LIMITS.monthFontSize),
		columns,
		colors: {
			implementation: readColor(colors.implementation),
			acceptance: readColor(colors.acceptance),
			ongoing: readColor(colors.ongoing),
		},
		projectColors: Object.fromEntries(projectColors),
		collapsible: typeof settings.collapsible === "boolean" ? settings.collapsible : undefined,
		defaultCollapsed: settings.defaultCollapsed === true ? true : undefined,
		tooltipFields,
	};
}
