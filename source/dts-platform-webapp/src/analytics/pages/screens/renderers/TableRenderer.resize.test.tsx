// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import { getThemeTokens } from "../screenThemes";
import type { ScreenComponent } from "../types";
import { renderTable, type TableRendererProps } from "./TableRenderer";

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
afterEach(() => {
	document.body.innerHTML = "";
});

async function mountTable(mode: "designer" | "preview" = "designer") {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const moveComponent = vi.fn();
	const onConfigMeta = vi.fn();
	const component: ScreenComponent = {
		id: "detail",
		type: "table",
		name: "设备明细",
		x: 10,
		y: 20,
		width: 320,
		height: 220,
		zIndex: 1,
		visible: true,
		locked: false,
		config: {},
	};
	const props: TableRendererProps = {
		type: "table",
		c: { header: ["设备", "项目"], data: [["设备A", "项目A"]], minColumnWidth: 48 },
		t: getThemeTokens(),
		width: 320,
		height: 220,
		mode,
		component,
		runtime: { trackEvent: vi.fn() },
		cardData: null,
		tableSort: null,
		setTableSort: vi.fn(),
		tablePage: 1,
		setTablePage: vi.fn(),
		drillState: { canDrillDown: false, breadcrumbs: [], handleDrill: () => false },
		drillActive: false,
		drillRuntimeEnabled: false,
		drillLoading: false,
		componentActions: [],
		executeComponentActions: vi.fn(),
		renderUnavailableState: () => null,
		onConfigMeta,
	};
	await act(async () =>
		root.render(
			<div
				onPointerDown={(event) => {
					moveComponent();
					event.preventDefault();
				}}
			>
				{renderTable(props)}
			</div>,
		),
	);
	const table = host.querySelector("table");
	if (!table) throw new Error("Expected a rendered table");
	Object.defineProperty(table, "offsetWidth", { value: 200 });
	table.getBoundingClientRect = () => ({ width: 100 }) as DOMRect;
	for (const th of host.querySelectorAll("th")) {
		Object.defineProperty(th, "offsetWidth", { value: 100 });
	}
	return { host, root, table, moveComponent, onConfigMeta, initialMinWidth: table.style.minWidth };
}

it("resizes a column at 50% zoom without starting the canvas component drag", async () => {
	const state = await mountTable();
	try {
		const handle = state.host.querySelector(".screen-table-column-resize-handle");
		if (!handle) throw new Error("Expected a column resize handle");
		await act(async () => {
			const accepted = handle.dispatchEvent(new MouseEvent("pointerdown", { bubbles: true, cancelable: true }));
			expect(accepted).toBe(true);
		});
		expect(state.moveComponent).not.toHaveBeenCalled();
		await act(async () => {
			handle.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, cancelable: true, clientX: 50 }));
			document.dispatchEvent(new MouseEvent("mousemove", { bubbles: true, clientX: 75 }));
			document.dispatchEvent(new MouseEvent("mouseup", { bubbles: true, clientX: 75 }));
		});
		expect(state.onConfigMeta).toHaveBeenCalledOnce();
		expect(state.onConfigMeta.mock.calls[0][0].columns[0]).toMatchObject({ width: 150, widthUnit: "px" });
		expect(document.body.style.cursor).toBe("");
		expect(document.body.style.userSelect).toBe("");
	} finally {
		await act(async () => state.root.unmount());
	}
});

it("restores a cancelled resize without saving widths and hides handles in preview", async () => {
	const state = await mountTable();
	try {
		const handle = state.host.querySelector(".screen-table-column-resize-handle");
		if (!handle) throw new Error("Expected a column resize handle");
		await act(async () => {
			handle.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, clientX: 50 }));
			document.dispatchEvent(new MouseEvent("mousemove", { bubbles: true, clientX: 75 }));
			window.dispatchEvent(new Event("blur"));
		});
		expect(state.onConfigMeta).not.toHaveBeenCalled();
		expect(state.table.style.minWidth).toBe(state.initialMinWidth);
		expect(document.body.style.cursor).toBe("");
	} finally {
		await act(async () => state.root.unmount());
	}
	const preview = await mountTable("preview");
	try {
		expect(preview.host.querySelector(".screen-table-column-resize-handle")).toBeNull();
	} finally {
		await act(async () => preview.root.unmount());
	}
});
