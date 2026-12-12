// Screen Designer Component Types

import type { ProjectGanttTask } from "../project-cockpit/components/ProjectGanttBoard";

export type ScreenTheme =
	| "legacy-dark"
	| "titanium"
	| "glacier"
	| "light-business"
	| "dark-command"
	| "brand-custom"
	| "enterprise-light"
	| "enterprise-dark";

export interface ScreenCustomTheme {
	primaryColor?: string;
	backgroundColor?: string;
	textPrimary?: string;
	textSecondary?: string;
	borderColor?: string;
	cardBackground?: string;
	fontFamily?: string;
}

export interface ScreenGlobalVariable {
	key: string;
	label: string;
	type: "string" | "number" | "date";
	defaultValue?: string;
	description?: string;
	/** When this parent variable changes, clear this variable and reload its options */
	dependsOn?: string;
}

export interface CardParameterBinding {
	name: string;
	variableKey?: string;
	value?: string;
}

export interface ComponentInteractionMapping {
	variableKey: string;
	sourcePath: string; // e.g. name, seriesName, value, data.name
	transform?: "raw" | "string" | "number" | "lowercase" | "uppercase";
	fallbackValue?: string;
}

export type ScreenActionTrigger = "click" | "hover" | "timer";

export type ScreenActionConditionOperator = "eq" | "ne" | "gt" | "lt" | "contains" | "in";

export interface ScreenActionTriggerCondition {
	field: string;
	operator: ScreenActionConditionOperator;
	value: string;
}

export type VisibilityActionMode = "show" | "hide" | "toggle";

export interface ComponentInteractionConfig {
	enabled: boolean;
	mappings: ComponentInteractionMapping[];
	trigger?: ScreenActionTrigger;
	jumpEnabled?: boolean;
	jumpUrlTemplate?: string;
	jumpOpenMode?: "self" | "new-tab";
	timerIntervalSeconds?: number;
}

export type ScreenActionType =
	| "set-variable"
	| "drill-down"
	| "drill-up"
	| "drill-view"
	| "jump-url"
	| "open-url"
	| "open-panel"
	| "emit-intent"
	| "highlight"
	| "select"
	| "toggle-visibility"
	| "switch-page"
	| "trigger-refresh";

export interface ScreenComponentAction {
	id?: string;
	type: ScreenActionType;
	/** Trigger event for this action (defaults to 'click' when omitted). */
	trigger?: ScreenActionTrigger;
	label?: string;
	mappings?: ComponentInteractionMapping[];
	jumpUrlTemplate?: string;
	jumpOpenMode?: "self" | "new-tab";
	panelTitle?: string;
	panelBodyTemplate?: string;
	intentName?: string;
	intentPayloadTemplate?: string;
	/** drill-view: target view ID for in-page drill navigation */
	drillViewId?: string;
	/** drill-view: breadcrumb label */
	drillViewLabel?: string;
	/** highlight / select / toggle-visibility / trigger-refresh: target component IDs */
	targetComponentIds?: string[];
	/** highlight / select: source path to extract highlighted value (default 'name') */
	highlightSourcePath?: string;
	/** toggle-visibility: show / hide / toggle (default 'toggle') */
	visibilityMode?: VisibilityActionMode;
	/** switch-page: target screen page ID */
	targetPageId?: string;
	/** timer trigger: polling interval in seconds (1~3600s enforced at runtime) */
	intervalSeconds?: number;
	/** Optional conditional guard evaluated against runtime/event params before executing the action. */
	triggerCondition?: ScreenActionTriggerCondition;
}

export type DataTransformFilterOp =
	| "equals"
	| "notEquals"
	| "contains"
	| "gt"
	| "lt"
	| "gte"
	| "lte";

export type DataTransformComputeOp = "add" | "sub" | "mul" | "div";

export interface DataTransformFieldMappingItem {
	source: string;
	target: string;
}

export type DataTransformStep =
	| {
			id?: string;
			kind: "fieldMap";
			mappings: DataTransformFieldMappingItem[];
			pickOnly?: boolean;
	  }
	| {
			id?: string;
			kind: "filter";
			field: string;
			operator: DataTransformFilterOp;
			value: string;
	  }
	| {
			id?: string;
			kind: "sort";
			field: string;
			order: "asc" | "desc";
	  }
	| {
			id?: string;
			kind: "limit";
			count: number;
	  }
	| {
			id?: string;
			kind: "compute";
			leftField: string;
			operator: DataTransformComputeOp;
			rightMode?: "field" | "constant";
			rightField?: string;
			rightConstant?: number;
			outputField: string;
	  }
	| {
			id?: string;
			kind: "map-values";
			field: string;
			mappings: Record<string, string>;
			defaultValue?: string;
	  };

