// @vitest-environment jsdom
import { act, useRef, useState } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import type { CanvasGuide } from "../screenCanvasLayout";
import { CanvasGuides, useCanvasGuides } from "./CanvasGuides";

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });

const pointer = (target: EventTarget, type: string, x: number, y: number) => {
	const event = new MouseEvent(type, { clientX: x, clientY: y, button: 0, bubbles: true });
	Object.defineProperty(event, "pointerId", { value: 1 });
	target.dispatchEvent(event);
};

it("adds, moves and deletes guides in design coordinates and cancels a drag outside the canvas", async () => {
	const save = vi.fn();
	function Harness() {
		const canvas = useRef<HTMLDivElement>(null);
		const [guides, setGuides] = useState<CanvasGuide[]>([]);
		const drag = useCanvasGuides({ canvas, width: 1000, height: 800, guides, disabled: false,
			commit(next) { save(next); setGuides(next); }, newId: () => "guide-1" });
		return <>
			<div data-ruler onPointerDown={event => drag.start(event, "y")} />
			<div ref={canvas} data-canvas><CanvasGuides guides={guides} disabled={false} drag={drag} /></div>
		</>;
	}
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	try {
		await act(async () => root.render(<Harness />));
		const canvas = host.querySelector<HTMLElement>("[data-canvas]")!;
		vi.spyOn(canvas, "getBoundingClientRect").mockReturnValue({ left: 120, top: 60, width: 500, height: 400, right: 620, bottom: 460 } as DOMRect);
		const ruler = host.querySelector("[data-ruler]")!;
		await act(async () => pointer(ruler, "pointerdown", 310, 44));
		await act(async () => pointer(window, "pointermove", 310, 160));
		expect(host.querySelector("[data-draft]")?.getAttribute("data-position")).toBe("200");
		expect(save).not.toHaveBeenCalled();
		await act(async () => pointer(window, "pointerup", 310, 160));
		expect(save).toHaveBeenLastCalledWith([{ id: "guide-1", axis: "y", position: 200 }]);
		const guide = host.querySelector("button")!;
		await act(async () => pointer(guide, "pointerdown", 310, 160));
		expect(document.activeElement).toBe(guide);
		await act(async () => pointer(window, "pointerup", 310, 165));
		expect(save).toHaveBeenLastCalledWith([{ id: "guide-1", axis: "y", position: 210 }]);
		await act(async () => pointer(guide, "pointerdown", 310, 165));
		await act(async () => pointer(window, "pointerup", 310, 50));
		expect(save).toHaveBeenCalledTimes(2);
		await act(async () => guide.dispatchEvent(new KeyboardEvent("keydown", { key: "Delete", bubbles: true })));
		expect(save).toHaveBeenLastCalledWith([]);
	} finally {
		await act(async () => root.unmount());
		host.remove();
	}
});
