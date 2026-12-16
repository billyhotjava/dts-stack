// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import api from "@/api/apiClient";
import { ResQualityPanelContent } from "./ResQualityPanel";
import { ResSourceLookup } from "./ResSourceLookup";
import { lookupSource, qualityError } from "./resQuality";

vi.mock("@/api/apiClient", () => ({ default: { get: vi.fn(), post: vi.fn() } }));

const key = { taskId: 1, revisionId: "r1" };
const point = { ...key, sourceLine: 4, variable: "Wind1VelX" };
const row = {
	...point,
	raw: " 1.42E+01",
	parsed: "14.2",
	timeS: "50.0",
	unit: "(m/s)",
	executionId: 22,
	sourceColumn: 1,
};
const finding = { ruleCode: "Q06", sourceLine: 4, variable: "Wind1VelX" };
const report = {
	...key,
	status: "EFFECTIVE",
	effective: true,
	caseKey: "A",
	fileName: "case_A.res",
	rowCount: 6001,
	firstDataLine: 4,
	startTime: 50,
	endTime: 650,
	channels: [
		{
			variable: { code: "Wind1VelX", unit: "(m/s)" },
			sourceColumn: 1,
			min: 14.2,
			max: 14.2,
			mean: 14.2,
			count: 6001,
			zeros: 0,
		},
	],
	notProvided: [],
	checks: [{ ruleCode: "Q06", severity: "INFO" }],
	findings: [{ ...finding, kind: "CONSTANT", severity: "INFO" }],
	reviews: [],
};

describe("RES 质量和受控回查", () => {
	let root: Root;
	let host: HTMLDivElement;
	beforeEach(() => {
		vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
		vi.stubGlobal("matchMedia", () => ({
			matches: false,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
		}));
		host = document.createElement("div");
		document.body.appendChild(host);
		root = createRoot(host);
	});
	afterEach(async () => {
		await act(async () => root.unmount());
		host.remove();
		vi.clearAllMocks();
		vi.unstubAllGlobals();
	});
	const click = async (text: string) => {
		const button = [...document.querySelectorAll("button")].find((b) => b.textContent?.replace(/\s/g, "") === text);
		expect(button).toBeDefined();
		await act(async () => button?.click());
	};

	it("默认从首条物理行回查，查看末行时重新发送物理位置", async () => {
		vi.mocked(api.get)
			.mockResolvedValueOnce(report)
			.mockResolvedValueOnce({ ...row, sourceLine: 6004, timeS: "650.0" });
		await act(async () => root.render(<ResQualityPanelContent {...key} />));
		expect(host.textContent).toContain("非零常量 1 个");
		await click("末行");
		await click("查看原始值");
		expect(api.get).toHaveBeenLastCalledWith({
			url: "/ingestion/wind/revisions/r1/source",
			params: { taskId: 1, sourceLine: 6004, variable: "Wind1VelX" },
		});
		expect(document.querySelector("pre")?.textContent).toBe(" 1.42E+01");
		expect(document.body.textContent).toContain("650.0 s");
	});

	it("修订切换时丢弃旧文件响应并区分无权、无记录和摘要变化", async () => {
		let finish!: (data: typeof row) => void;
		vi.mocked(api.get)
			.mockReturnValueOnce(
				new Promise((resolve) => {
					finish = resolve;
				}),
			)
			.mockRejectedValueOnce({ response: { status: 403 } });
		await act(async () => root.render(<ResSourceLookup {...point} />));
		await click("查看原始值");
		await act(async () => root.render(<ResSourceLookup {...point} revisionId="r2" />));
		await click("查看原始值");
		await act(async () => finish(row));
		expect(document.body.textContent).not.toContain(row.raw);
		expect(document.body.textContent).toContain("无权查看");
		expect(qualityError({ response: { status: 404 } }, "")).toContain("未找到");
		expect(qualityError({ response: { status: 409 } }, "")).toContain("摘要");
		vi.mocked(api.get).mockResolvedValueOnce({ ...row, sourceLine: 7 });
		await expect(lookupSource(point)).rejects.toThrow("不匹配");
	});

	it("保存复核后显示服务器返回的操作者及说明", async () => {
		const review = { ...finding, decision: "ACKNOWLEDGED", comment: "已核对工况" };
		vi.mocked(api.get).mockResolvedValueOnce(report);
		vi.mocked(api.post).mockResolvedValueOnce({
			...review,
			id: 1,
			reviewedBy: "reviewer",
			reviewedAt: "2026-12-15T12:00:00Z",
		});
		await act(async () => root.render(<ResQualityPanelContent {...key} />));
		await click("复核");
		const input = document.querySelector("textarea");
		if (!input) throw new Error("复核说明未显示");
		await act(async () => {
			Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set?.call(input, review.comment);
			input.dispatchEvent(new Event("input", { bubbles: true }));
		});
		await click("保存复核");
		expect(api.post).toHaveBeenCalledWith({
			url: "/ingestion/wind/revisions/r1/reviews",
			params: { taskId: 1 },
			data: review,
		});
		expect(host.textContent).toContain("reviewer");
		expect(host.textContent).toContain(review.comment);
	});
});