export interface DataTransformConfig {
	enabled: boolean;
	steps: DataTransformStep[];
}

export interface DrillLevel {
	label: string;
	dataSource?: DataSourceConfig;
	mappings?: ComponentInteractionMapping[];
	inheritContext?: boolean;
	cardId?: number;
	paramName?: string;
}

export interface DrillDownConfig {
	enabled: boolean;
	levels: DrillLevel[];
}

export type FieldMappingAggregation = "sum" | "count" | "avg" | "min" | "max";

export interface FieldMapping {
	dimension?: string; // 维度列名 (X 轴 / 名称)
	measures?: string[]; // 度量列名 (Y 轴, 多系列)
	groupBy?: string; // 分组列名
	sizeField?: string; // 大小映射列名 (scatter)
	aggregation?: FieldMappingAggregation;
	sortField?: string;
	sortOrder?: "asc" | "desc";
}

export interface ChartMarkLine {
	type: "value" | "average" | "min" | "max";
	value?: number;
	name?: string;
	color?: string;
	lineStyle?: "solid" | "dashed" | "dotted";
	axis?: "x" | "y";
}

export interface ChartMarkArea {
	name?: string;
	from: number;
	to: number;
	axis?: "x" | "y";
	color?: string;
}

export interface SeriesConditionalColor {
	operator: ">" | ">=" | "<" | "<=" | "==" | "between";
	value: number;
	valueTo?: number;
	color: string;
}

export const DRILLABLE_TYPES: Set<ComponentType> = new Set([
	"line-chart",
	"bar-chart",
	"pie-chart",
	"gauge-chart",
	"funnel-chart",
	"scatter-chart",
	"radar-chart",
	"combo-chart",
	"treemap-chart",
	"sunburst-chart",
	"map-chart",
	"matrix-chart",
	"bullet-chart",
	"range-bar-chart",
	"chord-chart",
	"table",
	"scroll-board",
	"number-card",
	"stat-card",
]);

export interface ScreenComponent {
	id: string;
	groupId?: string;
	parentContainerId?: string;
	type: ComponentType;
	name: string;
	x: number;
	y: number;
	width: number;
	height: number;
	zIndex: number;
	locked: boolean;
	visible: boolean;
	config: Record<string, unknown>;
	dataSource?: DataSourceConfig;
	drillDown?: DrillDownConfig;
	actions?: ScreenComponentAction[];
	// Legacy click interaction contract kept for backward compatibility.
	interaction?: ComponentInteractionConfig;
}

export type ComponentType =
	// ECharts 图表
	| "line-chart"
	| "bar-chart"
	| "pie-chart"
	| "gauge-chart"
	| "scatter-chart"
	| "radar-chart"
	| "funnel-chart"
	| "map-chart"
	| "combo-chart"
	| "wordcloud-chart"
	| "treemap-chart"
	| "sunburst-chart"
	| "waterfall-chart"
	| "gantt-chart"
	| "sankey-chart"
	| "heatmap-chart"
	| "graph-chart"
	| "candlestick-chart"
	| "boxplot-chart"
	| "parallel-chart"
	| "calendar-chart"
	| "tree-chart"
	| "themeRiver-chart"
	| "pictorialBar-chart"
	// 新增 ECharts 扩展图表（P2/P3）
	| "effectScatter-chart"
	| "lines-chart"
	| "bar-racing-chart"
	| "polar-line-chart"
	| "polar-bar-chart"
	| "liquidFill-chart"
	| "bar3D-chart"
	| "scatter3D-chart"
	| "line3D-chart"
	| "surface-chart"
	| "map3D-chart"
	// ECharts 6 & 业务扩展图表
	| "matrix-chart"
	| "bullet-chart"
	| "range-bar-chart"
	| "chord-chart"
	// DataV 装饰
	| "border-box"
	| "decoration"
	| "scroll-board"
	| "scroll-ranking"
	| "water-level"
	| "digital-flop"
	| "flyline-chart"
	| "percent-pond"
	// 基础组件
	| "title"
	| "markdown-text"
	| "number-card"
	| "progress-bar"
	| "tab-switcher"
	| "carousel"
	| "countdown"
	| "marquee"
	| "shape"
	| "container"
	| "datetime"
	| "image"
	| "icon"
	| "video"
	| "iframe"
	| "table"
	| "filter-input"
	| "filter-select"
	| "filter-date-range"
	| "richtext"
	// 企业组件
	| "section-panel"
	| "divider"
	| "stat-card"
	// 3D 可视化 (echarts-gl)
	| "globe-chart"
	| "bar3d-chart"
	| "scatter3d-chart";

