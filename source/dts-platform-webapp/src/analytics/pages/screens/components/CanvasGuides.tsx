import { useEffect, useRef, useState, type PointerEvent as ReactPointerEvent, type RefObject } from "react";
import { MAX_CANVAS_GUIDES, type CanvasGuide } from "../screenCanvasLayout";
import "./CanvasGuides.css";

interface GuideDragOptions {
	canvas: RefObject<HTMLDivElement | null>;
	width: number;
	height: number;
	guides: CanvasGuide[];
	disabled: boolean;
	commit: (guides: CanvasGuide[]) => void;
	newId: () => string;
}

export function useCanvasGuides(options: GuideDragOptions) {
	const current = useRef(options);
	current.current = options;
	const cleanup = useRef<() => void>(() => undefined);
	const [draft, setDraft] = useState<CanvasGuide>();
	useEffect(() => () => cleanup.current(), []);

	const apply = (guide: CanvasGuide) => {
		const { guides, disabled, commit, width, height } = current.current;
		if (disabled || guide.position < 0 || guide.position > (guide.axis === "x" ? width : height)) return;
		if (guides.some(item => item.axis === guide.axis && item.position === guide.position)) return;
		const existing = guides.some(item => item.id === guide.id);
		if (!existing && guides.length >= MAX_CANVAS_GUIDES) return;
		commit(existing ? guides.map(item => item.id === guide.id ? guide : item) : [...guides, guide]);
	};
	const remove = (id: string) => {
		if (!current.current.disabled) current.current.commit(current.current.guides.filter(item => item.id !== id));
	};
	const add = (axis: CanvasGuide["axis"], position: number) => apply({ id: current.current.newId(), axis, position });
	const start = (event: ReactPointerEvent, axis: CanvasGuide["axis"], existing?: CanvasGuide) => {
		const { disabled, guides, newId } = current.current;
		if (disabled || event.button !== 0 || (!existing && guides.length >= MAX_CANVAS_GUIDES)) return;
		event.preventDefault();
		event.stopPropagation();
		cleanup.current();
		const id = existing?.id ?? newId();
		const pointerId = event.pointerId;
		const eventTarget = event.currentTarget;
		if (existing && eventTarget instanceof HTMLElement) eventTarget.focus({ preventScroll: true });
		eventTarget.setPointerCapture?.(pointerId);
		const locate = (pointer: PointerEvent) => {
			const { canvas, width, height } = current.current;
			const rect = canvas.current?.getBoundingClientRect();
			if (!rect || rect.width <= 0 || rect.height <= 0) return;
			const horizontal = axis === "x";
			const limit = horizontal ? width : height;
			const raw = horizontal ? (pointer.clientX - rect.left) / rect.width : (pointer.clientY - rect.top) / rect.height;
			return {
				guide: { id, axis, position: Math.round(Math.max(0, Math.min(1, raw)) * limit) },
				inside: pointer.clientX >= rect.left && pointer.clientX <= rect.right
					&& pointer.clientY >= rect.top && pointer.clientY <= rect.bottom,
			};
		};
		const move = (pointer: PointerEvent) => {
			if (pointer.pointerId !== pointerId) return;
			setDraft(locate(pointer)?.guide);
		};
		const finish = (pointer: PointerEvent) => {
			if (pointer.pointerId !== pointerId) return;
			const final = pointer.type === "pointerup" ? locate(pointer) : undefined;
			if (final?.inside) apply(final.guide);
			clear();
		};
		const escape = (key: KeyboardEvent) => {
			if (key.key === "Escape") clear();
		};
		const clear = () => {
			window.removeEventListener("pointermove", move);
			window.removeEventListener("pointerup", finish);
			window.removeEventListener("pointercancel", finish);
			window.removeEventListener("keydown", escape);
			if (eventTarget.hasPointerCapture?.(pointerId)) eventTarget.releasePointerCapture(pointerId);
			cleanup.current = () => undefined;
			setDraft(undefined);
		};
		window.addEventListener("pointermove", move);
		window.addEventListener("pointerup", finish);
		window.addEventListener("pointercancel", finish);
		window.addEventListener("keydown", escape);
		cleanup.current = clear;
	};
	return { start, apply, add, remove, draft };
}

export function CanvasGuides({ guides, disabled, drag }: {
	guides: CanvasGuide[];
	disabled: boolean;
	drag: ReturnType<typeof useCanvasGuides>;
}) {
	const visible = drag.draft ? [...guides.filter(item => item.id !== drag.draft?.id), drag.draft] : guides;
	return visible.map(guide => {
		const vertical = guide.axis === "x";
		const pending = guide.id === drag.draft?.id;
		return (
			<button
				key={guide.id}
				type="button"
				className={`canvas-manual-guide canvas-manual-guide--${guide.axis}`}
				data-testid="analytics-screen-guide"
				data-axis={guide.axis}
				data-position={guide.position}
				style={vertical ? { left: guide.position } : { top: guide.position }}
				disabled={disabled}
				data-draft={pending || undefined}
				aria-label={`${vertical ? "纵向" : "横向"}参考线 ${guide.position} 像素`}
				title={`${guide.position} px，可拖动或按 Delete 删除`}
				onPointerDown={event => drag.start(event, guide.axis, guide)}
				onKeyDown={event => {
					if (event.key === "Delete" || event.key === "Backspace") {
						event.preventDefault(); event.stopPropagation(); drag.remove(guide.id);
						return;
					}
					const sign = event.key === (vertical ? "ArrowLeft" : "ArrowUp") ? -1
						: event.key === (vertical ? "ArrowRight" : "ArrowDown") ? 1 : 0;
					if (!sign) return;
					event.preventDefault(); event.stopPropagation();
					drag.apply({ ...guide, position: guide.position + sign * (event.shiftKey ? 10 : 1) });
				}}
			/>
		);
	});
}
