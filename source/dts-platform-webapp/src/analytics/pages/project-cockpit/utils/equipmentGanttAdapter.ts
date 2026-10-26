import type { CardData, MajorProject } from "../../screens/types";
import { aggregateMajorProjects, type FlatProjectNodeRow } from "./majorProjectAggregator";
import { equipmentRuntimeStatus } from "./equipmentRuntimeStatus";

export type EquipmentGanttProject = MajorProject & {
	equipmentId: string;
	parentEquipmentId: string;
	seqNo: string;
	displayOrder: number;
	equipmentPlanStart?: string;
	equipmentPlanEnd?: string;
	equipmentTone: "normal" | "warn" | "high";
};
export type EquipmentGanttRow = {
	project: EquipmentGanttProject;
	depth: number;
	hasChildren: boolean;
	expanded: boolean;
};

/** Ordering fallback for source rows without _dts_row_number; it never establishes parentage. */
function equipmentSequenceParts(value: string): number[] | undefined {
	const label = value.replace(/[\s（）()、]/g, "");
	if (/^\d+(?:\.\d+)*$/.test(label)) return label.split(".").map(Number);
	if (!/^[零〇一二三四五六七八九十百千]+$/.test(label)) return undefined;
	const digits: Record<string, number> = {
		零: 0,
		〇: 0,
		一: 1,
		二: 2,
		三: 3,
		四: 4,
		五: 5,
		六: 6,
		七: 7,
		八: 8,
		九: 9,
	};
	const units: Record<string, number> = { 十: 10, 百: 100, 千: 1000 };
	let result = 0,
		digit = 0;
	for (const character of label) {
		if (character in units) {
			result += (digit || 1) * units[character];
			digit = 0;
		} else digit = digits[character];
	}
	return [result + digit];
}

