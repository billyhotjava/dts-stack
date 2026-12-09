import type { CardData } from "../../types";

export const ANNUAL_GANTT_HEADERS = ["项目", "阶段事项", "开始月份", "验收月份"] as const;
export const ANNUAL_GANTT_END_MONTH = 12;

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

export function buildAnnualGantt(cardData: CardData | null | undefined) {
	const groups = new Map<string, AnnualGanttGroup>();
	const rowErrors: string[] = [];
	const columns = ANNUAL_GANTT_HEADERS.map((header) =>
		cardData?.cols.reduce<number[]>(
			(matches, column, index) => {
				if (column.name.trim() === header) matches.push(index);
				return matches;
			}, []
		) ?? []
	);
	const invalidFields = ANNUAL_GANTT_HEADERS.filter((_, index) => columns[index].length !== 1);
	if (invalidFields.length > 0) {
		return { groups: [], rowErrors, invalidFields };
	}

	cardData?.rows.forEach((row, index) => {
		const [project, name, start, acceptance] = columns.map(([column]) => String(row[column] ?? "").trim());
		if (!project && !name && !start && !acceptance) return;
		const startMonth = readMonth(start);
		const acceptanceMonth = readMonth(acceptance);
		const errorPrefix = `第 ${index + 1} 条事项`;

		if (!project || !name) {
			rowErrors.push(`${errorPrefix}需填写项目和阶段事项`);
			return;
		}
		if (startMonth === null || (acceptance && acceptanceMonth === null)) {
			rowErrors.push(`${errorPrefix}的月份需填写 1–12`);
			return;
		}
		if (acceptanceMonth !== null && acceptanceMonth < startMonth) {
			rowErrors.push(`${errorPrefix}的验收月份早于开始月份`);
			return;
		}

		const task = { row: index, project, name, startMonth, acceptanceMonth };
		const group = groups.get(project);
		if (group) group.tasks.push(task);
		else groups.set(project, { name: project, tasks: [task] });
	});
	return { groups: Array.from(groups.values()), rowErrors, invalidFields };
}
