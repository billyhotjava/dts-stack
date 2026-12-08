import { formatOrgShortName, type OrgShortNameMap } from "../../screens/renderers/shared/orgShortName";

/**
 * Which query column feeds which gantt field (sprint108 F3-T01). The default names are the candidate lists the gantt
 * readers had hard-coded, in the same order; `config.ganttFields` (logical field → column name) comes first.
 *
 * - equipment: equipmentGanttAdapter (hierarchyMode=equipment)
 * - project: the project summary rows of board-hierarchical (projectGanttRows)
 * - tasks: cardDataMapper's task list for the plain and `board` gantts
 */
export type GanttFieldKey =
	| "id"
	| "parentId"
	| "name"
	| "seqNo"
	| "displayOrder"
	| "unit"
	| "owner"
	| "manager"
	| "leader"
	| "deadline"
	| "progress"
	| "planStart"
	| "planEnd"
	| "actualStart"
	| "actualEnd"
	| "baselineStart"
	| "baselineEnd"
	| "planDate"
	| "actualDate"
	| "baselineDate"
	| "completed"
	| "overdueOpen"
	| "overdueCompleted"
	| "incomplete"
	| "delayDays"
	| "risk"
	| "riskContent"
	| "delayImpact"
	| "statusLabel"
	| "node"
	| "stage"
	| "level"
	| "majorProjectId"
	| "majorProjectName"
	| "subprojectId"
	| "subprojectName";

export type GanttPreset = "equipment" | "project" | "tasks";

export const GANTT_FIELD_DEFAULTS: Record<GanttPreset, Partial<Record<GanttFieldKey, readonly string[]>>> = {
	equipment: {
		id: ["device_no", "task_no", "设备编号"],
		parentId: ["parent_device_no", "parent_task_no", "父设备编号"],
		name: ["device_name", "task_name", "设备名称"],
		seqNo: ["seq_no", "序号"],
		displayOrder: ["display_order"],
		unit: ["resp_unit", "责任科室", "责任单位"],
		owner: ["resp_person", "责任人"],
		deadline: ["capability_deadline", "后墙时间"],
		progress: ["milestone_progress_rate", "completion_rate"],
		planStart: ["plan_start_date", "计划开始日期"],
		planEnd: ["plan_finish_date", "计划完成日期"],
		actualStart: ["actual_start_date", "实际开始日期"],
		actualEnd: ["actual_finish_date", "实际完成日期"],
		completed: ["is_completed", "是否完成"],
		overdueOpen: ["is_overdue_open", "是否未完成"],
		overdueCompleted: ["is_overdue_completed", "是否超期完成"],
		delayDays: ["delay_days", "延期天数"],
		risk: ["risk_level", "风险等级"],
		statusLabel: ["status_label", "完成情况"],
		node: ["milestone_label", "任务"],
		subprojectName: ["stage_label", "子项目"],
		stage: ["stage_label", "类型"],
	},
	project: {
		majorProjectName: ["重大项目"],
		subprojectName: ["子项目"],
		node: ["任务"],
		stage: ["类型"],
		planStart: ["计划开始日期"],
		planEnd: ["计划完成日期"],
		actualStart: ["实际开始日期"],
		actualEnd: ["实际完成日期"],
		baselineStart: ["基线开始日期"],
		baselineEnd: ["基线结束日期"],
		planDate: ["计划日期"],
		actualDate: ["实际日期"],
		baselineDate: ["基线日期"],
		completed: ["是否完成"],
		overdueCompleted: ["是否超期完成"],
		incomplete: ["是否未完成"],
		delayDays: ["延期天数"],
		risk: ["风险等级"],
		statusLabel: ["完成情况"],
		unit: ["责任科室"],
		owner: ["责任人"],
		manager: ["项目经理"],
		leader: ["所领导"],
		riskContent: ["风险内容"],
		delayImpact: ["延期影响"],
	},
	tasks: {
		level: ["level"],
		id: ["id", "node_id"],
		name: ["node_task", "task_name", "name"],
		stage: ["node_type", "task_type", "type"],
		planStart: ["plan_start_date", "planStartDate", "计划开始日期", "计划开始日"],
		planEnd: ["plan_end_date", "plan_finish_date", "planEndDate", "计划完成日期", "计划完成日"],
		actualStart: ["actual_start_date", "actualStartDate", "实际开始日期", "实际开始日"],
		planDate: ["plan_date", "plan_start", "start_date", "planDate"],
		baselineStart: ["baseline_start_date", "baselineStartDate"],
		baselineEnd: ["baseline_end_date", "baselineEndDate"],
		actualDate: ["actual_date", "actual_end", "end_date", "actualDate"],
		completed: ["is_completed"],
		overdueCompleted: ["is_overdue_completed", "is_overdue"],
		incomplete: ["is_incomplete"],
		delayDays: ["delay_days", "delayDays"],
		risk: ["risk_level", "riskLevel"],
		owner: ["owner", "owner_dept", "owner_user"],
		unit: ["dept", "ownerDept", "owner_dept"],
		majorProjectId: ["major_project_id", "majorProjectId"],
		majorProjectName: ["major_project_name", "majorProjectName"],
		subprojectId: ["subproject_id", "subprojectId"],
		subprojectName: ["subproject_name", "subprojectName"],
		statusLabel: ["completion_status", "status"],
	},
};

