// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { RuntimeTimerControl, ScreenRuntimeProvider, useScreenRuntime } from "../ScreenRuntimeContext";
import type { ScreenComponent } from "../types";
import { useComponentInteractions } from "./InteractionLayer";

const noopDrillState = {
	currentDepth: 0,
	breadcrumbs: [],
	canDrillDown: false,
	isDrilled: false,
	effectiveDataSource: undefined,
	drillParams: {},
	handleDrill: () => false,
	handleRollUp: () => {},
	reset: () => {},
} as any;

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	vi.useFakeTimers();
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.useRealTimers();
	vi.restoreAllMocks();
});

describe("InteractionLayer runtime triggerCondition & 1s timer pause/resume/cleanup (GAP-20)", () => {
	it("skips action when triggerCondition is not satisfied and executes when satisfied", async () => {
		const comp: ScreenComponent = {
			id: "chart-1",
			type: "bar-chart",
			name: "柱状图",
			x: 0,
			y: 0,
			width: 400,
			height: 300,
			zIndex: 1,
			locked: false,
			visible: true,
			config: {},
			actions: [
				{
					type: "set-variable",
					trigger: "click",
					triggerCondition: { field: "value", operator: "gt", value: "50" },
					mappings: [{ sourcePath: "name", variableKey: "selectedDept", transform: "raw" }],
				},
			],
		};

		let triggerClick!: (params: Record<string, unknown>) => void;
		let latestValues: Record<string, string> = {};

		function Harness() {
			const runtime = useScreenRuntime();
			latestValues = runtime.values;
			const { executeComponentActions } = useComponentInteractions(
				comp,
				"preview",
				runtime,
				noopDrillState,
				false,
				false,
			);
			triggerClick = executeComponentActions;
			return null;
		}

		await act(async () =>
			root.render(
				<ScreenRuntimeProvider definitions={[{ key: "selectedDept", label: "部门", type: "string", defaultValue: "" }]}>
					<Harness />
				</ScreenRuntimeProvider>,
			),
		);

		// Condition value > 50 fails for value=30 -> action skipped
		await act(async () => {
			triggerClick({ name: "一室", value: 30 });
		});
		expect(latestValues.selectedDept).toBe("");

		// Condition value > 50 passes for value=80 -> variable updated
		await act(async () => {
			triggerClick({ name: "二室", value: 80 });
		});
		expect(latestValues.selectedDept).toBe("二室");
	});

	it("supports 1-second timer trigger, runtime pause/resume, screen switch, and strict clearInterval on unmount", async () => {
		const clearIntervalSpy = vi.spyOn(window, "clearInterval");
		const comp: ScreenComponent = {
			id: "kpi-1",
			type: "number-card",
			name: "实时指标",
			x: 0,
			y: 0,
			width: 200,
			height: 120,
			zIndex: 1,
			locked: false,
			visible: true,
			config: {},
			actions: [
				{
					type: "trigger-refresh",
					trigger: "timer",
					intervalSeconds: 1,
					targetComponentIds: ["kpi-1"],
				},
			],
		};

		let refreshCount = 0;

		function Harness() {
			const runtime = useScreenRuntime();
			refreshCount = runtime.refreshTicks["kpi-1"] ?? 0;
			useComponentInteractions(comp, "preview", runtime, noopDrillState, false, false);
			return <RuntimeTimerControl />;
		}

		await act(async () =>
			root.render(
				<ScreenRuntimeProvider definitions={[]} runtimeMeta={{ screenId: 101 }}>
					<Harness />
				</ScreenRuntimeProvider>,
			),
		);

		// 1-second timer fires twice after 2000ms
		await act(async () => {
			vi.advanceTimersByTime(2100);
		});
		expect(refreshCount).toBe(2);

		// Pause timer via runtime control -> clears interval and stops firing
		const toggleBtn = container.querySelector<HTMLButtonElement>('[data-testid="runtime-timer-toggle"]');
		expect(toggleBtn?.textContent).toContain("暂停定时");
		const clearsBeforePause = clearIntervalSpy.mock.calls.length;
		await act(async () => {
			toggleBtn?.click();
		});
		expect(clearIntervalSpy.mock.calls.length).toBeGreaterThan(clearsBeforePause);
		expect(toggleBtn?.textContent).toContain("恢复定时");

		await act(async () => {
			vi.advanceTimersByTime(3000);
		});
		expect(refreshCount).toBe(2);

		// Resume timer -> resumes firing at 1s interval
		await act(async () => {
			toggleBtn?.click();
		});
		await act(async () => {
			vi.advanceTimersByTime(1100);
		});
		expect(refreshCount).toBe(3);

		// Switching screenId resets/clears previous interval
		const clearsBeforeSwitch = clearIntervalSpy.mock.calls.length;
		await act(async () =>
			root.render(
				<ScreenRuntimeProvider definitions={[]} runtimeMeta={{ screenId: 202 }}>
					<Harness />
				</ScreenRuntimeProvider>,
			),
		);
		expect(clearIntervalSpy.mock.calls.length).toBeGreaterThan(clearsBeforeSwitch);

		// Unmounting strictly clears remaining interval
		const clearsBeforeUnmount = clearIntervalSpy.mock.calls.length;
		await act(async () => {
			root.unmount();
		});
		expect(clearIntervalSpy.mock.calls.length).toBeGreaterThan(clearsBeforeUnmount);
		root = createRoot(container);
	});
});
