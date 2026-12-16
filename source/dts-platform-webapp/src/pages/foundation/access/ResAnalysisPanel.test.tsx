// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { ResAnalysisPanel } from "./ResAnalysisPanel";
import { ResSeriesCharts } from "./ResSeriesCharts";
import type { ResSeriesResult } from "./resSeries";

const api = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn(), chart: vi.fn() }));
vi.mock("@/api/apiClient", () => ({ default: api }));
vi.mock("echarts-for-react", () => ({
	default: (props: unknown) => {
		api.chart(props);
		return null;
	},
}));
vi.mock("./ResSourceLookup", () => ({
	ResSourceLookup: ({ taskId, variable, sourceLine }: { taskId: number; variable: string; sourceLine: number }) => (
		<span>
			{taskId}/{variable}/{sourceLine}
		</span>
	),
}));

const target = { targetDataSourceId: "project-id", targetTable: "test.ods_wind_res_series" };
const item = {
	taskId: 22,
	caseId: "case-b",
	caseKey: "算例乙",
	version: 2,
	fileName: "B.res",
	revisionId: "rev-b",
	rows: 6001,
	startTime: "50.0",
	endTime: "650.0",
	annotations: {},
	segments: ["B"],
	condition: "工况甲",
};
const channels = [
	{ code: "Wind1VelX", field: "wind1velx", unit: "(m/s)" },
	{ code: "RtSpeed", field: "rtspeed", unit: "(rpm)" },
	{ code: "GenPwr", field: "genpwr", unit: "(kW)" },
];
const result: ResSeriesResult = {
	stats: channels.map(({ code, unit }, i) => ({
		variable: code,
		unit,
		revisionId: item.revisionId,
		caseKey: item.caseKey,
		count: 6001,
		zeros: 1,
		min: -4,
		max: 42,
		mean: 2.34567891 + i,
		first: -4,
		last: 42,
	})),
	series: channels.map(({ code, unit }) => ({
		variable: code,
		unit,
		revisionId: item.revisionId,
		totalPoints: 6001,
		displayedPoints: 2,
		downsampled: true,
		points: [
			["50.0", -4, 4, false],
			["650.0", 42, 6004, true],
		],
		gaps: [{ left: "50.0", right: "650.0" }],
	})),
	rows: [
		{ revisionId: item.revisionId, timeS: "50.0", sourceLine: 4, values: { Wind1VelX: -4, GenPwr: 990, RtSpeed: 14 } },
	],
	next: { revisionId: item.revisionId, timeS: "50.0" },
};
let root: Root;
let host: HTMLDivElement;

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	window.matchMedia ??= (media: string) => ({
		matches: false,
		media,
		onchange: null,
		addListener() {},
		removeListener() {},
		addEventListener() {},
		removeEventListener() {},
		dispatchEvent: () => false,
	});
	const style = window.getComputedStyle;
	vi.spyOn(window, "getComputedStyle").mockImplementation((element) => style(element));
	vi.useFakeTimers();
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
	api.chart.mockClear();
	api.get.mockReset().mockResolvedValue({
		items: [{ ...item, taskId: 1, caseId: "case-a", revisionId: "rev-a", caseKey: "算例甲" }, item],
	});
	api.post.mockReset().mockResolvedValueOnce({ channels }).mockResolvedValueOnce(result);
});

afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
	vi.useRealTimers();
	vi.restoreAllMocks();
});

async function show() {
	await act(async () =>
		root.render(
			<ResAnalysisPanel task={{ sourceConfig: { _fileLanding: target, _resCase: { caseId: item.caseId } } }} />,
		),
	);
	await act(async () => {
		await vi.advanceTimersByTimeAsync(350);
	});
}

async function click(label: string) {
	const button = [...host.querySelectorAll("button")].find((b) => b.textContent === label);
	expect(button).toBeDefined();
	await act(async () => button?.click());
}

