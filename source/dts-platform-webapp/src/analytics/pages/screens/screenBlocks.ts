import { normalizeComponent, normalizeGlobalVariables } from "./screenSpec";
import type { ScreenTemplateItem, ScreenTemplateVersionItem } from "../../api/analyticsApi";
import { collectContainerSubtreeIds } from "./componentHierarchy";
import { buildScreenClipboard } from "./screenClipboard";
import type { ScreenComponent, ScreenConfig, ScreenGlobalVariable } from "./types";

export const BLOCK_CATEGORY = "designer-block";
export const MATERIAL_CATEGORY = "designer-material";
export const BLOCK_DRAG_TYPE = "SCREEN_BLOCK";

export interface ScreenBlock {
	components: ScreenComponent[];
	variables: ScreenGlobalVariable[];
	source?: { id: string; version: number };
}

export type ScreenBlockRefreshMode = "preserve" | "replace";
type BlockMemberChange = "added" | "update" | "removed" | "type-changed";

const blockDataKeys = new Set([
	"data", "header", "headers", "rows", "rowData", "staticData", "staticEditMode", "columns", "categories",
	"value", "values", "valueSourceMode", "series", "tasks", "links", "edges", "nodes", "items", "options",
	"geoJson", "geoJsonUrl", "svgMap", "src", "html", "markdown", "_fieldMapping", "_useFieldMapping",
	"_sourceColumns", "_cardFieldBindings", "ganttFields", "ganttDetailFields", "exports", "bindings",
	"defaultValue", "selectedValue", "variableKey", "variableName",
]);
const textTypes = new Set(["title", "markdown-text", "richtext", "marquee"]);

function isBlockDataKey(key: string, type: ScreenComponent["type"]) {
	return blockDataKeys.has(key) || (key === "text" && textTypes.has(type)) || /(?:Field|Fields|Binding|Bindings|VariableKey)$/.test(key);
}

function blockDataProtection(component: ScreenComponent) {
	return Boolean(component.dataSource || component.drillDown || component.actions?.length || component.interaction ||
		Object.keys(component.config).some(key => isBlockDataKey(key, component.type)) ||
		(component.config.annualGantt as { fields?: unknown } | undefined)?.fields);
}

function canReuseBlockMember(previous: ScreenComponent, next: ScreenComponent) {
	return previous.type === next.type && (previous.type !== "gantt-chart" || previous.config.renderMode === next.config.renderMode);
}

function keepBlockMemberData(next: ScreenComponent, previous: ScreenComponent): ScreenComponent {
	const config = { ...next.config };
	for (const key of new Set([...Object.keys(previous.config), ...Object.keys(config)])) {
		if (!isBlockDataKey(key, previous.type)) continue;
		if (Object.prototype.hasOwnProperty.call(previous.config, key)) config[key] = previous.config[key];
		else delete config[key];
	}
	if (previous.type === "gantt-chart" && (config.annualGantt || previous.config.annualGantt)) {
		const previousAnnual = (previous.config.annualGantt ?? {}) as Record<string, unknown>;
		const presentation = { ...config.annualGantt as Record<string, unknown> };
		for (const key of ["fields", "columns", "tooltipFields", "periodMode", "startMonth", "endMonth", "reportMonth", "startYearMonth", "endYearMonth", "reportYearMonth"]) {
			if (Object.prototype.hasOwnProperty.call(previousAnnual, key)) presentation[key] = previousAnnual[key];
			else delete presentation[key];
		}
		config.annualGantt = presentation;
	}
	return { ...next, config, dataSource: previous.dataSource, drillDown: previous.drillDown, actions: previous.actions, interaction: previous.interaction };
}

export function componentBounds(items: Pick<ScreenComponent, "x" | "y" | "width" | "height">[]) {
	if (!items.length) return { x: 0, y: 0, width: 0, height: 0 };
	const x = Math.min(...items.map(c => c.x));
	const y = Math.min(...items.map(c => c.y));
	return {
		x, y,
		width: Math.max(...items.map(c => c.x + c.width)) - x,
		height: Math.max(...items.map(c => c.y + c.height)) - y,
	};
}

