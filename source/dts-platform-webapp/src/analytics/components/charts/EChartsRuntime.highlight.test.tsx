// @vitest-environment jsdom
import { act, forwardRef, useImperativeHandle } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const dispatchedActions: Array<Record<string, unknown>> = [];

vi.mock("echarts-for-react/lib/core", () => {
	return {
		default: forwardRef(function MockReactEChartsCore(_props: unknown, ref) {
			useImperativeHandle(ref, () => ({
				getEchartsInstance: () => ({
					dispatchAction: (payload: Record<string, unknown>) => {
						dispatchedActions.push(payload);
					},
					resize: () => {},
				}),
			}));
			return <div data-testid="mock-echarts" />;
		}),
	};
});

import EChartsRuntime, {
	optionHasSeriesName,
	resolveEChartsHighlightSeriesName,
} from "./EChartsRuntime";

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	dispatchedActions.length = 0;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

describe("EChartsRuntime cross-chart highlight & select actions (GAP-20)", () => {
	it("omits foreign seriesName on cross-chart highlight while keeping matching or same-source seriesName", () => {
		const targetOption = {
			series: [
				{ name: "利润", type: "bar", data: [10, 20] },
				{ name: "成本", type: "line", data: [5, 15] },
			],
		};

		expect(optionHasSeriesName(targetOption, "利润")).toBe(true);
		expect(optionHasSeriesName(targetOption, "销售额")).toBe(false);

		// Cross-chart with foreign seriesName -> omitted so ECharts matches category name across all target series
		expect(
			resolveEChartsHighlightSeriesName(targetOption, {
				value: "华东",
				seriesName: "销售额",
				mode: "highlight",
				sameSource: false,
			}),
		).toBeUndefined();

		// Cross-chart where target chart actually defines a matching series -> preserved
		expect(
			resolveEChartsHighlightSeriesName(targetOption, {
				value: "华东",
				seriesName: "利润",
				mode: "highlight",
				sameSource: false,
			}),
		).toBe("利润");

		// Same component -> preserved
		expect(
			resolveEChartsHighlightSeriesName(targetOption, {
				value: "华东",
				seriesName: "销售额",
				mode: "highlight",
				sameSource: true,
			}),
		).toBe("销售额");
	});

	it("dispatches highlight without foreign seriesName, and dispatches select + highlight + unselect for select mode", async () => {
		const targetOption = {
			series: [{ name: "利润率", type: "pie", data: [{ name: "华东", value: 42 }] }],
		};

		await act(async () => {
			root.render(
				<EChartsRuntime
					option={targetOption}
					highlightTarget={{
						value: "华东",
						seriesName: "销售额",
						mode: "highlight",
						sameSource: false,
					}}
				/>,
			);
		});

		expect(dispatchedActions).toEqual([
			{ type: "downplay" },
			{ type: "highlight", name: "华东" },
		]);

		dispatchedActions.length = 0;

		// Switch to mode='select' with foreign seriesName -> must dispatch select AND highlight without foreign seriesName
		await act(async () => {
			root.render(
				<EChartsRuntime
					option={targetOption}
					highlightTarget={{
						value: "华东",
						seriesName: "销售额",
						mode: "select",
						sameSource: false,
					}}
				/>,
			);
		});

		expect(dispatchedActions).toEqual([
			{ type: "downplay" },
			{ type: "select", name: "华东" },
			{ type: "highlight", name: "华东" },
		]);

		dispatchedActions.length = 0;

		// Clear selection -> dispatches downplay AND unselect for previous target
		await act(async () => {
			root.render(<EChartsRuntime option={targetOption} highlightTarget={null} />);
		});

		expect(dispatchedActions).toEqual([
			{ type: "downplay" },
			{ type: "unselect", name: "华东" },
		]);
	});
});
