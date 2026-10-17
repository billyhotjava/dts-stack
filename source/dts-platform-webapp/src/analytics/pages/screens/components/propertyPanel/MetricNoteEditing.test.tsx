// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { buildScreenPayload, normalizeScreenConfig, validateScreenPayload } from "../../screenSpec";
import type { ScreenComponent, ScreenConfig } from "../../types";
import { renderComponentConfigSection } from "./ComponentConfigSection";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

describe("indicator note editing", () => {
	let container: HTMLDivElement;
	let root: Root;
	let component: ScreenComponent;
	const originalNote = {
		displayName: "采购设备数",
		unit: "台",
		definition: "原定义",
		formula: "叶子任务计数",
		scope: "当前项目",
		sourceTable: "设备采购项目跟踪表",
		direction: "NEUTRAL",
		thresholds: { warning: 15, critical: 25, rule: ">" },
		domain: "PJM",
		category: "设备",
		frequency: "每日",
		excelRef: "项目1014",
		seriesNotes: [{ name: "设备", code: "DEVICE_COUNT", formula: "计数" }],
	};
	const screen = (): ScreenConfig => ({
		id: "17",
		name: "说明编辑测试",
		width: 1920,
		height: 1080,
		backgroundColor: "#08121f",
		components: [component],
	});
	const render = () =>
		root.render(
			renderComponentConfigSection({
				selectedComponent: component,
				onlyGroups: ["metric-note"],
				updateComponent: (_id, updates) => {
					component = { ...component, ...(typeof updates === "function" ? updates(component) : updates) };
					render();
				},
				isSectionCollapsed: () => false,
				toggleSection: () => undefined,
			}),
		);
	async function mount(note?: typeof originalNote) {
		vi.stubGlobal("matchMedia", () => ({
			matches: false,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
			dispatchEvent: () => false,
		}));
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
		component = {
			id: "kpi",
			type: "number-card",
			name: "采购设备数",
			x: 0,
			y: 0,
			width: 294,
			height: 110,
			zIndex: 1,
			locked: false,
			visible: true,
			config: { title: "采购设备数", value: 12, suffix: "台", ...(note ? { metricNote: note } : {}) },
		};
		await act(async () => render());
		const header = Array.from(container.querySelectorAll(".ant-collapse-header")).find((e) =>
			e.textContent?.includes("指标说明"),
		) as HTMLElement | undefined;
		expect(header, "指标卡属性面板应有指标说明入口").toBeDefined();
		if (!container.querySelector("textarea")) await act(async () => header?.click());
	}
	function editor(label: string): HTMLInputElement | HTMLTextAreaElement {
		const span = Array.from(container.querySelectorAll("span")).find((e) => e.textContent === label);
		const input = span?.parentElement?.querySelector("input,textarea");
		expect(input, label).toBeTruthy();
		return input as HTMLInputElement | HTMLTextAreaElement;
	}
	async function change(label: string, value: string) {
		const input = editor(label);
		await act(async () => {
			const proto = input instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
			Object.getOwnPropertyDescriptor(proto, "value")?.set?.call(input, value);
			input.dispatchEvent(new Event("input", { bubbles: true }));
		});
	}
	afterEach(async () => {
		if (root) await act(async () => root.unmount());
		container?.remove();
		vi.unstubAllGlobals();
	});
	it("loads existing note fields and saves edits without losing thresholds or source metadata", async () => {
		await mount(originalNote);
		expect(editor("定义").value).toBe("原定义");
		expect(editor("计算公式").value).toBe("叶子任务计数");
		await change("定义", "纳入跟踪的叶子设备数");
		await change("计算公式", "叶子任务计数\n排除已撤销任务");
		await change("统计范围", "受一级设备和责任单位筛选控制");
		await change("数据来源", "设备采购项目跟踪表（项目1014）");
		const payload = buildScreenPayload(screen());
		expect(validateScreenPayload(payload).errors).toEqual([]);
		const reloaded = normalizeScreenConfig(JSON.parse(JSON.stringify({ ...payload, id: 17 }))).config;
		expect(reloaded.components[0].config.metricNote).toEqual({
			...originalNote,
			definition: "纳入跟踪的叶子设备数",
			formula: "叶子任务计数\n排除已撤销任务",
			scope: "受一级设备和责任单位筛选控制",
			sourceTable: "设备采购项目跟踪表（项目1014）",
		});
		expect(originalNote.definition).toBe("原定义");
		expect(reloaded.components[0].config.title).toBe("采购设备数");
		expect(reloaded.components[0].config.value).toBe(12);
	});
	it("adds a note to an existing card and keeps cleared text empty after a save round trip", async () => {
		await mount();
		expect(component.config.metricNote).toBeUndefined();
		await change("指标名称", "设备数量口径");
		await change("单位", "台");
		await change("定义", "设备数");
		await change("定义", "");
		const reloaded = normalizeScreenConfig(
			JSON.parse(JSON.stringify({ ...buildScreenPayload(screen()), id: 17 })),
		).config;
		expect(reloaded.components[0].config.metricNote).toEqual({
			displayName: "设备数量口径",
			unit: "台",
			definition: "",
		});
	});
});
