// @vitest-environment jsdom
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { HttpError, type ScreenLatestImport } from "../../../api/analyticsApi";
import { normalizeScreenConfig } from "../screenSpec";
import type { ScreenConfig } from "../types";
import { describeImportClassification, importErrorOf, useImportNewRevision } from "./useImportNewRevision";

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });

const R3 = {
	id: "gpmc-eqp-tracking",
	name: "设备跟踪",
	components: [
		{
			id: "g",
			type: "title",
			name: "甘特",
			x: 0,
			y: 330,
			width: 100,
			height: 40,
			zIndex: 1,
			locked: false,
			visible: true,
			config: { text: "旧" },
		},
	],
};
const R4 = { ...R3, components: [{ ...R3.components[0], config: { text: "新" } }] };

/** The editor's draft is always normalized: r3 with the gantt moved on site. */
function local(): ScreenConfig {
	return normalizeScreenConfig(
		{
			...R3,
			updatedAt: "2026-10-28T08:00:00.123456Z",
			classification: "INTERNAL",
			components: [{ ...R3.components[0], y: 300 }],
		},
		{ id: "3" },
	).config;
}

const file = (name: string, value: unknown) => new File([JSON.stringify(value)], name, { type: "application/json" });
const latest = (patch: Partial<ScreenLatestImport> = {}): ScreenLatestImport => ({
	id: 12,
	screenId: 3,
	fileName: "r3.json",
	revision: "r3",
	packageSha256: "x".repeat(64),
	baseSource: "create",
	importedAt: "2026-10-26T05:20:00Z",
	importedBy: { id: 5, name: "张三" },
	packageAvailable: true,
	revertible: false,
	packageText: JSON.stringify(R3),
	...patch,
});

let root: Root;
let flow: ReturnType<typeof useImportNewRevision>;
const api = { getLatestScreenImport: vi.fn(), mergeScreenImport: vi.fn() };
const onMerged = vi.fn();

function Harness() {
	flow = useImportNewRevision({ screenId: "3", getLocal: local, onMerged, api: api as never });
	return null;
}

beforeEach(() => {
	api.getLatestScreenImport.mockReset();
	api.mergeScreenImport.mockReset();
	onMerged.mockReset();
	root = createRoot(document.createElement("div"));
	act(() => root.render(createElement(Harness)));
	act(() => flow.open());
});

afterEach(() => act(() => root.unmount()));

async function choose(value: unknown, name = "r4.json") {
	await act(async () => {
		await flow.chooseFile(file(name, value));
	});
}

describe("useImportNewRevision", () => {
	it("merges against the stored base and keeps the on-site change", async () => {
		api.getLatestScreenImport.mockResolvedValue(latest());
		await choose(R4);

		expect(flow.stage).toBe("reviewing");
		expect(flow.baseInfo).toMatchObject({ source: "stored", importId: 12, revision: "r3", importedBy: "张三" });
		expect(flow.result?.hasBase).toBe(true);
		expect(flow.result?.counts).toMatchObject({ takeIncoming: 1, keepLocal: 1, conflicts: 0 });
	});

	it("falls back to a two-way comparison without a record or when its file was cleared", async () => {
		api.getLatestScreenImport.mockRejectedValue(new HttpError(404, "none", "{}", undefined, "NO_IMPORT"));
		await choose(R4);
		expect(flow.baseInfo).toMatchObject({ source: "none", missing: "none" });
		expect(flow.result?.hasBase).toBe(false);

		act(() => flow.open());
		api.getLatestScreenImport.mockResolvedValue(latest({ packageAvailable: false, packageText: null }));
		await choose(R4);
		expect(flow.baseInfo).toMatchObject({ source: "none", missing: "cleared", revision: "r3" });

		await act(async () => {
			await flow.changeBase(file("r3.json", R3));
		});
		expect(flow.baseInfo).toMatchObject({ source: "file", fileName: "r3.json" });
		expect(flow.result?.hasBase).toBe(true);
	});

	it("stops on a file that does not parse or validate", async () => {
		await act(async () => {
			await flow.chooseFile(new File(["{oops"], "bad.json", { type: "application/json" }));
		});
		expect(flow.stage).toBe("picking");
		expect(flow.error?.message).toContain("不是有效");
		expect(api.getLatestScreenImport).not.toHaveBeenCalled();
	});

	it("saves the merged draft with the base, the expected time and no classification", async () => {
		api.getLatestScreenImport.mockResolvedValue(latest());
		const saved = { import: { id: 13 }, screen: { id: 3 } };
		api.mergeScreenImport.mockResolvedValue(saved);
		await choose({ ...R4, classification: "SECRET" });
		await act(async () => {
			await flow.confirm({});
		});

		const [screenId, request] = api.mergeScreenImport.mock.calls[0];
		expect(screenId).toBe("3");
		expect(request).toMatchObject({
			fileName: "r4.json",
			baseSource: "stored",
			baseImportId: 12,
			expectedUpdatedAt: "2026-10-28T08:00:00.123456Z",
		});
		expect(JSON.parse(request.packageText).classification).toBe("SECRET");
		expect(request.mergedConfig).not.toHaveProperty("classification");
		expect(request.mergedConfig.components[0]).toMatchObject({ y: 300, config: { text: "新" } });
		expect(onMerged).toHaveBeenCalledWith(saved);
		expect(flow.stage).toBe("closed");
	});

	it("keeps the drawer open with a reload hint when the screen changed", async () => {
		api.getLatestScreenImport.mockResolvedValue(latest());
		api.mergeScreenImport.mockRejectedValue(new HttpError(409, "changed", "{}", undefined, "SCREEN_CHANGED"));
		await choose(R4);
		await act(async () => {
			await flow.confirm({});
		});
		expect(flow.stage).toBe("reviewing");
		expect(flow.error).toMatchObject({ code: "SCREEN_CHANGED", reload: true });
		expect(onMerged).not.toHaveBeenCalled();
	});
});

describe("import messages", () => {
	it("explains every refusal", () => {
		expect(importErrorOf(new HttpError(409, "", "{}", undefined, "BASE_CHANGED")).message).toContain(
			"有人刚导入过新版",
		);
		expect(
			importErrorOf(
				new HttpError(409, "", JSON.stringify({ lock: { ownerName: "李四" } }), undefined, "SCREEN_EDIT_LOCKED"),
			).message,
		).toBe("当前由 李四 持有编辑锁，请稍后重试");
		expect(importErrorOf(new HttpError(413, "", "{}", undefined, "PACKAGE_TOO_LARGE")).message).toContain("2 MB");
		expect(importErrorOf(new TypeError("Failed to fetch")).message).toBe("Failed to fetch");
	});

	it("words the classification line of the success notice", () => {
		expect(
			describeImportClassification({ status: "OK", effectiveBefore: "INTERNAL", effectiveAfter: "INTERNAL" }).text,
		).toBe("实际密级：内部（未变）");
		expect(
			describeImportClassification({ status: "OK", effectiveBefore: "INTERNAL", effectiveAfter: "CONFIDENTIAL" }).text,
		).toBe("实际密级：内部 → 机密（按新的数据来源重新计算）");
		const blocked = describeImportClassification({ status: "BLOCKED_UNRESOLVED", reason: "未绑定数据库" });
		expect(blocked).toEqual({ text: "密级未能确定：未绑定数据库，导出已暂停，请补全数据来源", blocked: true });
	});
});
