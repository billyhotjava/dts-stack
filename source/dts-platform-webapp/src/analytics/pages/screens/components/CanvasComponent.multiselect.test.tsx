// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import type { ScreenComponent } from "../types";
import { CanvasComponent } from "./CanvasComponent";

const mock = vi.hoisted(() => ({ screen: null as any }));
vi.mock("../ScreenContext", () => ({ useScreen: () => mock.screen }));
vi.mock("./ComponentRenderer", () => ({ ComponentRenderer: () => null }));
vi.mock("../ScreenDataFeedbackContext", () => ({
	useScreenDataFeedbackDispatch: () => ({ publishComponentDataFeedback: vi.fn(), clearComponentDataFeedback: vi.fn() }),
}));
Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
afterEach(() => {
	vi.restoreAllMocks();
	document.body.innerHTML = "";
});
const items = [
	{ id: "a", x: 100, y: 100, width: 100, height: 50 },
	{ id: "b", x: 250, y: 200, width: 50, height: 50 },
].map((r) => ({ ...r, type: "title", zIndex: 1, visible: true, locked: false, config: {} }) as ScreenComponent);
const pointer = (target: EventTarget | null, type: string, x: number, y: number, shiftKey = false) => {
	const e = new MouseEvent(type, { bubbles: true, clientX: x, clientY: y, button: 0, shiftKey });
	Object.defineProperties(e, { pointerId: { value: 1 }, isPrimary: { value: true } });
	if (!target) throw new Error("Expected pointer target");
	target.dispatchEvent(e);
};
async function setup(locked = false, readonly = false) {
	const dispatch = vi.fn(),
		snapshotTransform = vi.fn();
	mock.screen = {
		state: {
			config: { components: locked ? [items[0], { ...items[1], locked: true }] : items, width: 1000, height: 1000 },
			selectedIds: ["a", "b"],
		},
		dispatch,
		selectComponents: vi.fn(),
		updateComponent: vi.fn(),
		snapshotTransform,
		setSnapGuides: vi.fn(),
		clearSnapGuides: vi.fn(),
		editorReadonly: readonly,
	};
	vi.spyOn(HTMLElement.prototype, "getBoundingClientRect").mockImplementation(function (this: HTMLElement) {
		return { width: Number.parseFloat(this.style.width) * 0.5 } as DOMRect;
	});
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	await act(async () => root.render(<CanvasComponent component={items[0]} isSelected />));
	return { host, root, dispatch, snapshotTransform };
}
it("resizes ordinary selected components together at 50% zoom, with one undo snapshot", async () => {
	const h = await setup();
	try {
		await act(async () => pointer(h.host.querySelector(".resize-handle.se"), "pointerdown", 100, 100));
		await act(async () => pointer(document, "pointermove", 150, 150));
		const action = h.dispatch.mock.calls.find(([a]) => a.type === "TRANSFORM_COMPONENTS")?.[0];
		expect(action?.payload).toEqual([
			{ id: "a", x: 100, y: 100, width: 150, height: 83 },
			{ id: "b", x: 325, y: 267, width: 75, height: 83 },
		]);
		await act(async () => pointer(document, "pointerup", 150, 150));
		expect(h.snapshotTransform).toHaveBeenCalledTimes(1);
	} finally {
		await act(async () => h.root.unmount());
	}
});
it("keeps simultaneous dragging and one undo snapshot", async () => {
	const h = await setup();
	try {
		await act(async () => pointer(h.host.firstElementChild, "pointerdown", 100, 100));
		await act(async () => pointer(document, "pointermove", 120, 110));
		const action = h.dispatch.mock.calls.find(([a]) => a.type === "MOVE_COMPONENTS")?.[0];
		expect(action?.payload).toEqual([
			{ id: "a", x: 140, y: 120 },
			{ id: "b", x: 290, y: 220 },
		]);
		await act(async () => pointer(document, "pointerup", 120, 110));
		expect(h.snapshotTransform).toHaveBeenCalledTimes(1);
	} finally {
		await act(async () => h.root.unmount());
	}
});
it("includes a newly Shift-selected component in the same drag", async () => {
	const h = await setup();
	try {
		mock.screen.state.selectedIds = ["b"];
		await act(async () => h.root.render(<CanvasComponent component={items[0]} isSelected={false} />));
		await act(async () => pointer(h.host.firstElementChild, "pointerdown", 100, 100, true));
		await act(async () => pointer(document, "pointermove", 120, 110, true));
		await act(async () => pointer(document, "pointerup", 120, 110, true));
		expect(mock.screen.selectComponents).toHaveBeenLastCalledWith(["b", "a"]);
		expect(h.dispatch).toHaveBeenCalledWith({
			type: "MOVE_COMPONENTS",
			payload: [{ id: "b", x: 290, y: 220 }, { id: "a", x: 140, y: 120 }],
		});
		expect(h.snapshotTransform).toHaveBeenCalledTimes(1);
	} finally {
		await act(async () => h.root.unmount());
	}
});

it("removes an already selected component on Shift-click, but keeps it on Shift-drag", async () => {
	const h = await setup();
	try {
		await act(async () => pointer(h.host.firstElementChild, "pointerdown", 100, 100, true));
		await act(async () => pointer(document, "pointermove", 101, 101, true));
		await act(async () => pointer(document, "pointerup", 101, 101, true));
		expect(mock.screen.selectComponents).toHaveBeenLastCalledWith(["b"]);
		expect(h.snapshotTransform).not.toHaveBeenCalled();
		expect(h.dispatch).not.toHaveBeenCalled();

		await act(async () => pointer(h.host.firstElementChild, "pointerdown", 100, 100, true));
		await act(async () => pointer(document, "pointermove", 120, 110, true));
		await act(async () => pointer(document, "pointerup", 120, 110, true));
		expect(mock.screen.selectComponents).toHaveBeenLastCalledWith(["a", "b"]);
		expect(h.snapshotTransform).toHaveBeenCalledTimes(1);
	} finally {
		await act(async () => h.root.unmount());
	}
});
it("keeps a selection containing a locked member stationary", async () => {
	const h = await setup(true);
	try {
		await act(async () => pointer(h.host.firstElementChild, "pointerdown", 100, 100, true));
		await act(async () => pointer(document, "pointermove", 120, 110, true));
		await act(async () => pointer(document, "pointerup", 120, 110, true));
		expect(h.dispatch).not.toHaveBeenCalled();
		expect(h.snapshotTransform).not.toHaveBeenCalled();
		expect(mock.screen.selectComponents).toHaveBeenLastCalledWith(["a", "b"]);
	} finally {
		await act(async () => h.root.unmount());
	}
});
it("does not resize locked selections or expose resize handles in read-only mode", async () => {
	for (const [locked, readonly] of [
		[true, false],
		[false, true],
	]) {
		const h = await setup(locked, readonly);
		try {
			const handle = h.host.querySelector(".resize-handle.se");
			if (readonly) expect(handle).toBeNull();
			if (handle) await act(async () => pointer(handle, "pointerdown", 100, 100));
			await act(async () => pointer(document, "pointermove", 150, 150));
			expect(h.dispatch).not.toHaveBeenCalled();
		} finally {
			await act(async () => h.root.unmount());
		}
	}
});
