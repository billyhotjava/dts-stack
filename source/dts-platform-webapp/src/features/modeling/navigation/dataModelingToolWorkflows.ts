export type DataModelingToolWorkflowGroup = "import" | "governance" | "evidence";

export type DataModelingToolWorkflowKey =
	| "dbt-zip-import"
	| "standard-package-import"
	| "standard-code-governance"
	| "lineage-import"
	| "model-release-gates"
	| "audit-evidence";

export interface DataModelingToolWorkflow {
	key: DataModelingToolWorkflowKey;
	title: string;
	description: string;
	group: DataModelingToolWorkflowGroup;
	path: string;
	owner: string;
	resultOwner: "目标流程";
}

const WORKFLOWS: readonly DataModelingToolWorkflow[] = [
	{
		key: "dbt-zip-import",
		title: "dbt ZIP 建模",
		description: "",
		group: "import",
		path: "/data-modeling/dimensions/reverse",
		owner: "统一模型创作",
		resultOwner: "目标流程",
	},
	{
		key: "standard-package-import",
		title: "数据标准包导入",
		description: "",
		group: "import",
		path: "/data-modeling/standards/fields",
		owner: "数据标准",
		resultOwner: "目标流程",
	},
	{
		key: "lineage-import",
		title: "血缘记录导入",
		description: "",
		group: "import",
		path: "/catalog/lineage/import",
		owner: "Catalog 血缘",
		resultOwner: "目标流程",
	},
	{
		key: "standard-code-governance",
		title: "标准代码维护",
		description: "",
		group: "governance",
		path: "/data-modeling/standards/codes",
		owner: "数据标准",
		resultOwner: "目标流程",
	},
	{
		key: "model-release-gates",
		title: "模型检查与交付",
		description: "",
		group: "governance",
		path: "/data-modeling/dimensions/workbench",
		owner: "模型发布",
		resultOwner: "目标流程",
	},
	{
		key: "audit-evidence",
		title: "平台审计记录",
		description: "",
		group: "evidence",
		path: "/ops/audit-evidence",
		owner: "平台审计",
		resultOwner: "目标流程",
	},
];

export const getDataModelingToolWorkflows = (group?: DataModelingToolWorkflowGroup) =>
	group ? WORKFLOWS.filter((workflow) => workflow.group === group) : [...WORKFLOWS];