/** Display names for the editor's "字段对应" group and the import merge drawer. */
export const GANTT_FIELD_LABELS: Record<GanttFieldKey, string> = {
	id: "编号",
	parentId: "上级编号",
	name: "名称",
	seqNo: "序号",
	displayOrder: "排序",
	unit: "责任单位",
	owner: "责任人",
	manager: "项目经理",
	leader: "所领导",
	deadline: "后墙时间",
	progress: "完成率",
	planStart: "计划开始",
	planEnd: "计划完成",
	actualStart: "实际开始",
	actualEnd: "实际完成",
	baselineStart: "基线开始",
	baselineEnd: "基线结束",
	planDate: "计划日期",
	actualDate: "实际日期",
	baselineDate: "基线日期",
	completed: "是否完成",
	overdueOpen: "逾期未完成",
	overdueCompleted: "超期完成",
	incomplete: "未完成",
	delayDays: "延期天数",
	risk: "风险等级",
	riskContent: "风险内容",
	delayImpact: "延期影响",
	statusLabel: "状态文字",
	node: "节点名称",
	stage: "阶段/类型",
	level: "行层级",
	majorProjectId: "重大项目编号",
	majorProjectName: "重大项目",
	subprojectId: "子项目编号",
	subprojectName: "子项目",
};

/** Which reader a gantt component's config goes through. */
export function ganttPresetOf(config: Record<string, unknown>): GanttPreset {
	if (config.renderMode !== "board-hierarchical") return "tasks";
	return config.hierarchyMode === "equipment" ? "equipment" : "project";
}

/** The equipment adapter used a Map of column names, so a repeated name resolved to its last column. */
const LAST_COLUMN_WINS: Record<GanttPreset, boolean> = { equipment: true, project: false, tasks: false };

export interface ResolvedGanttColumns {
	/** Column index per field; no key when the query has none of its columns. */
	index: Partial<Record<GanttFieldKey, number>>;
	/** The column name actually used per field. */
	name: Partial<Record<GanttFieldKey, string>>;
	/** Configured columns the query does not have; the default columns were used instead. */
	missingOverrides: Array<{ field: GanttFieldKey; configured: string }>;
}

export function resolveGanttColumns(
	columns: readonly string[],
	preset: GanttPreset,
	overrides: Partial<Record<GanttFieldKey, string>> = {},
): ResolvedGanttColumns {
	const positions = new Map<string, number>();
	columns.forEach((column, position) => {
		if (LAST_COLUMN_WINS[preset] || !positions.has(column)) positions.set(column, position);
	});
	const resolved: ResolvedGanttColumns = { index: {}, name: {}, missingOverrides: [] };
	const defaults = GANTT_FIELD_DEFAULTS[preset];
	const fields = new Set([...Object.keys(defaults), ...Object.keys(overrides)] as GanttFieldKey[]);
	for (const field of fields) {
		const configured = overrides[field];
		if (configured && !positions.has(configured)) resolved.missingOverrides.push({ field, configured });
		const candidates = configured && positions.has(configured) ? [configured] : (defaults[field] ?? []);
		const column = candidates.find((candidate) => positions.has(candidate));
		if (column !== undefined) {
			resolved.index[field] = positions.get(column);
			resolved.name[field] = column;
		}
	}
	return resolved;
}

