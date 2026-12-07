import type { DataModelingRoute, DataModelingWorkspace } from "./types";

const ROUTES: Record<string, Omit<DataModelingRoute, "workspace" | "view">> = {
	"home/workspace": {
		title: "建模概览",
		description: "",
	},
	"planning/business-categories": {
		title: "数据域",
		description: "",
	},
	"planning/layers": {
		title: "数仓分层",
		description: "",
	},
	"planning/domains": {
		title: "数据域",
		description: "",
	},
	"planning/processes": {
		title: "业务过程",
		description: "",
	},
	"planning/marts": {
		title: "数据集市",
		description: "",
	},
	"planning/subjects": {
		title: "主题域",
		description: "",
	},
	"planning/spaces": {
		title: "建模空间",
		description: "",
	},
	"standards/fields": {
		title: "字段标准",
		description: "",
	},
	"standards/codes": {
		title: "标准代码",
		description: "",
	},
	"standards/roots": {
		title: "词根",
		description: "",
	},
	"standards/dictionary": {
		title: "命名词典",
		description: "",
	},
	"standards/mappings": {
		title: "标准映射",
		description: "",
	},
	"standards/documents": {
		title: "标准文件",
		description: "",
	},
	"dimensions/workbench": {
		title: "模型工作台",
		description: "",
	},
	"dimensions/reverse": {
		title: "逆向建模",
		description: "",
	},
	"metrics/composite": {
		title: "复合指标",
		description: "",
	},
	"metrics/derived": {
		title: "派生指标",
		description: "",
	},
	"metrics/atomic": {
		title: "原子指标",
		description: "",
	},
	"metrics/modifiers": {
		title: "修饰词",
		description: "",
	},
	"metrics/periods": {
		title: "时间周期",
		description: "",
	},
	"tools/toolbox": {
		title: "工具箱",
		description: "",
	},
	"tools/imports": {
		title: "导入记录",
		description: "",
	},
	"tools/exports": {
		title: "导出记录",
		description: "",
	},
	"graphs/models": {
		title: "模型关系",
		description: "",
	},
	"graphs/standards": {
		title: "标准关系",
		description: "",
	},
	"graphs/metrics": {
		title: "指标血缘",
		description: "",
	},
};

export const DEFAULT_DATA_MODELING_PATH = "/data-modeling/home/workspace";

export const DATA_MODELING_WORKSPACE_DEFAULTS: Record<DataModelingWorkspace, string> = {
	home: "workspace",
	planning: "domains",
	standards: "fields",
	dimensions: "workbench",
	metrics: "atomic",
	tools: "toolbox",
	graphs: "models",
};

const isWorkspace = (value: string): value is DataModelingWorkspace =>
	Object.prototype.hasOwnProperty.call(DATA_MODELING_WORKSPACE_DEFAULTS, value);

export function resolveDataModelingRoute(pathname: string): DataModelingRoute {
	const segments = pathname
		.replace(/^\/+|\/+$/g, "")
		.split("/")
		.filter(Boolean);
	const workspaceCandidate = segments[1] || "home";
	const workspace: DataModelingWorkspace = isWorkspace(workspaceCandidate) ? workspaceCandidate : "home";
	const requestedView = segments[2] || DATA_MODELING_WORKSPACE_DEFAULTS[workspace];
	const requestedKey = `${workspace}/${requestedView}`;
	const fallbackView = DATA_MODELING_WORKSPACE_DEFAULTS[workspace];
	const fallbackKey = `${workspace}/${fallbackView}`;
	const resolved = ROUTES[requestedKey] || ROUTES[fallbackKey] || ROUTES["home/workspace"];

	return {
		workspace,
		view: ROUTES[requestedKey] ? requestedView : fallbackView,
		...resolved,
	};
}

export const dataModelingPath = (workspace: DataModelingWorkspace, view?: string) =>
	`/data-modeling/${workspace}/${view || DATA_MODELING_WORKSPACE_DEFAULTS[workspace]}`;