export function buildScreenBlock(config: ScreenConfig, selectedIds: string[]): ScreenBlock {
	const ids = new Set(collectContainerSubtreeIds(config.components, selectedIds));
	const members = config.components.filter(c => ids.has(c.id)).sort((a, b) => a.zIndex - b.zIndex);
	const origin = componentBounds(members);
	const components = members.map(c => ({
		...detachScreenBlock(c), x: c.x - origin.x, y: c.y - origin.y,
		parentContainerId: ids.has(c.parentContainerId ?? "") ? c.parentContainerId : undefined,
	}));
	return { components, variables: buildScreenClipboard(config, components).variables };
}

export function insertScreenBlock(target: ScreenConfig, block: ScreenBlock, x: number, y: number, newId: (prefix?: string) => string) {
	const members: ScreenComponent[] = JSON.parse(JSON.stringify(block.components));
	const bounds = componentBounds(members);
	const left = Math.max(0, Math.min(Math.round(x - bounds.width / 2), target.width - bounds.width));
	const top = Math.max(0, Math.min(Math.round(y - bounds.height / 2), target.height - bounds.height));
	const ids = new Map(members.map(c => [c.id, newId()]));
	const groups = new Map<string, string>();
	const instanceId = block.source ? newId("block") : "";
	const maxZ = Math.max(0, ...target.components.map(c => c.zIndex));
	const inserted = members.sort((a, b) => a.zIndex - b.zIndex).map((c, i) => {
		if (c.groupId && !groups.has(c.groupId)) groups.set(c.groupId, newId("grp"));
		return {
			...c, id: ids.get(c.id)!, x: left + c.x - bounds.x, y: top + c.y - bounds.y,
			zIndex: maxZ + i + 1, groupId: c.groupId && groups.get(c.groupId),
			parentContainerId: c.parentContainerId && ids.get(c.parentContainerId),
			config: block.source ? { ...c.config, _screenBlock: { ...block.source, instanceId, memberId: c.id } } : c.config,
		};
	});
	const existing = new Set(target.globalVariables?.map(v => v.key));
	return {
		inserted,
		config: {
			...target,
			components: [...target.components, ...inserted],
			globalVariables: [...(target.globalVariables ?? []), ...block.variables.filter(v => !existing.has(v.key))],
		},
	};
}

export interface BlockInstance { id: string; version: number; instanceId: string; memberId: string }

export function blockInstance(component?: ScreenComponent): BlockInstance | undefined {
	const value = component?.config._screenBlock as Partial<BlockInstance> | undefined;
	if (typeof value?.id === "string" && typeof value.instanceId === "string" &&
		typeof value.memberId === "string" && Number.isInteger(value.version) && value.version! > 0) {
		return value as BlockInstance;
	}
}

export function detachScreenBlock(component: ScreenComponent): ScreenComponent {
	if (!("_screenBlock" in component.config)) return component;
	const config = { ...component.config };
	delete config._screenBlock;
	return { ...component, config };
}

export function decodeScreenBlock(detail: ScreenTemplateItem, version?: ScreenTemplateVersionItem): ScreenBlock {
	const snapshot = version?.snapshot;
	if (version && typeof snapshot?.componentsJson !== "string") throw new Error("此版本缺少组件配置");
	const rows: unknown = typeof snapshot?.componentsJson === "string" ? JSON.parse(snapshot.componentsJson) : detail.components;
	const variables: unknown = version
		? typeof snapshot?.variablesJson === "string" ? JSON.parse(snapshot.variablesJson) : []
		: detail.globalVariables;
	if (!Array.isArray(rows) || !rows.length) throw new Error("区块没有组件");
	const components = rows.map((row, index) => normalizeComponent(row, index, []));
	if (components.some(c => !c) || new Set(components.map(c => c?.id)).size !== components.length) {
		throw new Error("区块组件配置无效");
	}
	return {
		components: (components as ScreenComponent[]).map(detachScreenBlock),
		variables: normalizeGlobalVariables(variables),
		source: { id: String(detail.id), version: version?.versionNo ?? detail.templateVersion ?? 1 },
	};
}

