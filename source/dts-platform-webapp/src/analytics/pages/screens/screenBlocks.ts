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
	const overrides = (key: string, fallback: unknown) => {
		const value = snapshot?.[key];
		return typeof value === "string" ? JSON.parse(value) : fallback;
	};
	const rows: unknown = overrides("componentsJson", detail.components);
	const variables = overrides("variablesJson", detail.globalVariables);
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

export function refreshScreenBlock(target: ScreenConfig, instanceId: string, block: ScreenBlock, newId: (prefix?: string) => string) {
	const previous = target.components.filter(c => blockInstance(c)?.instanceId === instanceId);
	if (!block.source || !previous.length || !block.components.length) return;
	if (previous.some(c => c.locked || blockInstance(c)?.id !== block.source?.id)) return;
	const origin = componentBounds(previous);
	const nextBounds = componentBounds(block.components);
	const sx = origin.width / nextBounds.width;
	const sy = origin.height / nextBounds.height;
	const inserted = insertScreenBlock(target, block, origin.x + nextBounds.width / 2, origin.y + nextBounds.height / 2, newId);
	const previousIds = new Set(previous.map(c => c.id));
	const byMember = new Map(previous.map(c => [blockInstance(c)?.memberId, c]));
	const ids = new Map(inserted.inserted.map(c => [c.id, byMember.get(blockInstance(c)?.memberId)?.id ?? c.id]));
	const firstLayer = Math.min(...previous.map(c => c.zIndex));
	const next = inserted.inserted.map((c, index) => {
		const ref = blockInstance(c)!;
		const originalMember = block.components.find(member => member.id === ref.memberId)!;
		return {
			...c, id: ids.get(c.id)!, parentContainerId: c.parentContainerId ? ids.get(c.parentContainerId) : byMember.get(ref.memberId)?.parentContainerId,
			x: origin.x + (originalMember.x - nextBounds.x) * sx,
			y: origin.y + (originalMember.y - nextBounds.y) * sy,
			width: originalMember.width * sx, height: originalMember.height * sy,
			zIndex: firstLayer + index / inserted.inserted.length,
			config: { ...c.config, _screenBlock: { ...ref, instanceId } },
		};
	});
	return {
		config: { ...inserted.config, components: target.components.filter(c => !previousIds.has(c.id)).concat(next) },
		inserted: next,
	};
}