/** Device identity comes from source keys, never display names or sequence labels. */
export function buildEquipmentGanttProjects(cardData: CardData, now = Date.now()): EquipmentGanttProject[] {
	const indices = new Map((cardData.cols ?? []).map((c, i) => [c.name, i]));
	const hasRuntimeDates =
		["plan_finish_date", "计划完成日期"].some((name) => indices.has(name)) &&
		["actual_finish_date", "实际完成日期"].some((name) => indices.has(name));
	const pick = (row: unknown[], ...names: string[]) => {
		const index = names.map((name) => indices.get(name)).find((i) => i !== undefined);
		return index === undefined ? undefined : row[index];
	};
	const str = (value: unknown) => (value == null ? "" : String(value).trim());
	const bool = (value: unknown) => [true, 1, "true", "t", "1", "yes"].includes(value as never);
	const number = (value: unknown) =>
		value == null || value === "" || !Number.isFinite(Number(value)) ? undefined : Number(value);
	const priority = { normal: 0, warn: 1, high: 2 };
	const grouped = new Map<
		string,
		{ model: EquipmentGanttProject; nodes: FlatProjectNodeRow[]; currentDelay?: number }
	>();
	for (const row of cardData.rows ?? []) {
		const id = str(pick(row, "device_no", "task_no", "设备编号"));
		if (!id) continue;
		let group = grouped.get(id);
		if (!group) {
			const rate = number(pick(row, "milestone_progress_rate", "completion_rate"));
			const legacyLabel = str(pick(row, "重大项目")).replace(/^[│\s]+/u, "");
			const legacySuffix = `[${id}]`;
			const legacyName = legacyLabel.endsWith(legacySuffix)
				? legacyLabel.slice(0, -legacySuffix.length).trim()
				: legacyLabel;
			group = {
				model: {
					name: str(pick(row, "device_name", "task_name", "设备名称")) || legacyName || id,
					equipmentId: id,
					equipmentTone: "normal",
					parentEquipmentId: str(pick(row, "parent_device_no", "parent_task_no", "父设备编号")),
					seqNo: str(pick(row, "seq_no", "序号")),
					displayOrder: number(pick(row, "display_order")) ?? Number.MAX_SAFE_INTEGER,
					responsibleDept: str(pick(row, "resp_unit", "责任科室", "责任单位")),
					manager: str(pick(row, "resp_person", "责任人")),
					plannedDeliveryDate: str(pick(row, "capability_deadline", "后墙时间")) || undefined,
					kpi: rate == null ? undefined : { completionRate: rate },
					subprojects: [],
				},
				nodes: [],
			};
			grouped.set(id, group);
		}
		const runtime = hasRuntimeDates
			? equipmentRuntimeStatus(
				str(pick(row, "plan_finish_date", "计划完成日期")),
				str(pick(row, "actual_finish_date", "实际完成日期")),
				now,
			)
			: undefined;
		const completed = runtime?.completed ?? bool(pick(row, "is_completed", "是否完成"));
		const risk = runtime?.risk ?? str(pick(row, "risk_level", "风险等级"));
		const delay = runtime?.delay ?? number(pick(row, "delay_days", "延期天数")) ?? 0;
		const overdue = runtime?.overdue ?? bool(pick(row, "is_overdue_open", "是否未完成"));
		const completedLate = runtime?.completedLate ?? bool(pick(row, "is_overdue_completed", "是否超期完成"));
		const tone =
			!completed && (overdue || risk === "高") ? "high"
				: (!completed && risk === "中") || delay > 0 || completedLate ? "warn" : "normal";
		const node = str(pick(row, "milestone_label", "任务"));
		if (!node) continue; // LEFT JOIN placeholders keep equipment visible without inventing milestones.
		// Rows arrive in node order, so the first unfinished one is the device's current node. Its delay_days is
		// viewing day − planned finish once overdue and 0 before that.
		if (!completed && group.currentDelay === undefined) group.currentDelay = Math.max(0, delay);
		if (priority[tone] > priority[group.model.equipmentTone]) group.model.equipmentTone = tone;
		group.nodes.push({
			重大项目: id,
			子项目: str(pick(row, "stage_label", "子项目")) || "采购节点",
			任务: node,
			类型: str(pick(row, "stage_label", "类型")),
			计划开始日期: str(pick(row, "plan_start_date", "计划开始日期")) || null,
			计划完成日期: str(pick(row, "plan_finish_date", "计划完成日期")) || null,
			实际开始日期: str(pick(row, "actual_start_date", "实际开始日期")) || null,
			实际完成日期: str(pick(row, "actual_finish_date", "实际完成日期")) || null,
			是否完成: completed,
			是否超期完成: completedLate,
			是否未完成: overdue,
			延期天数: delay,
			风险等级: risk,
			完成情况: runtime?.label ?? str(pick(row, "status_label", "完成情况")),
			责任科室: group.model.responsibleDept,
			责任人: group.model.manager,
		});
	}
	const projects = [...grouped.values()]
		.map(({ model, nodes }) => {
			const aggregate = aggregateMajorProjects(nodes)[0];
			return {
				...aggregate,
				...model,
				kpi: aggregate?.kpi || model.kpi ? { ...aggregate?.kpi, ...model.kpi } : undefined,
				plannedDeliveryDate: model.plannedDeliveryDate ?? aggregate?.plannedDeliveryDate,
				subprojects: aggregate?.subprojects ?? [],
			};
		})
		.sort((a, b) => {
			if (a.displayOrder !== b.displayOrder) return a.displayOrder - b.displayOrder;
			const first = equipmentSequenceParts(a.seqNo),
				second = equipmentSequenceParts(b.seqNo);
			if (first && second) {
				for (let i = 0; i < Math.max(first.length, second.length); i++) {
					const difference = (first[i] ?? -1) - (second[i] ?? -1);
					if (difference) return difference;
				}
			}
			return a.equipmentId.localeCompare(b.equipmentId, undefined, { numeric: true });
		});
	const byId = new Map(projects.map((p) => [p.equipmentId, p]));
	// Missing ancestors and corrupt cycles must not hide otherwise valid equipment.
	const broken = new Set<string>();
	for (const p of projects) {
		const seen = new Set([p.equipmentId]);
		let parent = p.parentEquipmentId;
		while (byId.has(parent)) {
			if (seen.has(parent)) {
				broken.add(p.equipmentId);
				break;
			}
			seen.add(parent);
			parent = byId.get(parent)!.parentEquipmentId;
		}
	}
	for (const p of projects) if (!byId.has(p.parentEquipmentId) || broken.has(p.equipmentId)) p.parentEquipmentId = "";
	const ordered = flattenEquipmentProjects(projects, new Set()).map((row) => row.project);
	for (const p of ordered) {
		const dates = p.subprojects
			.flatMap((s) => s.tasks.flatMap((t) => [t.planStartDate ?? t.planDate, t.planEndDate]))
			.filter((d): d is string => !!d && Number.isFinite(Date.parse(d)))
			.sort();
		p.equipmentPlanStart = dates[0];
		p.equipmentPlanEnd = dates[dates.length - 1];
	}
	// Summary rows use descendant plan spans; each device keeps its own back-wall deadline.
	for (const p of [...ordered].reverse()) {
		const parent = byId.get(p.parentEquipmentId);
		if (!parent) continue;
		if (priority[p.equipmentTone] > priority[parent.equipmentTone]) parent.equipmentTone = p.equipmentTone;
		if (p.equipmentPlanStart && (!parent.equipmentPlanStart || p.equipmentPlanStart < parent.equipmentPlanStart))
			parent.equipmentPlanStart = p.equipmentPlanStart;
		if (p.equipmentPlanEnd && (!parent.equipmentPlanEnd || p.equipmentPlanEnd > parent.equipmentPlanEnd))
			parent.equipmentPlanEnd = p.equipmentPlanEnd;
	}
	// 延期时间 (S10DC-190): a leaf takes its current node's delay, a parent the largest delay among its leaves; nodes
	// a parent row carries itself do not count.
	const parents = new Set(projects.map((p) => p.parentEquipmentId).filter(Boolean));
	const delays = new Map<string, number>();
	for (const p of [...ordered].reverse()) {
		const delay = parents.has(p.equipmentId)
			? (delays.get(p.equipmentId) ?? 0)
			: (grouped.get(p.equipmentId)?.currentDelay ?? 0);
		delays.set(p.equipmentId, delay);
		if (p.parentEquipmentId) delays.set(p.parentEquipmentId, Math.max(delays.get(p.parentEquipmentId) ?? 0, delay));
		p.kpi = { ...p.kpi, delayDays: delay };
	}
	return projects;
}

export function flattenEquipmentProjects(
	projects: EquipmentGanttProject[],
	collapsed: ReadonlySet<string>,
): EquipmentGanttRow[] {
	const children = new Map<string, EquipmentGanttProject[]>();
	for (const p of projects) {
		const list = children.get(p.parentEquipmentId) ?? [];
		list.push(p);
		children.set(p.parentEquipmentId, list);
	}
	const ids = new Set(projects.map((p) => p.equipmentId));
	const stack = projects
		.filter((p) => !ids.has(p.parentEquipmentId))
		.reverse()
		.map((project) => ({ project, depth: 0 }));
	const result: EquipmentGanttRow[] = [];
	while (stack.length) {
		const row = stack.pop()!;
		const nested = children.get(row.project.equipmentId) ?? [];
		const expanded = !collapsed.has(row.project.equipmentId);
		result.push({ ...row, hasChildren: nested.length > 0, expanded });
		if (expanded) for (const project of [...nested].reverse()) stack.push({ project, depth: row.depth + 1 });
	}
	return result;
}
