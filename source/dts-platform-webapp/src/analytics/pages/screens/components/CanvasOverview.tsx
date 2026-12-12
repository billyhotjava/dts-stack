import { useState, type ReactNode } from "react";
import { componentBounds } from "../screenBlocks";
import type { ScreenComponent } from "../types";

export interface CanvasViewport { width: number; height: number; left: number; top: number }

export function CanvasOverview({ components, selectedIds, width, height, scale, viewport, pan, pageTabs, children }: {
	components: ScreenComponent[]; selectedIds: string[]; width: number; height: number; scale: number;
	pageTabs?: ReactNode; children?: ReactNode; viewport: CanvasViewport; pan: (x: number, y: number) => void;
}) {
	const [open, setOpen] = useState(false);
	const selected = new Set(selectedIds);
	const bounds = componentBounds(components.filter(c => selected.has(c.id)));
	const vw = Math.min(width, viewport.width / scale), vh = Math.min(height, viewport.height / scale);
	const left = viewport.left / scale, top = viewport.top / scale;
	function centerAt(e: React.PointerEvent<SVGSVGElement>) {
		const rect = e.currentTarget.getBoundingClientRect();
		pan((e.clientX - rect.left) / rect.width * width * scale - viewport.width / 2,
			(e.clientY - rect.top) / rect.height * height * scale - viewport.height / 2);
	}
	const status = selectedIds.length
		? `已选 ${selectedIds.length} 项　X ${bounds.x}　Y ${bounds.y}　宽 ${bounds.width}　高 ${bounds.height}`
		: `画布 ${width} × ${height}`;
	return <div className="designer-position-bar">
		<div className="designer-position-bar__controls">
			{pageTabs}
			<span data-testid="canvas-selection-bounds" className="designer-position-bar__status" title={status}>{status}</span>
			<div className="designer-position-bar__actions">
				{children}
				<button type="button" className="component-library-scope-btn" aria-expanded={open} onClick={() => setOpen(!open)}>缩略导航</button>
			</div>
		</div>
		{open && <svg className="designer-overview" viewBox={`0 0 ${width} ${height}`}
			style={{ width: Math.min(160, 110 * width / height), height: Math.min(110, 160 * height / width) }}
			tabIndex={0} role="group" aria-label="缩略导航，点击定位或用方向键平移画布"
			onPointerDown={e => { e.currentTarget.setPointerCapture(e.pointerId); centerAt(e); }}
			onPointerMove={e => { if (e.currentTarget.hasPointerCapture(e.pointerId)) centerAt(e); }}
			onKeyDown={e => {
				const steps: Record<string, [number, number]> = { ArrowRight: [1, 0], ArrowLeft: [-1, 0], ArrowDown: [0, 1], ArrowUp: [0, -1] };
				const step = steps[e.key];
				if (step) { e.preventDefault(); e.stopPropagation(); pan(viewport.left + step[0] * viewport.width / 4, viewport.top + step[1] * viewport.height / 4); }
			}}>
			{components.filter(c => c.visible).map(c => <rect key={c.id} x={c.x} y={c.y} width={c.width} height={c.height}
				fill={selected.has(c.id) ? "#49adf7" : "#8295ae"} fillOpacity={selected.has(c.id) ? 0.9 : 0.45} />)}
			<rect x={left} y={top} width={vw} height={vh} fill="none" stroke="#eff9ff" strokeWidth={2} vectorEffect="non-scaling-stroke" />
		</svg>}
	</div>;
}