export function previewScreenBlockRefresh(target: ScreenConfig, instanceId: string, block: ScreenBlock) {
	const previous = target.components.filter(c => blockInstance(c)?.instanceId === instanceId);
	if (!block.source || !previous.length || !block.components.length) return;
	if (previous.some(c => c.locked || blockInstance(c)?.id !== block.source?.id)) return;
	const previousByMember = new Map(previous.map(c => [blockInstance(c)!.memberId, c]));
	const nextByMember = new Map(block.components.map(c => [c.id, c]));
	const members = previous.map<{ memberId: string; name: string; change: BlockMemberChange; keepsData: boolean }>(c => {
		const memberId = blockInstance(c)!.memberId;
		const next = nextByMember.get(memberId);
		return {
			memberId,
			name: c.name,
			change: !next ? "removed" as const : canReuseBlockMember(c, next) ? "update" as const : "type-changed" as const,
			keepsData: blockDataProtection(c),
		};
	}).concat(block.components.filter(c => !previousByMember.has(c.id)).map(c => ({
		memberId: c.id, name: c.name, change: "added" as const, keepsData: false,
	})));
	return {
		previous,
		previousByMember,
		members,
		requiresReplacement: members.some(c => c.change === "type-changed" || (c.change === "removed" && c.keepsData)),
	};
}

export function refreshScreenBlock(target: ScreenConfig, instanceId: string, block: ScreenBlock, newId: (prefix?: string) => string, mode: ScreenBlockRefreshMode = "preserve") {
	const preview = previewScreenBlockRefresh(target, instanceId, block);
	if (!preview || (mode === "preserve" && preview.requiresReplacement)) return;
	const { previous, previousByMember } = preview;
	const origin = componentBounds(previous);
	const nextBounds = componentBounds(block.components);
	const sx = origin.width / nextBounds.width;
	const sy = origin.height / nextBounds.height;
	const inserted = insertScreenBlock(target, block, origin.x + nextBounds.width / 2, origin.y + nextBounds.height / 2, newId);
	const previousIds = new Set(previous.map(c => c.id));
	const reusable = new Map(inserted.inserted.flatMap(c => {
		const original = previousByMember.get(blockInstance(c)!.memberId);
		return original && canReuseBlockMember(original, c) ? [[c.id, original] as const] : [];
	}));
	const ids = new Map(inserted.inserted.map(c => [c.id, reusable.get(c.id)?.id ?? c.id]));
	const firstLayer = Math.min(...previous.map(c => c.zIndex));
	const next = inserted.inserted.map((c, index) => {
		const ref = blockInstance(c)!;
		const originalMember = block.components.find(member => member.id === ref.memberId)!;
		const original = reusable.get(c.id);
		const next = original && mode === "preserve" ? keepBlockMemberData(c, original) : c;
		const outsideParent = original?.parentContainerId;
		return {
			...next, id: ids.get(c.id)!, parentContainerId: c.parentContainerId ? ids.get(c.parentContainerId)
				: outsideParent && !previousIds.has(outsideParent) ? outsideParent : undefined,
			x: origin.x + (originalMember.x - nextBounds.x) * sx,
			y: origin.y + (originalMember.y - nextBounds.y) * sy,
			width: originalMember.width * sx, height: originalMember.height * sy,
			zIndex: firstLayer + index / inserted.inserted.length,
			config: { ...next.config, _screenBlock: { ...ref, instanceId } },
		};
	});
	return {
		config: { ...inserted.config, components: target.components.filter(c => !previousIds.has(c.id)).concat(next) },
		inserted: next,
	};
}
