// @vitest-environment jsdom
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { ScreenProvider, useScreen } from "../ScreenContext";
import type { ScreenConfig } from "../types";
import { PasteComponentJsonModal } from "./PasteComponentJsonModal";

vi.mock("./DatabaseIdPicker", () => ({
	DatabaseIdPicker: ({ onChange }: { onChange: (id: number) => void }) =>
		createElement("button", { type: "button", "data-testid": "pick-db", onClick: () => onChange(9) }, "选库"),
}));

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		configurable: true,
		value: () => ({
			matches: false,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
		}),
	});
});

let root: Root | null = null;
let screen: ReturnType<typeof useScreen>;
afterEach(() => {
	act(() => root?.unmount());
	root = null;
	document.body.innerHTML = "";
	window.localStorage.clear();
});

function Harness() {
	screen = useScreen();
	return createElement(PasteComponentJsonModal);
}

const base = (id: string, name: string): ScreenConfig => ({
	id,
	name,
	width: 1920,
	height: 1080,
	backgroundColor: "#000",
	components: [],
	globalVariables: [],
});
const gantt = {
	id: "eqp-gantt",
	type: "gantt-chart",
	name: "甘特",
	x: 10,
	y: 10,
	width: 400,
	height: 200,
	zIndex: 1,
	locked: false,
	visible: true,
	config: {},
	dataSource: { type: "sql", sqlConfig: { databaseId: 7, query: "select * from t where r = {{rootDeviceNo}}" } },
};

function mount(config: ScreenConfig) {
	root = createRoot(document.body.appendChild(document.createElement("div")));
	act(() => root?.render(createElement(ScreenProvider, null, createElement(Harness))));
	act(() => screen.loadConfig(config));
}

const button = (label: string) =>
	[...document.querySelectorAll("button")].find(
		(item) => item.textContent?.replace(/\s/g, "") === label,
	) as HTMLButtonElement;

describe("cross-screen paste (F2-T03)", () => {
	it("pastes what another screen copied after offering its missing variable", () => {
		mount({
			...base("A", "设备跟踪屏"),
			components: [gantt as never],
			globalVariables: [{ key: "rootDeviceNo", label: "根设备", type: "string" }],
		});
		act(() => screen.selectComponents(["eqp-gantt"]));
		act(() => screen.copyComponents());
		act(() => screen.loadConfig(base("B", "设备风险屏")));

		act(() => screen.pasteComponents());
		expect(document.body.textContent).toContain("来自《设备跟踪屏》，可以粘贴 1 个组件");
		expect(document.body.textContent).toContain("缺少变量 rootDeviceNo，一并添加");
		act(() => button("粘贴").click());

		expect(screen.state.config.components).toHaveLength(1);
		expect(screen.state.config.components[0].id).not.toBe("eqp-gantt");
		expect(screen.state.config.globalVariables?.map((item) => item.key)).toEqual(["rootDeviceNo"]);
	});

	it("pastes directly on the screen it was copied from", () => {
		mount({ ...base("A", "设备跟踪屏"), components: [gantt as never] });
		act(() => screen.selectComponents(["eqp-gantt"]));
		act(() => screen.copyComponents());
		act(() => screen.pasteComponents());
		expect(screen.pasteDialog).toBeNull();
		expect(screen.state.config.components).toHaveLength(2);
	});

	it("reads a pasted JSON snippet and asks for a database when the screen uses several", async () => {
		mount({
			...base("B", "设备风险屏"),
			components: [
				{ ...gantt, id: "t1", dataSource: { type: "sql", sqlConfig: { databaseId: 7, query: "q" } } } as never,
				{ ...gantt, id: "t2", dataSource: { type: "sql", sqlConfig: { databaseId: 8, query: "q" } } } as never,
			],
		});
		act(() => screen.setPasteDialog({ snippet: null }));
		const area = document.querySelector("textarea") as HTMLTextAreaElement;
		const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set;
		await act(async () => {
			setter?.call(
				area,
				JSON.stringify({
					...gantt,
					dataSource: { type: "sql", sqlConfig: { databaseId: "{{DATABASE_ID}}", query: "q" } },
				}),
			);
			area.dispatchEvent(new Event("input", { bubbles: true }));
		});
		act(() => button("识别").click());
		expect(button("粘贴").disabled).toBe(true);
		act(() => (document.querySelector('[data-testid="pick-db"]') as HTMLElement).click());
		act(() => button("粘贴").click());
		expect(screen.state.config.components).toHaveLength(3);
		expect(screen.state.config.components[2].dataSource?.sqlConfig?.databaseId).toBe(9);
	});
});
