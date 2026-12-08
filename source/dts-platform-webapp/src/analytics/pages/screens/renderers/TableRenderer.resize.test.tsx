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

async function mountTable(
	mode: "designer" | "preview" = "designer",
	configOverride: Record<string, unknown> = {},
) {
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
		config: configOverride,
	};
	const props: TableRendererProps = {
		type: "table",
		c: {
			header: ["设备", "项目"],
			data: [["行1-行1-行1-行1-行1-行1-行1", "项目A"]],
			minColumnWidth: 48,
			...configOverride,
		},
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
	Object.defineProperty(table, "offsetWidth", { value: 200, configurable: true });
	Object.defineProperty(table, "offsetHeight", { value: 200, configurable: true });
	table.getBoundingClientRect = () => ({ width: 100, height: 100 }) as DOMRect;
	for (const th of host.querySelectorAll("th")) {
		Object.defineProperty(th, "offsetWidth", { value: 100, configurable: true });
	}
	for (const tr of host.querySelectorAll("tr")) {
		Object.defineProperty(tr, "offsetHeight", { value: 40, configurable: true });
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
		expect(preview.host.querySelector(".screen-table-row-resize-handle")).toBeNull();
	} finally {
		await act(async () => preview.root.unmount());
	}
});

it("wraps cell text automatically by default, preserves hover tooltips, and supports configured row heights", async () => {
	const wrapped = await mountTable("preview", {
		headerRowHeight: 46,
		rowHeight: 52,
		rowHeights: { "0": 74 },
	});
	try {
		const headerCell = wrapped.host.querySelector("thead th") as HTMLTableCellElement | null;
		const bodyRow = wrapped.host.querySelector("tbody tr.screen-table-row") as HTMLTableRowElement | null;
		const bodyCell = wrapped.host.querySelector("tbody tr.screen-table-row td") as HTMLTableCellElement | null;
		expect(headerCell?.getAttribute("title")).toBe("设备");
		expect(headerCell?.style.height).toBe("46px");
		expect(bodyRow?.style.height).toBe("74px");
		expect(bodyCell?.style.height).toBe("74px");
		expect(bodyCell?.style.whiteSpace).toBe("normal");
		expect(bodyCell?.style.wordBreak).toBe("break-word");
		expect(bodyCell?.getAttribute("title")).toBe("行1-行1-行1-行1-行1-行1-行1");
	} finally {
		await act(async () => wrapped.root.unmount());
	}

	const singleLine = await mountTable("preview", { wrapText: false });
	try {
		const bodyCell = singleLine.host.querySelector("tbody tr.screen-table-row td") as HTMLTableCellElement | null;
		expect(bodyCell?.style.whiteSpace).toBe("nowrap");
		expect(bodyCell?.style.textOverflow).toBe("ellipsis");
		expect(bodyCell?.getAttribute("title")).toBe("行1-行1-行1-行1-行1-行1-行1");
	} finally {
		await act(async () => singleLine.root.unmount());
	}
});

it("resizes header and body row heights via mouse drag at 50% zoom and resets on double-click", async () => {
	const state = await mountTable("designer", { rowHeights: { "0": 40 } });
	try {
		const bodyHandle = state.host.querySelector('.screen-table-row-resize-handle[data-row-resize-target="body"]');
		const headerHandle = state.host.querySelector('.screen-table-row-resize-handle[data-row-resize-target="header"]');
		if (!bodyHandle || !headerHandle) throw new Error("Expected row resize handles");

		await act(async () => {
			bodyHandle.dispatchEvent(new MouseEvent("pointerdown", { bubbles: true, cancelable: true }));
		});
		expect(state.moveComponent).not.toHaveBeenCalled();

		// 50% zoom: +15px screen delta -> +30px table row height (40 -> 70)
		await act(async () => {
			bodyHandle.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, cancelable: true, clientY: 50 }));
			document.dispatchEvent(new MouseEvent("mousemove", { bubbles: true, clientY: 65 }));
			document.dispatchEvent(new MouseEvent("mouseup", { bubbles: true, clientY: 65 }));
		});
		expect(state.onConfigMeta).toHaveBeenLastCalledWith({ rowHeights: { "0": 70 } });

		// Shift+drag updates uniform rowHeight and clears per-row overrides
		await act(async () => {
			bodyHandle.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, cancelable: true, clientY: 50 }));
			document.dispatchEvent(new MouseEvent("mousemove", { bubbles: true, clientY: 60 }));
			document.dispatchEvent(new MouseEvent("mouseup", { bubbles: true, clientY: 60, shiftKey: true }));
		});
		expect(state.onConfigMeta).toHaveBeenLastCalledWith({ rowHeight: 60, rowHeights: undefined });

		// Double-click resets per-row override
		await act(async () => {
			bodyHandle.dispatchEvent(new MouseEvent("dblclick", { bubbles: true, cancelable: true }));
		});
		expect(state.onConfigMeta).toHaveBeenLastCalledWith({ rowHeights: undefined });

		// Header row drag updates headerRowHeight (40 + 20 = 60)
		await act(async () => {
			headerHandle.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, cancelable: true, clientY: 20 }));
			document.dispatchEvent(new MouseEvent("mousemove", { bubbles: true, clientY: 30 }));
			document.dispatchEvent(new MouseEvent("mouseup", { bubbles: true, clientY: 30 }));
		});
		expect(state.onConfigMeta).toHaveBeenLastCalledWith({ headerRowHeight: 60 });

		// Window blur cancels drag without emitting config update
		const callCountBeforeBlur = state.onConfigMeta.mock.calls.length;
		await act(async () => {
			bodyHandle.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, cancelable: true, clientY: 50 }));
			document.dispatchEvent(new MouseEvent("mousemove", { bubbles: true, clientY: 75 }));
			window.dispatchEvent(new Event("blur"));
		});
		expect(state.onConfigMeta.mock.calls.length).toBe(callCountBeforeBlur);
		expect(document.body.style.cursor).toBe("");
		expect(document.body.style.userSelect).toBe("");
	} finally {
		await act(async () => state.root.unmount());
	}
});
