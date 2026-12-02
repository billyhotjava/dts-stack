// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { BatchEligibilityResult } from "./modelCatalogBatchEligibility";
import { ModelWorkbenchBatchModal } from "./ModelWorkbenchBatchModal";

const mocks = vi.hoisted(() => ({
	previewModelDeletion: vi.fn(),
	deleteModelSpec: vi.fn(),
	publishReleaseCandidate: vi.fn(),
	retryReleaseCandidateRegistration: vi.fn(),
	getModelDeliveryStatus: vi.fn(),
}));

vi.mock("@/api/modelSpecApi", async (original) => ({
	...(await original<typeof import("@/api/modelSpecApi")>()),
	previewModelDeletion: mocks.previewModelDeletion,
	deleteModelSpec: mocks.deleteModelSpec,
	publishReleaseCandidate: mocks.publishReleaseCandidate,
	retryReleaseCandidateRegistration: mocks.retryReleaseCandidateRegistration,
}));

vi.mock("@/api/modelDeliveryStatusApi", async (original) => ({
	...(await original<typeof import("@/api/modelDeliveryStatusApi")>()),
	getModelDeliveryStatus: mocks.getModelDeliveryStatus,
}));

let container: HTMLDivElement;
let root: Root;

const makeModel = (id: string, name: string, patch: Partial<ModelSpecView> = {}): ModelSpecView =>
	({
		id,
		name,
		planId: "plan-1",
		domainId: "domain-1",
		modelType: "FACT",
		layer: "DWD",
		status: "DRAFT",
		revision: 2,
		checksum: `chk-${id}`,
		compatibilityMode: "CANONICAL",
		contractVersion: 2,
		dependsOn: [],
		dimensionRefs: [],
		implementationPolicy: { physicalName: `dwd_${id}`, loadStrategy: "FULL", partitionFields: [] },
		...patch,
	}) as ModelSpecView;

const findButton = (text: string) =>
	Array.from(document.body.querySelectorAll<HTMLButtonElement>("button")).find((button) =>
		button.textContent?.replace(/\s+/g, "").includes(text.replace(/\s+/g, "")),
	);

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	mocks.previewModelDeletion.mockReset();
	mocks.deleteModelSpec.mockReset();
	mocks.publishReleaseCandidate.mockReset();
	mocks.retryReleaseCandidateRegistration.mockReset();
	mocks.getModelDeliveryStatus.mockReset();
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