export type DataSourceType = "static" | "api" | "card" | "sql" | "dataset" | "metric" | "database";
export type QuerySourceType = "metric" | "dataset" | "sql" | "card" | "api";

export interface DataSourceConfig {
	/**
	 * Canonical source type for Spec v2.
	 * Legacy payloads may still carry `type: "database"`.
	 */
	sourceType?: QuerySourceType;
	type: DataSourceType;
	/**
	 * Canonical classification identity for sources that cannot be resolved from
	 * an analytics card/metric/table id (notably HTTP API sources).
	 * Screen publish/export is blocked when an API source has no bound identity.
	 */
	classificationSubjectType?: "ASSET" | "DATASET" | "FIELD" | string;
	classificationSubjectKey?: string;
	refreshInterval?: number; // 刷新间隔(秒)
	staticData?: unknown;
	apiConfig?: {
		url: string;
		method: "GET" | "POST";
		headers?: Record<string, string>;
		params?: Record<string, string>;
		body?: string;
		responsePath?: string;
	};
	databaseConfig?: {
		// Prefer analytics database id; keep connectionId for backward compatibility.
		databaseId?: number;
		connectionId?: string;
		query: string;
		queryTimeoutSeconds?: number;
		maxRows?: number;
		skipCache?: boolean;
		parameterBindings?: CardParameterBinding[];
	};
	sqlConfig?: {
		// Prefer analytics database id; keep connectionId for backward compatibility.
		databaseId?: number;
		connectionId?: string;
		query: string;
		queryTimeoutSeconds?: number;
		maxRows?: number;
		skipCache?: boolean;
		parameterBindings?: CardParameterBinding[];
	};
	datasetConfig?: {
		queryBody?: Record<string, unknown>;
	};
	metricConfig?: {
		metricId?: number;
		metricVersion?: string;
		cardId?: number;
		parameterBindings?: CardParameterBinding[];
	};
	cardConfig?: {
		cardId: number;
		refreshInterval?: number; // Card 专属刷新间隔(秒)
		metricId?: number; // 语义指标绑定
		metricVersion?: string; // 指标版本/口径版本
		parameterBindings?: CardParameterBinding[]; // 参数绑定（变量/静态值）
	};
	/** Safe declarative data transform pipeline applied before mapping data into the component (Sprint113 S9/T03). */
	dataTransform?: DataTransformConfig;
}

export interface CardData {
	databaseId?: number;
	queryContext?: Record<string, unknown>;
	rows: unknown[][];
	cols: Array<{ name: string; display_name: string; base_type: string }>;
}

export interface CarouselConfig {
	enabled: boolean;
	intervalSeconds: number; // default 30
	transition: "fade" | "slide-left" | "slide-up" | "none";
	transitionDuration: number; // ms, default 800
	loop: boolean; // default true
	autoPlay?: boolean; // default false — manual mode, user must click play
}

export interface ScreenPage {
	id: string;
	name: string;
	components: ScreenComponent[];
	backgroundColor?: string;
	backgroundImage?: string;
}

export type ScreenScaleMode = "fit" | "fill" | "stretch";

export interface ScreenConfig {
	schemaVersion?: number;
	/** Versioned extensions, including canvas layout and guides. */
	v2Spec?: Record<string, unknown>;
	id: string;
	name: string;
	description?: string;
	updatedAt?: string;
	width: number;
	height: number;
	backgroundColor: string;
	backgroundImage?: string;
	fontFamily?: string;
	theme?: ScreenTheme;
	customTheme?: ScreenCustomTheme;
	/** Runtime viewport scaling mode (default 'fit' proportional scaling). */
	scaleMode?: ScreenScaleMode;
	components: ScreenComponent[];
	globalVariables?: ScreenGlobalVariable[];
	/** Multi-page support. When empty/undefined, uses top-level components (single-page mode). */
	pages?: ScreenPage[];
	carouselConfig?: CarouselConfig;
	/** Sprint-24 F3：从 intake / 模板透传到 buildScreenPayload */
	classification?: "PUBLIC" | "INTERNAL" | "SECRET" | "CONFIDENTIAL";
	/** Governance subject-domain id from 主题域管理. Empty means 未归类. */
	domainId?: string;
}

