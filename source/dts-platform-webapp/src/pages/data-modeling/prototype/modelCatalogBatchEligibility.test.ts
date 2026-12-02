import { describe, expect, it } from "vitest";
import type { ModelWorkbenchSummary } from "@/api/modelDeliveryStatusApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import {
	compareCatalogEntriesBySort,
	evaluateBatchActionEligibility,
	formatBatchSkippedTooltip,
	formatCatalogUpdatedAt,
	getModelCheckboxState,
	MAX_BATCH_SELECTION,
	orderModelsForDeletion,
} from "./modelCatalogBatchEligibility";

const makeModel = (patch: Partial<ModelSpecView> & { id: string; name: string }): ModelSpecView =>
	({
		planId: "plan-1",
		domainId: "domain-1",
		modelType: "FACT",
		layer: "DWD",
		status: "DRAFT",
		revision: 1,
		checksum: `chk-${patch.id}`,
		compatibilityMode: "CANONICAL",
		contractVersion: 2,
		dependsOn: [],
		dimensionRefs: [],
		createdAt: "2026-11-01T00:00:00Z",
		updatedAt: "2026-11-10T08:00:00Z",
		...patch,
	}) as ModelSpecView;

const summaryWithState = (
	id: string,
	state: "NOT_READY" | "PROCESSING" | "READY" | "NEEDS_ATTENTION",
	readState: "OK" | "FAILED" = "OK",
): ModelWorkbenchSummary => ({
	modelSpecId: id,
	modelRevision: 1,
	modelChecksum: `chk-${id}`,
	readState,
	reasonCode: readState === "FAILED" ? "ERR" : null,
	build: null,
	publishedReadState: "OK",
	published: null,
	waitingFor: [],
	progress:
		readState === "FAILED"
			? null
			: {
					state,
					reasonCode: "TEST",
					message: state,
					taskId: null,
					executionId: null,
					upstreams: [],
					observedAt: null,
				},
});

const baseContext = {
	canMaintain: true,
	canReleaseModels: true,
	canEdit: () => true,
	departmentLabel: (planId: string) => (planId === "plan-1" ? "规划部" : planId === "plan-2" ? "信息部" : "未归属规划"),
};

