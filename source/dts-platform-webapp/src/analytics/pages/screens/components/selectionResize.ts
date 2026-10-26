import type { ScreenComponent } from "../types";
export type SelectionResizeDirection = "nw" | "n" | "ne" | "e" | "se" | "s" | "sw" | "w";
type Rect = Pick<ScreenComponent, "id" | "x" | "y" | "width" | "height">;

/** Resize design-space rectangles around the opposite selection edge; preserve gaps and container membership. */
export function resizeSelection(
	components: ScreenComponent[],
	ids: string[],
	direction: SelectionResizeDirection,
	dx: number,
	dy: number,
	canvasWidth: number,
	canvasHeight: number,
): Rect[] {
	const selected = new Set(ids);
	const items = components.filter((item) => selected.has(item.id));
	if (!items.length || items.some((item) => item.locked)) return [];
	const axis = (
		position: "x" | "y",
		size: "width" | "height",
		delta: number,
		extent: number,
		positive: string,
		negative: string,
	) => {
		const low = Math.min(...items.map((item) => item[position]));
		const high = Math.max(...items.map((item) => item[position] + item[size]));
		const movingLow = direction.includes(negative);
		if (!movingLow && !direction.includes(positive)) return (value: number) => value;
		const anchor = movingLow ? high : low;
		let minScale = Math.max(...items.map((item) => Math.min(20, item[size]) / item[size]));
		let maxScale = Infinity;
		const constrain = (slope: number, bound: number, atLeast: boolean) => {
			if (slope === 0) return;
			const scale = (bound - anchor) / slope;
			if (slope > 0 === atLeast) minScale = Math.max(minScale, scale);
			else maxScale = Math.min(maxScale, scale);
		};
		for (const item of items) {
			const parent = components.find(
				(candidate) => candidate.id === item.parentContainerId && !selected.has(candidate.id),
			);
			const min = parent ? Math.max(0, parent[position]) : 0;
			const max = parent ? Math.min(extent, parent[position] + parent[size]) : extent;
			constrain(item[position] - anchor, min, true);
			constrain(item[position] + item[size] - anchor, max, false);
		}
		const desired = 1 + (movingLow ? -delta : delta) / Math.max(1, high - low);
		const scale = minScale <= maxScale ? Math.max(minScale, Math.min(maxScale, desired)) : 1;
		return (value: number) => Math.round(anchor + (value - anchor) * scale);
	};
	const x = axis("x", "width", dx, canvasWidth, "e", "w");
	const y = axis("y", "height", dy, canvasHeight, "s", "n");
	return items.map((item) => ({
		id: item.id,
		x: x(item.x),
		y: y(item.y),
		width: x(item.x + item.width) - x(item.x),
		height: y(item.y + item.height) - y(item.y),
	}));
}