it("按修订查询，原值与翻页定位一致，导出重验授权且不沿用游标", async () => {
	await show();
	expect(api.get).toHaveBeenCalledWith({ url: "/ingestion/wind/catalog", params: target });
	expect(api.post.mock.calls[1][0].data).toMatchObject({
		...target,
		taskIds: [22],
		revisionIds: ["rev-b"],
		timeFrom: "50.0",
		timeTo: "650.0",
		mode: "SERIES",
	});
	expect(host.textContent).toContain("2.345679");
	expect(host.textContent).toContain("2/6001");
	await click("990");
	expect(host.textContent).toContain("22/GenPwr/4");
	api.post.mockResolvedValueOnce({ rows: [{ ...result.rows[0], sourceLine: 5, timeS: "50.1" }] });
	await click("下一页");
	expect(api.post.mock.calls[2][0].data.page.after).toEqual(result.next);
	expect(host.textContent).toContain("第 2 页");
	expect(host.textContent).not.toContain("22/GenPwr/4");
	api.post.mockRejectedValueOnce({ response: { status: 403 } });
	await click("导出所选区间 CSV");
	const request = api.post.mock.calls[3][0];
	expect(request.url).toBe("/wind/res/series/export");
	expect(request.data.page).toBeUndefined();
	expect(request.data.maxDisplayPoints).toBeUndefined();
	expect(host.textContent).toContain("无权执行");
	expect(host.textContent).not.toContain("2.345679");
});

it("修改区间立即隐藏旧统计和导出，无记录不显示零线", async () => {
	await show();
	const input = host.querySelector('input[aria-label="结束秒"]') as HTMLInputElement;
	api.post.mockResolvedValueOnce({ rows: [], stats: [], series: [] });
	await act(async () => {
		Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(input, "51.0");
		input.dispatchEvent(new Event("input", { bubbles: true }));
	});
	expect(host.textContent).not.toContain("导出所选区间");
	await act(async () => {
		await vi.advanceTimersByTimeAsync(350);
	});
	expect(api.post.mock.calls[2][0].data.timeTo).toBe("51.0");
	expect(host.textContent).toContain("没有记录");
	expect(host.textContent).not.toContain("2.345679");
});

it("多算例同窗按单位分图、缺口断线、每例一个风速功率均值点，点击回查保留修订和行号", async () => {
	const both = {
		...result,
		stats: [...result.stats, ...result.stats.map((s) => ({ ...s, revisionId: "rev-a", caseKey: "算例甲" }))],
		series: [...result.series, ...result.series.map((s) => ({ ...s, revisionId: "rev-a" }))],
	};
	const onPoint = vi.fn();
	await act(async () => root.render(<ResSeriesCharts from="50" to="650" result={both} onPoint={onPoint} />));
	const { option, onEvents } = api.chart.mock.calls[0][0];
	expect(option.yAxis.map((a: { name: string }) => a.name)).toEqual(["(m/s)", "(rpm)", "(kW)"]);
	expect(option.series).toHaveLength(6);
	expect(option.series[0].itemStyle.color).not.toEqual(option.series[3].itemStyle.color);
	expect(option.series[0].connectNulls).toBe(false);
	expect(option.series[0].data[1][1]).toBeNull();
	expect(option.dataZoom[0].xAxisIndex).toEqual([0, 1, 2]);
	expect(api.chart.mock.calls[1][0].option.series[0].data).toHaveLength(2);
	onEvents.click({ seriesIndex: 5, data: option.series[5].data[2] });
	expect(onPoint).toHaveBeenCalledWith({ revisionId: "rev-a", sourceLine: 6004, variable: "GenPwr" });
});

it("项目列表读取失败保留错误和重试入口", async () => {
	api.get.mockRejectedValueOnce(new Error("unavailable"));
	await show();
	expect(host.textContent).toContain("无法读取有效算例");
	api.post.mockReset().mockResolvedValueOnce({ channels }).mockResolvedValueOnce(result);
	await click("刷新算例");
	await act(async () => {
		await vi.advanceTimersByTimeAsync(350);
	});
	expect(host.textContent).toContain("2.345679");
});

it("授权导出使用完整 CSV 文件，下载后释放地址", async () => {
	await show();
	const create = vi.fn(() => "blob:res-export");
	const revoke = vi.fn();
	class DownloadURL extends URL {
		static createObjectURL = create;
		static revokeObjectURL = revoke;
	}
	vi.stubGlobal("URL", DownloadURL);
	try {
		const save = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
		api.post.mockResolvedValueOnce({ filename: "res-series.csv", csv: "GenPwr(kW)\r\n123\r\n", rowCount: 1 });
		await click("导出所选区间 CSV");
		expect(save).toHaveBeenCalledOnce();
		expect(save.mock.instances[0].download).toBe("res-series.csv");
		expect(create.mock.calls[0][0].type).toBe("text/csv;charset=utf-8");
		expect(host.textContent).toContain("已生成 1 行");
		await act(async () => {
			await vi.advanceTimersByTimeAsync(1000);
		});
		expect(revoke).toHaveBeenCalledWith("blob:res-export");
	} finally {
		vi.unstubAllGlobals();
	}
});