describe("modelCatalogBatchEligibility", () => {
	it("formats updatedAt and sorts entries by updatedAt desc/asc and name asc/desc", () => {
		expect(formatCatalogUpdatedAt(null)).toBe("—");
		expect(formatCatalogUpdatedAt("2026-11-18T09:05:00Z")).toMatch(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/);

		const rows = [
			{ id: "1", name: "Beta", updatedAt: "2026-11-10T00:00:00Z" },
			{ id: "2", name: "Alpha", updatedAt: null },
			{ id: "3", name: "Gamma", updatedAt: "2026-11-20T00:00:00Z" },
		];
		expect([...rows].sort((a, b) => compareCatalogEntriesBySort(a, b, "updatedAt,desc")).map((r) => r.id)).toEqual([
			"3",
			"1",
			"2",
		]);
		expect([...rows].sort((a, b) => compareCatalogEntriesBySort(a, b, "updatedAt,asc")).map((r) => r.id)).toEqual([
			"1",
			"3",
			"2",
		]);
		expect([...rows].sort((a, b) => compareCatalogEntriesBySort(a, b, "name,asc")).map((r) => r.id)).toEqual([
			"2",
			"1",
			"3",
		]);
		expect([...rows].sort((a, b) => compareCatalogEntriesBySort(a, b, "name,desc")).map((r) => r.id)).toEqual([
			"3",
			"1",
			"2",
		]);
	});

	it("evaluates checkbox eligibility per permissions, CANONICAL mode, cross-department, and 100 limit", () => {
		const m1 = makeModel({ id: "m1", name: "模型1", planId: "plan-1" });
		const m2 = makeModel({ id: "m2", name: "模型2", planId: "plan-2" });
		const legacy = makeModel({ id: "m3", name: "旧模型", compatibilityMode: "LEGACY_READONLY" as never });

		expect(getModelCheckboxState(null, new Set(), baseContext).selectable).toBe(false);
		expect(getModelCheckboxState(legacy, new Set(), baseContext).selectable).toBe(false);
		expect(getModelCheckboxState(m1, new Set(), { ...baseContext, canMaintain: false }).selectable).toBe(false);
		expect(getModelCheckboxState(m1, new Set(), { ...baseContext, canEdit: () => false }).selectable).toBe(false);
		// Cross-department models remain selectable so batch-delete can span departments.
		expect(getModelCheckboxState(m2, new Set(["m1"]), baseContext)).toEqual({ selectable: true, disabled: false });

		const fullSelection = new Set(Array.from({ length: MAX_BATCH_SELECTION }, (_, i) => `id-${i}`));
		const atCap = getModelCheckboxState(m1, fullSelection, baseContext);
		expect(atCap.selectable).toBe(true);
		expect(atCap.disabled).toBe(true);
		expect(atCap.reason).toContain("100");
	});

	it("allows cross-department batch delete while skipping cross-department models in batch deploy", () => {
		const deptA = makeModel({ id: "a", name: "规划部模型", planId: "plan-1", status: "DRAFT" });
		const deptB = makeModel({ id: "b", name: "信息部模型", planId: "plan-2", status: "PUBLISHED" });
		const unplanned = makeModel({ id: "c", name: "无规划草稿", planId: null as never });

		const deleteRes = evaluateBatchActionEligibility("delete", [deptA, deptB, unplanned], baseContext);
		expect(deleteRes.eligible.map((m) => m.id)).toEqual(["a", "b", "c"]);
		expect(deleteRes.skipped).toHaveLength(0);

		const deployRes = evaluateBatchActionEligibility("deploy", [deptA, deptB, unplanned], baseContext);
		expect(deployRes.eligible.map((m) => m.id)).toEqual(["a"]);
		expect(deployRes.skipped.map((s) => s.code)).toEqual(["CROSS_DEPARTMENT", "PLAN_REQUIRED"]);
		expect(deployRes.skipped[0].reason).toContain("信息部");
		expect(formatBatchSkippedTooltip(deployRes)).toContain("跳过 2 个");
	});

	it("restricts deploy and publish when actor lacks release duty, while keeping delete enabled", () => {
		const m1 = makeModel({ id: "m1", name: "草稿模型" });
		const noReleaseCtx = { ...baseContext, canReleaseModels: false };

		const del = evaluateBatchActionEligibility("delete", [m1], noReleaseCtx);
		const deploy = evaluateBatchActionEligibility("deploy", [m1], noReleaseCtx);
		const publish = evaluateBatchActionEligibility("publish", [m1], noReleaseCtx);

		expect(del.eligible).toHaveLength(1);
		expect(deploy.eligible).toHaveLength(0);
		expect(deploy.skipped[0].code).toBe("NO_RELEASE_PERMISSION");
		expect(publish.eligible).toHaveLength(0);
		expect(publish.skipped[0].code).toBe("NO_RELEASE_PERMISSION");
	});

	it("evaluates batch publish eligibility against backend 4-state summaries", () => {
		const ready = makeModel({ id: "m-ready", name: "已就绪模型" });
		const building = makeModel({ id: "m-building", name: "构建中模型" });
		const failed = makeModel({ id: "m-failed", name: "构建失败模型" });
		const draft = makeModel({ id: "m-draft", name: "未构建模型" });
		const unreadable = makeModel({ id: "m-err", name: "读取失败模型" });

		const summaryByModel = new Map<string, ModelWorkbenchSummary>([
			[ready.id, summaryWithState(ready.id, "READY")],
			[building.id, summaryWithState(building.id, "PROCESSING")],
			[failed.id, summaryWithState(failed.id, "NEEDS_ATTENTION")],
			[draft.id, summaryWithState(draft.id, "NOT_READY")],
			[unreadable.id, summaryWithState(unreadable.id, "READY", "FAILED")],
		]);

		const res = evaluateBatchActionEligibility(
			"publish",
			[ready, building, failed, draft, unreadable],
			{ ...baseContext, summaryByModel },
		);

		expect(res.eligible.map((m) => m.id)).toEqual(["m-ready"]);
		expect(res.skipped.map((s) => `${s.model.id}:${s.code}`)).toEqual([
			"m-building:BUILD_IN_PROGRESS",
			"m-failed:BUILD_FAILED",
			"m-draft:STRUCTURE_NOT_READY",
			"m-err:SUMMARY_UNAVAILABLE",
		]);
	});

	it("marks cross-page selected models without loaded readiness summaries as pending verification instead of eligible", () => {
		const currentPageReady = makeModel({ id: "m-page1", name: "当前页已就绪模型" });
		const otherPageUnloaded = makeModel({ id: "m-page2", name: "跨页未加载摘要模型" });
		const summaryWithoutProgress: ModelWorkbenchSummary = {
			...summaryWithState("m-null-progress", "READY"),
			progress: null,
		};
		const nullProgressModel = makeModel({ id: "m-null-progress", name: "缺少进度摘要模型" });

		const summaryByModel = new Map<string, ModelWorkbenchSummary>([
			[currentPageReady.id, summaryWithState(currentPageReady.id, "READY")],
			[nullProgressModel.id, summaryWithoutProgress],
		]);

		const res = evaluateBatchActionEligibility(
			"publish",
			[currentPageReady, otherPageUnloaded, nullProgressModel],
			{ ...baseContext, summaryByModel },
		);

		expect(res.eligible.map((m) => m.id)).toEqual(["m-page1"]);
		expect(res.skipped.map((s) => `${s.model.id}:${s.code}`)).toEqual([
			"m-page2:SUMMARY_PENDING",
			"m-null-progress:SUMMARY_PENDING",
		]);
		expect(res.skipped[0].reason).toContain("待核查");
	});

	it("orders downstream dependents before upstream dependencies for batch deletion", () => {
		const ods = makeModel({ id: "ods", name: "贴源表" });
		const dim = makeModel({ id: "dim", name: "维度表" });
		const dwd = makeModel({
			id: "dwd",
			name: "明细表",
			dependsOn: [{ modelSpecId: "ods", revision: 1 }],
			dimensionRefs: [{ modelSpecId: "dim", revision: 1 }],
		});
		const dws = makeModel({
			id: "dws",
			name: "汇总表",
			dependsOn: [{ modelSpecId: "dwd", revision: 1 }],
		});

		const ordered = orderModelsForDeletion([ods, dim, dwd, dws]);
		const ids = ordered.map((m) => m.id);
		expect(ids.indexOf("dws")).toBeLessThan(ids.indexOf("dwd"));
		expect(ids.indexOf("dwd")).toBeLessThan(ids.indexOf("ods"));
		expect(ids.indexOf("dwd")).toBeLessThan(ids.indexOf("dim"));
	});
});
