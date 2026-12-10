import { buildComponentMap, isComponentEffectivelyVisible } from "./componentHierarchy";
import { isVisibleForDevice, type DeviceMode } from "./deviceMode";
import { blockInstance, componentBounds } from "./screenBlocks";
import type { ScreenComponent, ScreenConfig } from "./types";

export const MAX_CANVAS_GUIDES = 100;
export const PREVIEW_DEVICE_WIDTHS: Record<DeviceMode, number> = { pc: 1366, tablet: 1024, mobile: 390 };
const DEFAULT_GRID = { pc: 12, tablet: 6, mobile: 1, gap: 16 };

export type CanvasGuide = { id: string; axis: "x" | "y"; position: number };
export type ScreenGrid = Record<DeviceMode | "gap", number>;
export type ScreenCanvasLayout = { canvasMode: "fixed" | "responsive"; guides: CanvasGuide[]; grid: ScreenGrid };
type LayoutScreen = Pick<ScreenConfig, "width" | "height" | "v2Spec">;
type GridItem = Partial<Record<DeviceMode | "order", number>> & { background?: boolean };

function readObject(value: unknown): Record<string, unknown> {
	return value && typeof value === "object" && !Array.isArray(value) ? value as Record<string, unknown> : {};
}

function boundedInteger(value: unknown, min: number, max: number, fallback: number) {
	return typeof value === "number" && Number.isInteger(value) && value >= min && value <= max ? value : fallback;
}

export function readScreenCanvasLayout(screen: LayoutScreen): ScreenCanvasLayout {
	const layout = readObject(screen.v2Spec?.layout);
	const grid = readObject(layout.grid);
	const guides: CanvasGuide[] = [];
	const seen = new Set<string>();
	if (Array.isArray(layout.guides)) {
		for (const raw of layout.guides) {
			if (guides.length === MAX_CANVAS_GUIDES) break;
			const { id, axis, position } = readObject(raw);
			if (typeof id !== "string" || !id || id.length > 80 || (axis !== "x" && axis !== "y")) continue;
			const limit = axis === "x" ? screen.width : screen.height;
			if (typeof position !== "number" || !Number.isInteger(position) || position < 0 || position > limit) continue;
			if (seen.has(id) || seen.has(`${axis}:${position}`)) continue;
			seen.add(id);
			seen.add(`${axis}:${position}`);
			guides.push({ id, axis, position });
		}
	}
	return {
		canvasMode: layout.canvasMode === "responsive" ? "responsive" : "fixed",
		guides,
		grid: {
			pc: boundedInteger(grid.pc, 1, 24, DEFAULT_GRID.pc),
			tablet: boundedInteger(grid.tablet, 1, 24, DEFAULT_GRID.tablet),
			mobile: boundedInteger(grid.mobile, 1, 24, DEFAULT_GRID.mobile),
			gap: boundedInteger(grid.gap, 0, 80, DEFAULT_GRID.gap),
		},
	};
}

export function withScreenCanvasLayout(screen: LayoutScreen, changes: Partial<ScreenCanvasLayout>): Record<string, unknown> {
	return { ...screen.v2Spec, layout: { ...readObject(screen.v2Spec?.layout), ...changes } };
}

export function readResponsiveGridItem(component: ScreenComponent): GridItem {
	const raw = readObject(component.config.responsiveGrid);
	const result: GridItem = {};
	for (const mode of ["pc", "tablet", "mobile"] as const) {
		const spans = boundedInteger(raw[mode], 1, 24, 0);
		if (spans) result[mode] = spans;
	}
	const order = boundedInteger(raw.order, 1, 10000, 0);
	if (order) result.order = order;
	if (raw.background === true) result.background = true;
	return result;
}

function layoutUnitId(component: ScreenComponent, byId: Map<string, ScreenComponent>) {
	let root = component;
	const visited = new Set([root.id]);
	while (root.parentContainerId) {
		const parent = byId.get(root.parentContainerId);
		if (!parent || visited.has(parent.id)) break;
		visited.add(parent.id);
		root = parent;
	}
	const block = blockInstance(root);
	if (block) return `block:${block.instanceId}`;
	return root.groupId ? `group:${root.groupId}` : `component:${root.id}`;
}

