import { normalizeScreenActionType } from "./renderers/shared/actionUtils";
import type { ScreenActionType, ScreenConfig } from "./types";

export type LinkageLocation = { componentId: string; pageIndex?: number; tab: "data" | "interaction" | "advanced" };
type LinkageNode = { id: string; label: string; kind: "component" | "variable" | "action" };
type Linkage = { from: LinkageNode; to: LinkageNode; label: string; location: LinkageLocation };

const ACTION_LABELS: Record<ScreenActionType, string> = {
	"set-variable": "写入变量", "drill-down": "下钻", "drill-up": "返回上卷", "drill-view": "切换视图",
	"jump-url": "跳转", "open-panel": "打开详情", "emit-intent": "触发意图",
	highlight: "高亮联动", select: "选中联动", "toggle-visibility": "显隐控制",
	"switch-page": "切换页面", "trigger-refresh": "触发刷新", "open-url": "打开链接",
};

export function buildScreenLinkages(config: ScreenConfig): Linkage[] {
	const locations = config.pages?.length
		? config.pages.flatMap((page, pageIndex) => page.components.map(component => ({ component, pageIndex, label: page.name })))
		: config.components.map(component => ({ component, pageIndex: undefined, label: "" }));
	const variables = new Map(config.globalVariables?.map(variable => [variable.key, variable.label]));
	const links: Linkage[] = [];
	for (const { component, pageIndex, label } of locations) {
		const node: LinkageNode = { id: `component:${pageIndex ?? "root"}:${component.id}`, kind: "component",
			label: label ? `${label} / ${component.name}` : component.name || component.id };
		const variable = (raw: unknown): LinkageNode | undefined => {
			const key = typeof raw === "string" ? raw.trim() : "";
			return key ? { id: `variable:${key}`, kind: "variable", label: variables.get(key) || key } : undefined;
		};
		const add = (from: LinkageNode, to: LinkageNode, relation: string, tab: LinkageLocation["tab"]) => {
			links.push({ from, to, label: relation, location: { componentId: component.id, pageIndex, tab } });
		};
		const write = (key: unknown, relation: string, tab: LinkageLocation["tab"] = "interaction") => {
			const target = variable(key);
			if (target) add(node, target, relation, tab);
		};
		const read = (key: unknown, relation: string, tab: LinkageLocation["tab"]) => {
			const source = variable(key);
			if (source) add(source, node, relation, tab);
		};
		if (component.type === "filter-select" || component.type === "filter-input") write(component.config.variableKey, "筛选器赋值", "data");
		if (component.type === "filter-date-range") {
			write(component.config.startKey, "日期范围开始", "data");
			write(component.config.endKey, "日期范围结束", "data");
		}
		if (component.interaction?.enabled) {
			for (const mapping of component.interaction.mappings ?? []) if (mapping?.sourcePath) write(mapping.variableKey, "点击赋值");
			if (component.interaction.jumpEnabled && component.interaction.jumpUrlTemplate) {
				add(node, { id: `${node.id}:legacy-jump`, kind: "action", label: "带参数跳转" }, "点击跳转", "interaction");
			}
		}
		for (const [index, action] of (component.actions ?? []).entries()) {
			const type = normalizeScreenActionType(action?.type);
			if (!type) continue;
			const relation = ACTION_LABELS[type];
			const destination = type === "drill-view" ? action.drillViewLabel || action.drillViewId : undefined;
			const target: LinkageNode = { id: `${node.id}:action:${index}`, kind: "action", label: destination || action.label || relation };
			if (type !== "set-variable" || !action.mappings?.length) add(node, target, relation, "interaction");
			for (const mapping of action.mappings ?? []) if (mapping?.sourcePath) {
				if (type !== "drill-view") write(mapping.variableKey, relation);
			}
		}
		const ds = component.dataSource;
		const sourceType = String(ds?.sourceType ?? ds?.type ?? "").toLowerCase();
		const bindings = sourceType === "card" ? ds?.cardConfig?.parameterBindings
			: sourceType === "metric" ? ds?.metricConfig?.parameterBindings
				: sourceType === "sql" || sourceType === "database" ? ds?.sqlConfig?.parameterBindings ?? ds?.databaseConfig?.parameterBindings : undefined;
		for (const binding of bindings ?? []) read(binding?.variableKey, `查询参数${binding?.name ? ` · ${binding.name}` : ""}`, "data");
		if (component.config.visibilityRuleEnabled === true) read(component.config.visibilityVariableKey, "控制显隐", "advanced");
	}
	return links;
}
