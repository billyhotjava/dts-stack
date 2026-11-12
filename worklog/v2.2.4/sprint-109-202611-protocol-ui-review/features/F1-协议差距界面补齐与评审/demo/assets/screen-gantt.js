/* Existing pure Gantt field definitions; no query or backend client. */
window.DTS_SCREEN_GANTT=(function(){/**
 * Which query column feeds which gantt field (sprint108 F3-T01). The default names are the candidate lists the gantt
 * readers had hard-coded, in the same order; `config.ganttFields` (logical field → column name) comes first.
 *
 * - equipment: equipmentGanttAdapter (hierarchyMode=equipment)
 * - project: the project summary rows of board-hierarchical (projectGanttRows)
 * - tasks: cardDataMapper's task list for the plain and `board` gantts
 */
                           
	      
	            
	        
	         
	                
	        
	         
	           
	          
	            
	            
	             
	           
	               
	             
	                 
	               
	            
	              
	                
	             
	               
	                    
	              
	             
	        
	               
	               
	               
	        
	         
	         
	                  
	                    
	                
	                   

                                                            

const GANTT_FIELD_DEFAULTS                                                                         = {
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
const GANTT_FIELD_LABELS                                = {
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
function ganttPresetOf(config                         )              {
	if (config.renderMode !== "board-hierarchical") return "tasks";
	return config.hierarchyMode === "equipment" ? "equipment" : "project";
}

/** The equipment adapter used a Map of column names, so a repeated name resolved to its last column. */
const LAST_COLUMN_WINS                               = { equipment: true, project: false, tasks: false };

                                       
	                                                                             
	                                              
	                                               
	                                             
	                                                                                         
	                                                                      
 

function resolveGanttColumns(
	columns                   ,
	preset             ,
	overrides                                         = {},
)                       {
	const positions = new Map                ();
	columns.forEach((column, position) => {
		if (LAST_COLUMN_WINS[preset] || !positions.has(column)) positions.set(column, position);
	});
	const resolved                       = { index: {}, name: {}, missingOverrides: [] };
	const defaults = GANTT_FIELD_DEFAULTS[preset];
	const fields = new Set([...Object.keys(defaults), ...Object.keys(overrides)]                   );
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
function readGanttFieldOverrides(
	config                                     ,
)                                         {
	const raw = config?.ganttFields;
	if (!raw || typeof raw !== "object" || Array.isArray(raw)) return {};
	const out                                         = {};
	for (const [field, column] of Object.entries(raw                           )) {
		if (typeof column === "string" && column.trim()) out[field                 ] = column.trim();
	}
	return out;
}

/* ---------- detail popup fields (sprint108 F3-T04) ---------- */

/** `config.ganttDetailFields`: query columns shown in the detail popup, in order. */
                                   
	               
	               
 

/** Built-in field: the equipment deviation against the database day (逾期N天/延期N天/提前N天/按期). */
const DEVIATION_FIELD = "@deviation";

/** What the popup shows when ganttDetailFields is not set: equipment node columns, project info rows. */
const DEFAULT_DETAIL_FIELDS                                                     = {
	equipment: ["计划开始", "计划完成", "实际完成", "完成偏差"],
	project: ["责任部门", "项目经理", "所领导", "启动", "计划交付", "阶段"],
};

                                      
	               
	              
	                                                                                                               
	                                                                             
 

function readGanttDetailFields(config                                     )                     {
	const raw = config?.ganttDetailFields;
	if (!Array.isArray(raw)) return [];
	return raw.flatMap((item) => {
		if (!item || typeof item !== "object") return [];
		const column = (item                        ).column;
		const label = (item                       ).label;
		if (typeof column !== "string" || !column.trim()) return [];
		return [{ column: column.trim(), ...(typeof label === "string" && label.trim() ? { label: label.trim() } : {}) }];
	});
}

const TIME_FIELDS = ["delayDays", "overdueOpen", "overdueCompleted"]         ;

function resolveDetailFields(
	fields                    ,
	columns                      ,
	preset             ,
)                        {
	const runtimeDates =
		preset === "equipment" && columns.index.planEnd !== undefined && columns.index.actualEnd !== undefined;
	return fields.map(({ column, label }) => {
		if (column === DEVIATION_FIELD) return { column, label: label || "偏差（按今日）", kind: "deviation" };
		const timeField = runtimeDates ? TIME_FIELDS.find((field) => columns.name[field] === column) : undefined;
		if (timeField) return { column, label: `${label || column}（按今日）`, kind: timeField };
		return { column, label: label || column, kind: "raw" };
	});
}

function formatDetailValue(value         )         {
	if (value == null || value === "") return "--";
	if (typeof value === "boolean") return value ? "是" : "否";
	return String(value);
}
;return { GANTT_FIELD_DEFAULTS,GANTT_FIELD_LABELS,ganttPresetOf,DEFAULT_DETAIL_FIELDS,DEVIATION_FIELD,readGanttDetailFields };}());
window.DTS_SCREEN_GANTT_META={"source_file":"source/dts-platform-webapp/src/analytics/pages/project-cockpit/utils/ganttFields.ts","source_sha256":"7b21ea7ae2b3fe8820bfc916e2f793db3bff6abe7ae3a70561b667cd3a5249f9","scope":"Existing pure Gantt mapping definitions only"};
