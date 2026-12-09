import type { CardData } from "../../types";
import { ANNUAL_GANTT_DEFAULT_FIELDS, ANNUAL_GANTT_LIMITS, parseAnnualGanttYearMonth, resolveAnnualGanttFields, type AnnualGanttSettings } from "./annualGanttSettings";

export const ANNUAL_GANTT_HEADERS = Object.values(ANNUAL_GANTT_DEFAULT_FIELDS);
export const ANNUAL_GANTT_END_MONTH = ANNUAL_GANTT_LIMITS.month.max;
const MAX_VISIBLE_MONTHS = 120;

export interface AnnualGanttTask {
	row: number;
	project: string;
	name: string;
	startMonth: number;
	acceptanceMonth: number | null;
}

interface AnnualGanttGroup {
	name: string;
	tasks: AnnualGanttTask[];
}

function readMonth(value: string): number | null {
	const match = /^(\d{1,2})\s*月?$/.exec(value);
	const month = Number(match?.[1]);
	return month >= 1 && month <= ANNUAL_GANTT_END_MONTH ? month : null;
}

export function buildAnnualGantt(
	cardData: CardData | null | undefined,
	fieldMapping?: AnnualGanttSettings["fields"],
	periodMode?: AnnualGanttSettings["periodMode"],
) {
	const groups = new Map<string, AnnualGanttGroup>();
	const rowErrors: string[] = [];
	const fields = resolveAnnualGanttFields(fieldMapping);
	const headers = [fields.project, fields.task, fields.start, fields.acceptance];
	const columns = headers.map((header) =>
		cardData?.cols.reduce<number[]>(
			(matches, column, index) => {
				if (column.name.trim() === header) matches.push(index);
				return matches;
			}, []
		) ?? []
	);
	const invalidFields = [...new Set(headers.filter((header, index) =>
		columns[index].length !== 1 || headers.indexOf(header) !== headers.lastIndexOf(header),
	))];
	if (invalidFields.length > 0) {
		return { groups: [], rowErrors, invalidFields };
	}

	const crossYear = periodMode === "year-month";
	const parseMonth = crossYear ? parseAnnualGanttYearMonth : readMonth;
	cardData?.rows.forEach((row, index) => {
		const [project, name, start, acceptance] = columns.map(([column]) => String(row[column] ?? "").trim());
		if (!project && !name && !start && !acceptance) return;
		const startMonth = parseMonth(start);
		const acceptanceMonth = parseMonth(acceptance);
		const errorPrefix = `第 ${index + 1} 条事项`;

		if (!project || !name) {
			rowErrors.push(`${errorPrefix}需填写${fields.project}和${fields.task}`);
			return;
		}
		if (startMonth === null || (acceptance && acceptanceMonth === null)) {
			rowErrors.push(`${errorPrefix}${crossYear ? "的年月需填写 YYYY-MM" : "的月份需填写 1–12"}`);
			return;
		}
		if (acceptanceMonth !== null && acceptanceMonth < startMonth) {
			rowErrors.push(`${errorPrefix}的${fields.acceptance}早于${fields.start}`);
			return;
		}

		const task = { row: index, project, name, startMonth, acceptanceMonth };
		const group = groups.get(project);
		if (group) group.tasks.push(task);
		else groups.set(project, { name: project, tasks: [task] });
	});
	return { groups: Array.from(groups.values()), rowErrors, invalidFields };
}

export function resolveAnnualGanttAxis(groups: AnnualGanttGroup[], settings?: AnnualGanttSettings): {
	startMonth: number;
	endMonth: number;
	reportMonth: number;
	error?: string;
} {
	if (settings?.periodMode !== "year-month") {
		return {
			startMonth: settings?.startMonth ?? ANNUAL_GANTT_LIMITS.month.min,
			endMonth: settings?.endMonth ?? ANNUAL_GANTT_END_MONTH,
			reportMonth: settings?.reportMonth ?? ANNUAL_GANTT_END_MONTH,
		};
	}

	const selectedStart = parseAnnualGanttYearMonth(settings.startYearMonth);
	const selectedEnd = parseAnnualGanttYearMonth(settings.endYearMonth);
	const selectedReport = parseAnnualGanttYearMonth(settings.reportYearMonth);
	let earliest = Infinity;
	let latest = -Infinity;
	for (const group of groups) {
		for (const task of group.tasks) {
			earliest = Math.min(earliest, task.startMonth);
			latest = Math.max(latest, task.acceptanceMonth ?? task.startMonth);
		}
	}
	const inferredStart = Number.isFinite(earliest) ? earliest : selectedEnd ?? selectedReport ?? 0;
	const startMonth = selectedStart ?? Math.min(inferredStart, selectedEnd ?? inferredStart);
	const endMonth = selectedEnd ?? Math.max(startMonth, latest, selectedReport ?? startMonth);
	const reportMonth = selectedReport ?? endMonth;
	const axis = { startMonth, endMonth, reportMonth };
	if (endMonth < startMonth) return { ...axis, error: "显示结束年月早于显示起始年月。" };
	if (endMonth - startMonth + 1 > MAX_VISIBLE_MONTHS) {
		return { ...axis, error: `时间轴最多显示 ${MAX_VISIBLE_MONTHS} 个月，请缩小显示范围。` };
	}
	return axis;
}