function layoutUnits(components: ScreenComponent[]) {
	const byId = buildComponentMap(components);
	const units = new Map<string, ScreenComponent[]>();
	for (const component of components) {
		const id = layoutUnitId(component, byId);
		const unit = units.get(id);
		if (unit) unit.push(component);
		else units.set(id, [component]);
	}
	return [...units.values()];
}

export function projectResponsiveCanvas(screen: LayoutScreen, components: ScreenComponent[], mode: DeviceMode, viewportWidth: number) {
	const layout = readScreenCanvasLayout(screen);
	if (layout.canvasMode !== "responsive") return undefined;
	const width = Math.max(1, Math.floor(viewportWidth));
	const columns = Math.min(width, layout.grid[mode]);
	const gap = Math.max(0, Math.min(layout.grid.gap, Math.floor((width - columns) / (columns + 1))));
	const columnWidth = (width - (columns + 1) * gap) / columns;
	const projected = new Map<string, ScreenComponent>();
	const backgrounds: ScreenComponent[] = [];
	const units = layoutUnits(components).map(items => {
		const options = items.map(readResponsiveGridItem).find(item => Object.keys(item).length) ?? {};
		return { items, options, bounds: componentBounds(items) };
	}).sort((a, b) => (a.options.order ?? Infinity) - (b.options.order ?? Infinity)
		|| a.bounds.y - b.bounds.y || a.bounds.x - b.bounds.x);
	let rowTop = gap;
	let rowHeight = 0;
	let usedColumns = 0;
	for (const { items, options, bounds } of units) {
		if (options.background && items.length === 1) {
			backgrounds.push(items[0]);
			continue;
		}
		const authoredWidth = Math.max(1, bounds.width);
		const defaultSpan = mode === "mobile" ? columns : Math.max(
			Math.ceil(columns / (mode === "tablet" ? 2 : 3)),
			Math.round(authoredWidth / Math.max(1, screen.width) * columns),
		);
		const span = Math.min(options[mode] ?? defaultSpan, columns);
		if (usedColumns + span > columns) {
			rowTop += rowHeight + gap;
			rowHeight = 0;
			usedColumns = 0;
		}
		const left = gap + usedColumns * (columnWidth + gap);
		const tileWidth = span * columnWidth + (span - 1) * gap;
		const scaleX = tileWidth / authoredWidth;
		const scaleY = Math.min(1.35, Math.max(0.64, scaleX));
		rowHeight = Math.max(rowHeight, Math.round(bounds.height * scaleY));
		usedColumns += span;
		for (const item of items) {
			projected.set(item.id, {
				...item,
				x: Math.round(left + (item.x - bounds.x) * scaleX),
				y: Math.round(rowTop + (item.y - bounds.y) * scaleY),
				width: Math.max(1, Math.round(item.width * scaleX)),
				height: Math.max(1, Math.round(item.height * scaleY)),
			});
		}
	}
	const height = Math.max(1, rowTop + rowHeight + gap);
	if (backgrounds.length) {
		const floor = [...projected.values()].reduce((min, item) => Math.min(min, item.zIndex), Infinity);
		const increase = Math.max(0, backgrounds.length - floor);
		if (increase) for (const item of projected.values()) item.zIndex += increase;
	}
	backgrounds.forEach((item, index) => projected.set(item.id, {
		...item, x: 0, y: 0, width, height, zIndex: index,
	}));
	return { width, height, components: components.map(item => projected.get(item.id) ?? item) };
}

export function screenForDeviceRender(screen: ScreenConfig, device: DeviceMode, items = screen.components): ScreenConfig {
	if (readScreenCanvasLayout(screen).canvasMode !== "responsive") return screen;
	const byId = buildComponentMap(items);
	const components = items.filter(item => isVisibleForDevice(item, device) && isComponentEffectivelyVisible(item, byId));
	const projection = projectResponsiveCanvas(screen, components, device, device === "pc" ? screen.width : PREVIEW_DEVICE_WIDTHS[device]);
	return projection ? { ...screen, ...projection } : screen;
}
