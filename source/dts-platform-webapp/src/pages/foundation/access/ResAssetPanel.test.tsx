// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import api from "@/api/apiClient";
import { useQualityMaintainerAccess } from "@/features/data-quality/useQualityAccess";
import { ResAssetPanel, ResModelSources } from "./ResAssetPanel";
import { resCatalog } from "./resCatalog";

vi.mock("@/api/apiClient", () => ({ default: { get: vi.fn() } }));
vi.mock("@/features/data-quality/useQualityAccess", () => ({ useQualityMaintainerAccess: vi.fn() }));
vi.mock("./ResQualityPanel", () => ({
	ResQualityPanelContent: ({ taskId, revisionId }: { taskId: number; revisionId: string }) => (
		<span>
			{taskId} · {revisionId}
		</span>
	),
}));
vi.mock("./ResAnalysisPanel", () => ({
	ResAnalysisPanel: ({ task }: { task: { sourceConfig: { _resCase: { caseId: string } } } }) => (
		<span>分析 {task.sourceConfig._resCase.caseId}</span>
	),
}));
vi.mock("./resCatalog", () => ({ resCatalog: { list: vi.fn() } }));

describe("项目专用表资产", () => {
	let root: Root;
	let host: HTMLDivElement;
	beforeEach(() => {
		vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
		vi.mocked(useQualityMaintainerAccess).mockReturnValue(true);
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
	it("无治理角色、未关联专表或切换到其他资产时不展示报告", async () => {
		vi.mocked(useQualityMaintainerAccess).mockReturnValueOnce(false);
		await act(async () => root.render(<ResAssetPanel assetId="a" />));
		expect(api.get).not.toHaveBeenCalled();
		vi.mocked(api.get).mockResolvedValueOnce({ sourceId: "source", table: "ods.series" }).mockResolvedValueOnce({});
		await act(async () => root.render(<ResAssetPanel assetId="b" />));
		expect(host.textContent).toContain("RES 有效算例");
		await act(async () => root.render(<ResAssetPanel assetId="c" />));
		expect(host.textContent).toBe("");
		expect(resCatalog.list).not.toHaveBeenCalled();
	});
	it("工作台只读取已绑定的有效来源，报告与分析使用同一算例", async () => {
		vi.mocked(api.get).mockResolvedValueOnce({ sourceId: "source", table: "ods.series" });
		vi.mocked(resCatalog.list).mockResolvedValueOnce([
			{
				taskId: 42,
				revisionId: "r2",
				caseKey: "case_A",
				version: 2,
				caseId: "a",
				condition: "",
				rows: 2,
				fileName: "a.RES",
				startTime: "1",
				endTime: "1.1",
				annotations: {},
				segments: [],
				templateVersion: "RES-01",
				dictionaryVersion: "v1",
			},
		]);
		const source = {
			bindingId: "binding",
			sourceType: "CATALOG_TABLE",
			locator: { assetId: "table" },
			confirmationStatus: "CONFIRMED",
			resolutionStatus: "AVAILABLE",
			freshness: "CURRENT",
		} as const;
		await act(async () =>
			root.render(
				<ResModelSources
					sources={[source, { ...source, bindingId: "other" }, { ...source, bindingId: "old", freshness: "STALE" }]}
					bindings={[{ sourceBindingId: "binding" }, { sourceBindingId: "old" }]}
				/>,
			),
		);
		expect(api.get).toHaveBeenCalledTimes(1);
		expect(api.get).toHaveBeenCalledWith({ url: "/ingestion/wind/asset-target", params: { tableId: "table" } });
		await act(async () => host.querySelector<HTMLElement>(".ant-collapse-header")?.click());
		expect(resCatalog.list).toHaveBeenCalledWith("source", "ods.series");
		expect(host.textContent).toContain("42 · r2");
		await act(async () => host.querySelectorAll<HTMLElement>("[role=tab]")[1]?.click());
		expect(host.textContent).toContain("分析 a");
	});
});
