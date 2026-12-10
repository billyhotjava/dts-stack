import { GANTT_FIELD_LABELS, type GanttFieldKey } from "../project-cockpit/utils/ganttFields";
import { COMPONENT_CONFIG_SCHEMAS } from "./configSchema/schemas";
import type { MergeCategory, MergeItem } from "./screenConfigMerge";
import type { ComponentType } from "./types";

/** Display names for the import merge drawer (sprint108 F1-T03). */
export const CATEGORY_LABELS: Record<MergeCategory, string> = {
	layout: "位置大小",
	look: "外观文字",
	data: "数据",
	interaction: "交互",
	other: "其他",
};

const COMPONENT_KEYS: Record<string, string> = {
	x: "横向位置",
	y: "纵向位置",
	width: "宽度",
	height: "高度",
	zIndex: "图层",
	rotation: "旋转",
	locked: "锁定",
	visible: "显示",
	groupId: "分组",
	parentContainerId: "所属容器",
	name: "名称",
	type: "类型",
	actions: "点击动作",
	interaction: "联动",
	drillDown: "下钻",
	"dataSource.type": "数据源类型",
	"dataSource.sqlConfig.query": "SQL",
	"dataSource.sqlConfig.databaseId": "查询数据库",
	"dataSource.sqlConfig.skipCache": "跳过查询缓存",
	"dataSource.sqlConfig.parameterBindings": "SQL 参数",
};
const CANVAS_KEYS: Record<string, string> = {
	name: "大屏名称",
	description: "说明",
	width: "画布宽度",
	height: "画布高度",
	backgroundColor: "背景色",
	backgroundImage: "背景图",
	fontFamily: "字体",
	theme: "主题",
	customTheme: "自定义主题",
	carouselConfig: "轮播",
	v2Spec: "画布布局与参考线",
	domainId: "所属域",
};
const VARIABLE_KEYS: Record<string, string> = {
	label: "显示名",
	description: "说明",
	type: "类型",
	defaultValue: "默认值",
	dependsOn: "上级变量",
};
const PAGE_KEYS: Record<string, string> = {
	name: "页面名称",
	backgroundColor: "背景色",
	backgroundImage: "背景图",
	components: "页面组件",
};
const WHOLE: Record<MergeItem["scope"], string> = {
	canvas: "画布",
	component: "整个组件",
	variable: "整个变量",
	page: "整个页面",
};

function configLabel(type: string | undefined, key: string): string | undefined {
	const schema = type ? COMPONENT_CONFIG_SCHEMAS[type as ComponentType] : undefined;
	return schema?.fields.find((field) => field.key === key)?.label;
}

/** "类别·中文名"; falls back to the path when no label is known. */
export function mergeItemLabel(item: MergeItem, componentType?: string): string {
	if (!item.path) return WHOLE[item.scope];
	let name: string | undefined;
	if (item.scope === "canvas") name = CANVAS_KEYS[item.path];
	else if (item.scope === "variable") name = VARIABLE_KEYS[item.path];
	else if (item.scope === "page") name = PAGE_KEYS[item.path];
	else if (item.path.startsWith("config.ganttFields.")) {
		const field = item.path.slice("config.ganttFields.".length) as GanttFieldKey;
		name = `字段对应·${GANTT_FIELD_LABELS[field] ?? field}`;
	} else if (item.path.startsWith("config.")) name = configLabel(componentType, item.path.slice("config.".length));
	else name = COMPONENT_KEYS[item.path] ?? COMPONENT_KEYS[item.path.split(".")[0]];
	return `${CATEGORY_LABELS[item.category]}·${name ?? item.path}`;
}