export interface ScreenState {
	config: ScreenConfig;
	baselineConfig: ScreenConfig;
	selectedIds: string[];
	zoom: number;
	showGrid: boolean;
	history: ScreenConfig[];
	historyIndex: number;
}

export type ScreenAction =
	| { type: "SET_CONFIG"; payload: ScreenConfig }
	| { type: "LOAD_CONFIG"; payload: ScreenConfig } // Load without adding to history
	| { type: "MARK_BASELINE"; payload: ScreenConfig }
	| { type: "MERGE_CONFIG"; payload: Partial<ScreenConfig> }
	| { type: "ADD_COMPONENT"; payload: ScreenComponent }
	| {
			type: "UPDATE_COMPONENT";
			payload: {
				id: string;
				updates: Partial<ScreenComponent> | ((prev: ScreenComponent) => Partial<ScreenComponent>);
			};
	  }
	| { type: "DELETE_COMPONENTS"; payload: string[] }
	| { type: "DUPLICATE_COMPONENTS"; payload: { sourceIds: string[] } }
	| { type: "COPY_COMPONENTS"; payload: string[] } // Copy to clipboard
	| { type: "PASTE_COMPONENTS"; payload: { components: ScreenComponent[]; offsetX?: number; offsetY?: number } }
	| { type: "SELECT_COMPONENTS"; payload: string[] }
	| { type: "REFRESH_SCREEN_BLOCK"; payload: { block: import("./screenBlocks").ScreenBlock; instanceId: string; mode?: import("./screenBlocks").ScreenBlockRefreshMode } }
	| { type: "INSERT_SCREEN_BLOCK"; payload: { block: import("./screenBlocks").ScreenBlock; x: number; y: number } }
	| { type: "MOVE_COMPONENT"; payload: { id: string; x: number; y: number } }
	| { type: "MOVE_COMPONENTS"; payload: Array<{ id: string; x: number; y: number }> }
	| {
			type: "TRANSFORM_COMPONENTS";
			payload: Array<{ id: string; x: number; y: number; width: number; height: number }>;
	  }
	| { type: "RESIZE_COMPONENT"; payload: { id: string; width: number; height: number } }
	| { type: "REORDER_LAYER"; payload: { id: string; direction: "up" | "down" | "top" | "bottom" } }
	| { type: "SNAPSHOT" }
	| { type: "SET_ZOOM"; payload: number }
	| { type: "TOGGLE_GRID" }
	| { type: "UNDO" }
	| { type: "REDO" };

// Component category for the component library panel
export interface ComponentCategory {
	name: string;
	icon: string;
	items: ComponentItem[];
}

export interface ComponentItem {
	type: ComponentType;
	name: string;
	icon: string;
	defaultWidth: number;
	defaultHeight: number;
	defaultConfig: Record<string, unknown>;
}

export interface MajorProjectKPI {
	completionRate?: number; // 0-100
	milestoneRate?: number; // 0-1, undefined when no milestones exist
	highRiskCount?: number;
	delayDays?: number;
}

export interface MajorProjectRisk {
	level: "high" | "warn" | "normal";
	label: string;
	taskRef?: string; // matches a task name in subprojects[*].tasks[*]
}

export interface SubProject {
	name: string;
	tasks: ProjectGanttTask[];
}

export interface MajorProject {
	name: string; // = project_no from biz_dwd_project_node_v2
	responsibleDept?: string; // = first non-empty dept
	manager?: string; // = first non-empty project_manager
	instituteLeader?: string;
	startDate?: string; // = MIN(plan_date), YYYY-MM-DD
	plannedDeliveryDate?: string; // = MAX(plan_date), YYYY-MM-DD
	stage?: string; // derived: 进行中/已完成/存在延期
	kpi?: MajorProjectKPI;
	risks?: MajorProjectRisk[];
	subprojects: SubProject[];
	/** Sprint108 F3-T04: the first query row of the project, kept only when ganttDetailFields is set. */
	raw?: Record<string, unknown>;
}