describe("ModelWorkbenchBatchModal", () => {
	it("shows executable/skipped breakdown and confirms batch structure deployment", async () => {
		const m1 = makeModel("m1", "订单明细");
		const m2 = makeModel("m2", "跨部门模型", { planId: "plan-2" });
		const onConfirmDeploy = vi.fn();
		const eligibility: BatchEligibilityResult = {
			action: "deploy",
			totalSelected: 2,
			eligible: [m1],
			skipped: [{ model: m2, code: "CROSS_DEPARTMENT", reason: "属于「信息部」，批量部署仅支持同一部门/规划" }],
			targetPlanId: "plan-1",
		};

		await act(async () =>
			root.render(
				<ModelWorkbenchBatchModal
					eligibility={eligibility}
					onClose={vi.fn()}
					onCompleted={vi.fn()}
					onConfirmDeploy={onConfirmDeploy}
				/>,
			),
		);

		expect(document.body.textContent).toContain("已选 2 个模型，可执行 1 个，跳过 1 个");
		expect(document.body.textContent).toContain("订单明细");
		expect(document.body.textContent).toContain("跨部门模型");
		expect(document.body.textContent).toContain("属于「信息部」");

		await act(async () => findButton("确认进入结构部署（1）")?.click());
		expect(onConfirmDeploy).toHaveBeenCalledWith([m1]);
	});

	it("executes batch delete item-by-item with CAS token, preserves succeeded items on partial failure, and never silently retries", async () => {
		const upstream = makeModel("up", "上游模型");
		const downstream = makeModel("down", "下游模型", { dependsOn: [{ modelSpecId: "up", revision: 2 }] });
		const running = makeModel("run", "运行中模型");
		const skipped = makeModel("ro", "只读模型", { compatibilityMode: "LEGACY_READONLY" as never });

		mocks.previewModelDeletion.mockResolvedValue({ modelCount: 3, taskCount: 2, runCount: 5 });
		mocks.deleteModelSpec.mockImplementation(async ({ id }: { id: string }) => {
			if (id === "run") {
				throw { response: { status: 409, data: { errorCode: "MODEL_SPEC_DELETE_RUNNING" } } };
			}
		});

		const onCompleted = vi.fn();
		const eligibility: BatchEligibilityResult = {
			action: "delete",
			totalSelected: 4,
			eligible: [upstream, downstream, running],
			skipped: [{ model: skipped, code: "LEGACY_READONLY", reason: "历史只读模型暂不支持直接删除" }],
			targetPlanId: null,
		};

		await act(async () =>
			root.render(
				<ModelWorkbenchBatchModal
					eligibility={eligibility}
					onClose={vi.fn()}
					onCompleted={onCompleted}
					onConfirmDeploy={vi.fn()}
				/>,
			),
		);
		await act(async () => Promise.resolve());

		expect(mocks.previewModelDeletion).toHaveBeenCalledWith(["up", "down", "run"]);
		expect(document.body.textContent).toContain("2 个加工任务和 5 条加工运行记录");
		expect(document.body.textContent).toContain("数仓物理表和数据保留");

		await act(async () => findButton("确认永久删除（3）")?.click());

		// Called exactly once per eligible item (no silent retry) and downstream before upstream.
		expect(mocks.deleteModelSpec).toHaveBeenCalledTimes(3);
		const callOrder = mocks.deleteModelSpec.mock.calls.map((call) => call[0].id);
		expect(callOrder.indexOf("down")).toBeLessThan(callOrder.indexOf("up"));
		expect(mocks.deleteModelSpec).toHaveBeenCalledWith({ id: "down", revision: 2, checksum: "chk-down" });

		expect(onCompleted).toHaveBeenCalledWith({
			action: "delete",
			succeededIds: expect.arrayContaining(["down", "up"]),
			failedIds: ["run"],
		});
		expect(document.body.textContent).toContain("成功 2 个，失败 1 个，跳过 1 个");
		expect(document.body.textContent).toContain("相关任务正在运行或等待派发");
		expect(document.body.textContent).toContain("历史只读模型暂不支持直接删除");
	});

	it("executes batch version publish item-by-item using delivery status and candidate CAS token", async () => {
		const m1 = makeModel("pub-ok", "可发布模型");
		const m2 = makeModel("pub-blocked", "待审核模型");
		mocks.getModelDeliveryStatus.mockImplementation(async (id: string) => {
			if (id === "pub-ok") {
				return {
					candidate: { id: "cand-1", version: 4, status: "APPROVED", matchesCurrentModel: true },
					actions: [{ code: "PUBLISH", enabled: true }],
				};
			}
			return {
				candidate: { id: "cand-2", version: 1, status: "REVIEW_PENDING", matchesCurrentModel: true },
				actions: [{ code: "APPROVE", enabled: false }],
			};
		});
		mocks.publishReleaseCandidate.mockResolvedValue({ candidate: { id: "cand-1", status: "PUBLISHED" } });

		const onCompleted = vi.fn();
		const eligibility: BatchEligibilityResult = {
			action: "publish",
			totalSelected: 2,
			eligible: [m1, m2],
			skipped: [],
			targetPlanId: null,
		};

		await act(async () =>
			root.render(
				<ModelWorkbenchBatchModal
					eligibility={eligibility}
					onClose={vi.fn()}
					onCompleted={onCompleted}
					onConfirmDeploy={vi.fn()}
				/>,
			),
		);

		await act(async () => findButton("确认批量发布（2）")?.click());

		expect(mocks.publishReleaseCandidate).toHaveBeenCalledTimes(1);
		expect(mocks.publishReleaseCandidate).toHaveBeenCalledWith(
			"plan-1",
			{ id: "cand-1", version: 4 },
			expect.any(String),
			"工作台批量发布版本",
		);
		expect(onCompleted).toHaveBeenCalledWith({
			action: "publish",
			succeededIds: ["pub-ok"],
			failedIds: ["pub-blocked"],
		});
		expect(document.body.textContent).toContain("成功 1 个，失败 1 个，跳过 0 个");
		expect(document.body.textContent).toContain("版本 V2 已发布");
		expect(document.body.textContent).toContain("尚不满足直接发布条件");
	});

	it("marks PARTIAL publish results as retryable failures, keeps them selected, and retries via /publication/retry", async () => {
		const mPartial = makeModel("pub-partial", "部分发布模型");
		let deliveryCall = 0;
		mocks.getModelDeliveryStatus.mockImplementation(async () => {
			deliveryCall += 1;
			if (deliveryCall === 1) {
				return {
					candidate: { id: "cand-p1", version: 3, status: "APPROVED", matchesCurrentModel: true },
					actions: [{ code: "PUBLISH", enabled: true, expectedVersion: 3 }],
				};
			}
			return {
				candidate: { id: "cand-p1", version: 4, status: "PARTIAL", matchesCurrentModel: true },
				actions: [{ code: "RETRY_PUBLICATION", enabled: true, expectedVersion: 4 }],
			};
		});
		mocks.publishReleaseCandidate.mockResolvedValue({
			candidate: { id: "cand-p1", version: 4, status: "PARTIAL" },
		});
		mocks.retryReleaseCandidateRegistration.mockResolvedValue({
			candidate: { id: "cand-p1", version: 5, status: "PUBLISHED" },
		});

		const onCompleted = vi.fn();
		const eligibility: BatchEligibilityResult = {
			action: "publish",
			totalSelected: 1,
			eligible: [mPartial],
			skipped: [],
			targetPlanId: null,
		};

		await act(async () =>
			root.render(
				<ModelWorkbenchBatchModal
					eligibility={eligibility}
					onClose={vi.fn()}
					onCompleted={onCompleted}
					onConfirmDeploy={vi.fn()}
				/>,
			),
		);

		await act(async () => findButton("确认批量发布（1）")?.click());

		expect(mocks.publishReleaseCandidate).toHaveBeenCalledTimes(1);
		expect(mocks.retryReleaseCandidateRegistration).not.toHaveBeenCalled();
		expect(onCompleted).toHaveBeenLastCalledWith({
			action: "publish",
			succeededIds: [],
			failedIds: ["pub-partial"],
		});
		expect(document.body.textContent).toContain("部分成功（待重试）");
		expect(document.body.textContent).not.toContain("版本 V2 已发布");

		const retryButton = findButton("重试未完成项（1）");
		expect(retryButton).toBeTruthy();
		expect(retryButton?.disabled).toBe(false);

		await act(async () => retryButton?.click());

		expect(mocks.publishReleaseCandidate).toHaveBeenCalledTimes(1);
		expect(mocks.retryReleaseCandidateRegistration).toHaveBeenCalledTimes(1);
		expect(mocks.retryReleaseCandidateRegistration).toHaveBeenCalledWith(
			"plan-1",
			{ id: "cand-p1", version: 4 },
			expect.any(String),
			"工作台批量重试发布",
		);
		expect(onCompleted).toHaveBeenLastCalledWith({
			action: "publish",
			succeededIds: ["pub-partial"],
			failedIds: [],
		});
		expect(document.body.textContent).toContain("版本 V2 已重试并发布");
	});

	it("disables permanent batch delete confirmation while preview is loading or failed, and enables only after preview succeeds", async () => {
		const m1 = makeModel("del-1", "待删模型");
		let rejectPreview!: (err: unknown) => void;
		mocks.previewModelDeletion.mockImplementationOnce(
			() =>
				new Promise((_resolve, reject) => {
					rejectPreview = reject;
				}),
		);

		const eligibility: BatchEligibilityResult = {
			action: "delete",
			totalSelected: 1,
			eligible: [m1],
			skipped: [],
			targetPlanId: null,
		};

		await act(async () =>
			root.render(
				<ModelWorkbenchBatchModal
					eligibility={eligibility}
					onClose={vi.fn()}
					onCompleted={vi.fn()}
					onConfirmDeploy={vi.fn()}
				/>,
			),
		);

		// While preview is loading, confirm button must be disabled.
		const loadingConfirmBtn = findButton("预检中");
		expect(loadingConfirmBtn).toBeTruthy();
		expect(loadingConfirmBtn?.disabled).toBe(true);

		// When preview fails, confirm button stays disabled and retry preview is available.
		await act(async () => {
			rejectPreview(new Error("network down"));
			await Promise.resolve();
		});

		const failedConfirmBtn = findButton("确认永久删除（1）");
		expect(failedConfirmBtn).toBeTruthy();
		expect(failedConfirmBtn?.disabled).toBe(true);
		await act(async () => failedConfirmBtn?.click());
		expect(mocks.deleteModelSpec).not.toHaveBeenCalled();
		expect(document.body.textContent).toContain("预检失败");

		// Retrying preview and getting valid impact counts enables confirmation.
		mocks.previewModelDeletion.mockResolvedValueOnce({ modelCount: 1, taskCount: 3, runCount: 9 });
		await act(async () => findButton("重新预检")?.click());
		await act(async () => Promise.resolve());

		expect(document.body.textContent).toContain("3 个加工任务和 9 条加工运行记录");
		const enabledConfirmBtn = findButton("确认永久删除（1）");
		expect(enabledConfirmBtn?.disabled).toBe(false);
	});
});