/** `config.ganttFields`, ignoring anything that is not a non-empty string. */
export function readGanttFieldOverrides(
	config: Record<string, unknown> | undefined,
): Partial<Record<GanttFieldKey, string>> {
	const raw = config?.ganttFields;
	if (!raw || typeof raw !== "object" || Array.isArray(raw)) return {};
	const out: Partial<Record<GanttFieldKey, string>> = {};
	for (const [field, column] of Object.entries(raw as Record<string, unknown>)) {
		if (typeof column === "string" && column.trim()) out[field as GanttFieldKey] = column.trim();
	}
	return out;
}

/* ---------- detail popup fields (sprint108 F3-T04) ---------- */

/** `config.ganttDetailFields`: query columns shown in the detail popup, in order. */
export interface GanttDetailField {
	column: string;
	label?: string;
}

/** Built-in field: the equipment deviation against the database day (逾期N天/延期N天/提前N天/按期). */
export const DEVIATION_FIELD = "@deviation";

/** What the popup shows when ganttDetailFields is not set: equipment node columns, project info rows. */
export const DEFAULT_DETAIL_FIELDS: Record<"equipment" | "project", readonly string[]> = {
	equipment: ["计划开始", "计划完成", "实际完成", "完成偏差"],
	project: ["责任部门", "项目经理", "所领导", "启动", "计划交付", "阶段"],
};

export interface ResolvedDetailField {
	column: string;
	label: string;
	/** Time fields are computed from the plan/actual dates and the database day, never read from the row (D19). */
	kind: "raw" | "unit" | "deviation" | "delayDays" | "overdueOpen" | "overdueCompleted";
}

export function readGanttDetailFields(config: Record<string, unknown> | undefined): GanttDetailField[] {
	const raw = config?.ganttDetailFields;
	if (!Array.isArray(raw)) return [];
	return raw.flatMap((item) => {
		if (!item || typeof item !== "object") return [];
		const column = (item as { column?: unknown }).column;
		const label = (item as { label?: unknown }).label;
		if (typeof column !== "string" || !column.trim()) return [];
		return [{ column: column.trim(), ...(typeof label === "string" && label.trim() ? { label: label.trim() } : {}) }];
	});
}

const TIME_FIELDS = ["delayDays", "overdueOpen", "overdueCompleted"] as const;

export function resolveDetailFields(
	fields: GanttDetailField[],
	columns: ResolvedGanttColumns,
	preset: GanttPreset,
): ResolvedDetailField[] {
	const runtimeDates =
		preset === "equipment" && columns.index.planEnd !== undefined && columns.index.actualEnd !== undefined;
	return fields.map(({ column, label }) => {
		if (column === DEVIATION_FIELD) return { column, label: label || "偏差（按今日）", kind: "deviation" };
		const timeField = runtimeDates ? TIME_FIELDS.find((field) => columns.name[field] === column) : undefined;
		if (timeField) return { column, label: `${label || column}（按今日）`, kind: timeField };
		return { column, label: label || column, kind: column === columns.name.unit ? "unit" : "raw" };
	});
}

export function formatDetailValue(value: unknown): string {
	if (value == null || value === "") return "--";
	if (typeof value === "boolean") return value ? "是" : "否";
	return String(value);
}

/** Keep separators and unconfigured units as entered, including external organizations. */
export function formatGanttUnit(value: string | undefined, names: OrgShortNameMap): string {
	const text = value ?? "";
	if (!names.size) return text;
	const exact = names.get(text.trim());
	if (exact !== undefined) return exact;
	return text.replace(/[^、，,；;\r\n]+/g, (unit) => formatOrgShortName(unit, names));
}
