// @vitest-environment jsdom

import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ModelDeliveryStatus } from "@/api/modelDeliveryStatusApi";
import type {
	MaterializationPlanPreview,
	ModelSpecStageGate,
	PlanExecutionWorkspace,
	ReleaseCandidate,
	ReleaseCandidateWorkbench,
} from "@/api/modelSpecApi";
import type { ModelImplementationView } from "@/features/modeling/contracts/modelImplementationContract";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { AdvancedDbtWorkspace } from "./AdvancedDbtWorkspace";
import { ModelPublishDialog } from "./ModelPublishDialog";
import { ModelWorkbenchDialog } from "./ModelWorkbenchDialog";

// DbtCodeEditor 经 configureMonaco 运行时引入 monaco-editor，而该包只有 module 字段、
// 没有 main/exports，vitest 的 node 解析会失败。本用例考的是草稿生命周期锁定，
// 与编辑器内部无关，直接桩掉这个惰性加载的组件。
vi.mock("./DbtCodeEditor", () => ({
	// 用一个等价可观测的 textarea 顶替 Monaco：保留 aria-label 与只读态，
	// 这样“已提交草稿不可再编辑”的断言依然成立。
	DbtCodeEditor: ({ path, content, readOnly }: { path: string; content: string; readOnly: boolean }) => (
		<textarea aria-label={`编辑 ${path}`} disabled={readOnly} readOnly={readOnly} value={content} onChange={() => {}} />
	),
	dbtEditorLanguage: "sql",
	isDbtSaveShortcut: () => false,
}));

beforeAll(() => {
	if (!window.matchMedia) {
		Object.defineProperty(window, "matchMedia", {
			writable: true,
			value: (query: string) => ({
				matches: false,
				media: query,
				onchange: null,
				addListener: () => {},
				removeListener: () => {},
				addEventListener: () => {},
				removeEventListener: () => {},
				dispatchEvent: () => false,
			}),
		});
	}
});

const apiMocks = vi.hoisted(() => ({
	abandonBuild: vi.fn(),
	cancelCandidate: vi.fn(),
	createCandidate: vi.fn(),
	createReplacementCandidate: vi.fn(),
	getExecutionWorkspace: vi.fn(),
	getModelSpec: vi.fn(),
	getMaterializationStatuses: vi.fn(),
	getServingSyncStatuses: vi.fn(),
	previewMaterializationPlan: vi.fn(),
	repairExecutionBinding: vi.fn(),
	runExecutionNow: vi.fn(),
	getWorkbench: vi.fn(),
	lockCandidate: vi.fn(),
	runQualityCandidate: vi.fn(),
	rerunGovernanceQuality: vi.fn(),
	submitReviewCandidate: vi.fn(),
	approveCandidate: vi.fn(),
	rejectCandidate: vi.fn(),
	publishCandidate: vi.fn(),
	retryRegistrationCandidate: vi.fn(),
	rollbackCandidate: vi.fn(),
	refreshCandidate: vi.fn(),
	retryCandidate: vi.fn(),
	rematerializeCandidate: vi.fn(),
	startBuildIntent: vi.fn(),
	startPublicationIntent: vi.fn(),
	getStageGates: vi.fn(),
	getLifecycle: vi.fn(),
	getDeliveryStatus: vi.fn(),
	getBuildStatus: vi.fn(),
	getBuildWorkspace: vi.fn(),
	compileLifecycle: vi.fn(),
	getRepresentation: vi.fn(),
	createDbtDraft: vi.fn(),
	saveDbtFiles: vi.fn(),
	validateDbtDraft: vi.fn(),
	commitDbtDraft: vi.fn(),
}));

vi.mock("@/api/modelSpecApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelSpecApi")>()),
	abandonReleaseCandidateBuild: apiMocks.abandonBuild,
	cancelReleaseCandidate: apiMocks.cancelCandidate,
	createReleaseCandidate: apiMocks.createCandidate,
	createReplacementReleaseCandidate: apiMocks.createReplacementCandidate,
	getPlanExecutionWorkspace: apiMocks.getExecutionWorkspace,
	getModelSpec: apiMocks.getModelSpec,
	getModelMaterializationStatuses: apiMocks.getMaterializationStatuses,
	getModelServingSyncStatuses: apiMocks.getServingSyncStatuses,
	previewMaterializationPlan: apiMocks.previewMaterializationPlan,
	repairPlanExecutionBinding: apiMocks.repairExecutionBinding,
	runPlanExecutionNow: apiMocks.runExecutionNow,
	getReleaseCandidateWorkbench: apiMocks.getWorkbench,
	getModelBuildWorkspace: apiMocks.getBuildWorkspace,
	lockReleaseCandidate: apiMocks.lockCandidate,
	runReleaseCandidateQuality: apiMocks.runQualityCandidate,
	rerunReleaseCandidateGovernanceQuality: apiMocks.rerunGovernanceQuality,
	submitReleaseCandidateReview: apiMocks.submitReviewCandidate,
	approveReleaseCandidateReview: apiMocks.approveCandidate,
	rejectReleaseCandidateReview: apiMocks.rejectCandidate,
	publishReleaseCandidate: apiMocks.publishCandidate,
	retryReleaseCandidateRegistration: apiMocks.retryRegistrationCandidate,
	rollbackReleaseCandidate: apiMocks.rollbackCandidate,
	refreshReleaseCandidate: apiMocks.refreshCandidate,
	retryReleaseCandidate: apiMocks.retryCandidate,
	rematerializeReleaseCandidate: apiMocks.rematerializeCandidate,
	startModelBuildIntent: apiMocks.startBuildIntent,
	startModelPublicationIntent: apiMocks.startPublicationIntent,
	getModelSpecStageGates: apiMocks.getStageGates,
	getModelLifecycle: apiMocks.getLifecycle,
	compileModelLifecycle: apiMocks.compileLifecycle,
}));

vi.mock("@/api/modelDeliveryStatusApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelDeliveryStatusApi")>()),
	getModelDeliveryStatus: apiMocks.getDeliveryStatus,
	getModelBuildStatus: apiMocks.getBuildStatus,
}));

vi.mock("@/api/modelRepresentationApi", () => ({ getModelRepresentation: apiMocks.getRepresentation }));

vi.mock("@/api/dbtImplementationDraftApi", () => ({
	commitDbtImplementationDraft: apiMocks.commitDbtDraft,
	createDbtImplementationDraft: apiMocks.createDbtDraft,
	saveDbtImplementationDraftFiles: apiMocks.saveDbtFiles,
	validateDbtImplementationDraft: apiMocks.validateDbtDraft,
}));

vi.mock("react-router", async (importOriginal) => ({
	...(await importOriginal<typeof import("react-router")>()),
	useNavigate: () => vi.fn(),
	Link: ({ to, children }: { to: string; children: ReactNode }) => <a href={to}>{children}</a>,
}));

const routerPush = vi.hoisted(() => vi.fn());
vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: routerPush }) }));

const model = {
	id: "10000000-0000-0000-0000-000000000001",
	planId: "20000000-0000-0000-0000-000000000001",
	name: "预算事实表",
	revision: 3,
	checksum: "model-checksum",
	contractVersion: 2,
	compatibilityMode: "CANONICAL",
	implementationMode: "DESIGNER_GENERATED",
	materialization: "table",
} as unknown as ModelSpecView;
const secondModel = {
	...model,
	id: "10000000-0000-0000-0000-000000000002",
	name: "预算科目维度表",
} as ModelSpecView;

const implementation = {
	id: "40000000-0000-0000-0000-000000000001",
	modelSpecId: model.id,
	planId: model.planId,
	revision: model.revision,
	modelChecksum: model.checksum,
	ownership: "DESIGNER_GENERATED",
	projectKey: "system-managed",
	dbtUniqueId: `model.${model.id}`,
	status: "ACTIVE",
	implementationRevision: 1,
	implementationChecksum: "implementation-checksum",
	inputMode: "GENERATED",
	inputs: [{ generatorType: "DATE_DIMENSION", config: {} }],
	fieldMappings: [],
	settings: { targetPhysicalName: "dim_budget_date", loadStrategy: "FULL", partitionFields: [] },
	materialization: "table",
} satisfies ModelImplementationView;

const candidate = (origin: ReleaseCandidate["origin"], status = "DRAFT"): ReleaseCandidate =>
	({
		id: "30000000-0000-0000-0000-000000000001",
		planId: model.planId,
		version: 4,
		origin,
		status,
		environment: "dev",
		entries: [{ modelSpecId: model.id, revision: model.revision, checksum: model.checksum }],
	}) as ReleaseCandidate;

const workspace = (
	allowedActions: ReleaseCandidateWorkbench["allowedActions"],
	current: ReleaseCandidate | null,
): ReleaseCandidateWorkbench =>
	({
		planId: model.planId,
		state: current ? "READY" : "EMPTY",
		candidate: current,
		allowedActions,
		evidence: [],
		entryEvidence: [],
		primaryBlocker: null,
		etag: null,
	}) as ReleaseCandidateWorkbench;

const deliveryStatusFor = (current: ReleaseCandidateWorkbench | null, selected = model, environment = "dev") =>
	({
		modelSpecId: selected.id,
		modelRevision: selected.revision,
		modelChecksum: selected.checksum,
		planId: selected.planId,
		environment: current?.candidate ? environment : null,
		candidate: current?.candidate
			? {
					id: current.candidate.id,
					version: current.candidate.version,
					status: current.candidate.status,
					matchesCurrentModel: true,
				}
			: null,
		workspace: current,
		steps: [],
		actions: [],
		wizard: [],
	}) as ModelDeliveryStatus;

const materializationPreview = (requestedModelSpecIds: string[]): MaterializationPlanPreview => ({
	planId: model.planId,
	environment: "dev",
	strategy: "WITH_MISSING_UPSTREAMS",
	planChecksum: "a".repeat(64),
	canStart: true,
	requestedModelSpecIds,
	orderedEntries: requestedModelSpecIds.map((modelSpecId, topologyLevel) => ({
		modelSpecId,
		modelName: modelSpecId === model.id ? model.name : secondModel.name,
		modelRevision: 3,
		modelChecksum: "b".repeat(64),
		implementationRevision: 1,
		implementationChecksum: "c".repeat(64),
		dependencyChecksum: "d".repeat(64),
		layer: "DWD",
		dependencyRole: "ROOT",
		topologyLevel,
		action: "BUILD",
		reasonCode: "REQUESTED_MODEL",
	})),
	blockers: [],
});

let container: HTMLDivElement;
let root: Root;

const flush = async () => {
	await act(async () => {
		await Promise.resolve();
		await Promise.resolve();
	});
};

const button = (label: string) => {
	const normalize = (text: string) => text.replace(/\s+/g, "");
	return Array.from(container.querySelectorAll("button")).find(
		(item) => normalize(item.textContent ?? "") === normalize(label),
	);
};

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	Object.values(apiMocks).forEach((mock) => mock.mockReset());
	apiMocks.getExecutionWorkspace.mockResolvedValue({
		planId: model.planId,
		state: "NOT_DEPLOYED",
		bindings: [],
	} satisfies PlanExecutionWorkspace);
	apiMocks.getMaterializationStatuses.mockResolvedValue([]);
	apiMocks.getDeliveryStatus.mockImplementation(async (id: string, environment?: string) => {
		const selected = id === secondModel.id ? secondModel : model;
		if (!environment) return deliveryStatusFor(null, selected);
		const current = await apiMocks.getWorkbench(model.planId);
		return deliveryStatusFor(current, selected, environment);
	});
    apiMocks.getBuildWorkspace.mockImplementation((...args) => apiMocks.getWorkbench(...args));
    apiMocks.getBuildStatus.mockImplementation(async (id: string, environment?: string) => {
        const selected = id === secondModel.id ? secondModel : model;
        const current = await apiMocks.getBuildWorkspace(model.planId);
        return deliveryStatusFor(current, selected, environment);
    });
	apiMocks.getServingSyncStatuses.mockResolvedValue([]);
	routerPush.mockReset();
	apiMocks.getModelSpec.mockImplementation((id: string) =>
		Promise.resolve(id === secondModel.id ? secondModel : model),
	);
	apiMocks.previewMaterializationPlan.mockImplementation(
		(_planId: string, request: { requestedModelSpecIds: string[] }) =>
			Promise.resolve(materializationPreview(request.requestedModelSpecIds)),
	);
	apiMocks.getLifecycle.mockResolvedValue({ implementation, artifacts: [], events: [] });
	apiMocks.compileLifecycle.mockResolvedValue({ implementation, artifacts: [], event: {} });
	vi.stubGlobal("crypto", { randomUUID: vi.fn(() => "idem-1") });
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.unstubAllGlobals();
});

describe("release and materialization dispatch", () => {
	it("shows a member of a shared release and requires batch scope confirmation for commands", async () => {
		const shared = { ...candidate("BATCH_WORKBENCH", "QUALITY_PASSED"), entries: [model, secondModel].map((item) => ({
			modelSpecId: item.id, revision: item.revision, checksum: item.checksum, selectedReason: "MATERIALIZATION_ROOT",
		})) } as ReleaseCandidate;
		const current = workspace(["SUBMIT_REVIEW"], shared);
		const status = { ...deliveryStatusFor(current), wizard: [{ key: "delivery", primaryAction: { code: "SUBMIT_REVIEW", enabled: true } }] } as ModelDeliveryStatus;
		await act(async () => root.render(<ModelPublishDialog canMaintain models={[model]} step="delivery" deliveryStatus={status} onClose={vi.fn()} />));
		await flush();
		expect(container.textContent).toContain("质量校验通过");
		expect(container.textContent).toContain("所属发布单包含 2 个模型");
		expect(container.textContent).not.toContain("不包含所选模型");
		expect(button("提交发布评审")).toBeUndefined();
		expect(apiMocks.submitReviewCandidate).not.toHaveBeenCalled();
		const checkbox = container.querySelector<HTMLInputElement>('input[type="checkbox"]');
		expect(checkbox).not.toBeNull();
		await act(async () => checkbox?.click());
		expect(button("提交发布评审")?.disabled).toBe(false);
		await act(async () => button("提交发布评审")?.click());
		expect(apiMocks.submitReviewCandidate).toHaveBeenCalledWith(model.planId, shared, "idem-1", "从模型工作台发布");

		const changed = { ...status, workspace: workspace(["SUBMIT_REVIEW"], { ...shared, version: 5 }) };
		await act(async () => root.render(<ModelPublishDialog canMaintain models={[model]} step="delivery" deliveryStatus={changed} onClose={vi.fn()} />));
		await flush();
		expect(container.querySelector<HTMLInputElement>('input[type="checkbox"]')?.checked).toBe(false);
		expect(button("提交发布评审")).toBeUndefined();
	});

	it("keeps a shared release read-only when the server grants no release action", async () => {
		const shared = { ...candidate("BATCH_WORKBENCH", "QUALITY_RUNNING"), entries: [model, secondModel].map((item) => ({
			modelSpecId: item.id, revision: item.revision, checksum: item.checksum, selectedReason: "MATERIALIZATION_ROOT",
		})) } as ReleaseCandidate;
		const current = { ...workspace([], shared), governanceQuality: { required: true, state: "FAILED", message: "核心业务表为空", evidence: [], maxAgeSeconds: 86400 } } as ReleaseCandidateWorkbench;
		const status = { ...deliveryStatusFor(current), wizard: [{ key: "delivery", primaryAction: { code: "NONE", enabled: false } }] } as ModelDeliveryStatus;
		await act(async () => root.render(<ModelPublishDialog canMaintain models={[model]} step="delivery" deliveryStatus={status} onClose={vi.fn()} />));
		await flush();
		expect(container.textContent).toContain("核心业务表为空");
		await act(async () => container.querySelector<HTMLInputElement>('input[type="checkbox"]')?.click());
		expect(button("确认发布")).toBeUndefined();
		expect(button("提交发布评审")).toBeUndefined();
		expect(apiMocks.publishCandidate).not.toHaveBeenCalled();
	});

	it.each([true, false])("recovers a plan occupancy conflict only through explicit permitted cancellation: %s", async (canCancel) => {
		const empty = workspace(["CREATE_CANDIDATE"], null);
		apiMocks.getBuildStatus.mockResolvedValue(deliveryStatusFor(empty));
		const occupied = candidate("BATCH_WORKBENCH", "BUILT");
		apiMocks.getWorkbench.mockResolvedValue(workspace(canCancel ? ["CANCEL_CANDIDATE"] : [], occupied));
		apiMocks.createCandidate.mockRejectedValue({ response: { status: 409, data: {
			code: "MODEL_RELEASE_CANDIDATE_ACTIVE_EXISTS", message: "The plan already has an active release candidate",
		} } });
		apiMocks.cancelCandidate.mockResolvedValue({ candidate: { ...occupied, status: "CANCELLED" } });
		await act(async () => root.render(<ModelPublishDialog canMaintain models={[model]} onClose={vi.fn()} />));
		await flush();
		await act(async () => button("创建并运行")?.click());
		expect(container.textContent).toContain("所选模型在当前环境已有未结束的构建发布单");
		expect(container.textContent).toContain(model.id);
		expect(apiMocks.cancelCandidate).not.toHaveBeenCalled();
		expect(button("创建并运行")?.disabled).toBe(true);
		if (canCancel) {
			await act(async () => button("确认关闭占用发布单")?.click());
			expect(apiMocks.cancelCandidate).toHaveBeenCalledWith(model.planId, occupied, "idem-1", expect.any(String));
			expect(container.textContent).toContain("旧发布单已关闭");
			expect(button("创建并运行")?.disabled).toBe(false);
			// Cancellation does not automatically create or start another build.
			expect(apiMocks.createCandidate).toHaveBeenCalledTimes(1);
			expect(apiMocks.lockCandidate).not.toHaveBeenCalled();
		} else {
			expect(button("确认关闭占用发布单")).toBeUndefined();
			expect(container.textContent).toContain("该发布单当前不能关闭");
		}
	});

	it("requires the old full scope acknowledgement before cancelling a failed batch to build only the selected ODS", async () => {
		const shared = {
			...candidate("BATCH_WORKBENCH", "BUILD_FAILED"),
			entries: [model, secondModel].map((item) => ({
				modelSpecId: item.id,
				revision: item.revision,
				checksum: item.checksum,
				selectedReason: "MATERIALIZATION_ROOT",
			})),
		} as ReleaseCandidate;
		apiMocks.getWorkbench.mockResolvedValue(workspace(["CANCEL_CANDIDATE"], shared));
		apiMocks.cancelCandidate.mockResolvedValue({ candidate: { ...shared, status: "CANCELLED" } });
		apiMocks.createCandidate.mockResolvedValue({ candidate: candidate("BATCH_WORKBENCH") });
		apiMocks.lockCandidate.mockResolvedValue({ candidate: candidate("BATCH_WORKBENCH", "LOCKED") });
		await act(async () => root.render(<ModelPublishDialog canMaintain models={[model]} onClose={vi.fn()} />));
		await flush();
		expect(button("替换发布单并构建")?.disabled).toBe(true);
		expect(apiMocks.cancelCandidate).not.toHaveBeenCalled();
		await act(async () => container.querySelector<HTMLInputElement>('input[type="checkbox"]')?.click());
		expect(button("替换发布单并构建")?.disabled).toBe(false);
		await act(async () => button("替换发布单并构建")?.click());
		expect(apiMocks.cancelCandidate).toHaveBeenCalledWith(model.planId, shared, "idem-1", expect.any(String));
		expect(apiMocks.createCandidate).toHaveBeenCalledWith(
			model.planId,
			"idem-1",
			expect.objectContaining({
				entries: [{ modelSpecId: model.id, sortOrder: 0, selectedReason: "从模型工作台选择" }],
			}),
		);
		expect(apiMocks.lockCandidate).toHaveBeenCalledTimes(1);
		expect(
			apiMocks.previewMaterializationPlan.mock.calls.every(
				([, request]) => request.requestedModelSpecIds.length === 1 && request.requestedModelSpecIds[0] === model.id,
			),
		).toBe(true);
	});

	it("shows the stale workspace reason when a new selection has no permitted recovery action", async () => {
		const shared = {
			...candidate("BATCH_WORKBENCH", "BUILD_FAILED"),
			entries: [model, secondModel].map((item) => ({
				modelSpecId: item.id,
				revision: item.revision,
				checksum: item.checksum,
				selectedReason: "MATERIALIZATION_ROOT",
			})),
		} as ReleaseCandidate;
		apiMocks.getWorkbench.mockResolvedValue({
			...workspace([], shared),
			primaryBlocker: { code: "MODEL_RELEASE_CANDIDATE_STALE", message: "旧发布单包含已归档模型" },
		});
		await act(async () => root.render(<ModelPublishDialog canMaintain models={[model]} onClose={vi.fn()} />));
		await flush();
		expect(container.textContent).toContain("MODEL_RELEASE_CANDIDATE_STALE");
		expect(button("创建并运行")?.disabled).toBe(true);
		expect(apiMocks.createCandidate).not.toHaveBeenCalled();
	});

	it("keeps a build failure visible when the same model status refreshes", async () => {
		apiMocks.getWorkbench.mockResolvedValue(workspace(["CREATE_CANDIDATE"], null));
		apiMocks.createCandidate.mockRejectedValue(new Error("已有候选，请检查构建范围"));
		const onClose = vi.fn();
		const onChanged = vi.fn();
		await act(async () => root.render(<ModelPublishDialog canMaintain models={[model]} onClose={onClose} onChanged={onChanged} />));
		await flush();
		await act(async () => button("创建并运行")?.click());
		expect(container.textContent).toContain("已有候选，请检查构建范围");
		expect(onChanged).not.toHaveBeenCalled();
		await act(async () => root.render(<ModelPublishDialog canMaintain models={[{ ...model }]} onClose={onClose} />));
		await flush();
		expect(container.textContent).toContain("已有候选，请检查构建范围");
	});

	it.each([
        { generatorType: "SCHEMA_ONLY", config: {} },
        { generatorType: "DBT", config: { buildMode: "SCHEMA_ONLY" } },
    ])("starts a first schema-only materialization through the single-model build intent: %j", async (input) => {
		apiMocks.getWorkbench.mockResolvedValue(workspace(["CREATE_CANDIDATE"], null));
		apiMocks.getLifecycle.mockResolvedValue({
			implementation: { ...implementation, ownership: "DBT_MANAGED", inputMode: "GENERATED", inputs: [input] },
			artifacts: [], events: [],
		});
		await act(async () => root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />));
		await flush();
		await act(async () => button("创建并运行")?.click());
		expect(apiMocks.startBuildIntent).toHaveBeenCalledWith(model, "idem-1", {
			planId: model.planId, environment: "dev", buildMode: "SCHEMA_ONLY",
		});
		expect(apiMocks.createCandidate).not.toHaveBeenCalled();
		expect(apiMocks.lockCandidate).not.toHaveBeenCalled();
	});

	it("creates and locks a plan-owned candidate with the selected model UUID", async () => {
		const created = candidate("BATCH_WORKBENCH");
		apiMocks.getWorkbench.mockResolvedValue(workspace(["CREATE_CANDIDATE"], null));
		apiMocks.createCandidate.mockResolvedValue({ candidate: created });
		apiMocks.lockCandidate.mockResolvedValue({ candidate: created });

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("创建并运行")?.click());

		expect(apiMocks.getLifecycle).toHaveBeenCalledWith(model.id);
		expect(apiMocks.compileLifecycle).toHaveBeenCalledWith(model, implementation, "idem-1");
		expect(apiMocks.createCandidate).toHaveBeenCalledWith(
			model.planId,
			"idem-1",
			expect.objectContaining({
				entries: [{ modelSpecId: model.id, sortOrder: 0, selectedReason: "从模型工作台选择" }],
				materializationPlanChecksum: "a".repeat(64),
				strategy: "WITH_MISSING_UPSTREAMS",
			}),
		);
		expect(apiMocks.lockCandidate).toHaveBeenCalledWith(model.planId, created, "idem-1", "从模型工作台启动构建");
		expect(apiMocks.compileLifecycle.mock.invocationCallOrder[0]).toBeLessThan(
			apiMocks.createCandidate.mock.invocationCallOrder[0],
		);
		expect(apiMocks.createCandidate.mock.invocationCallOrder[0]).toBeLessThan(
			apiMocks.lockCandidate.mock.invocationCallOrder[0],
		);
		expect(apiMocks.startBuildIntent).not.toHaveBeenCalled();
	});

	it("does not create a release candidate when lifecycle compilation fails", async () => {
		apiMocks.getWorkbench.mockResolvedValue(workspace(["CREATE_CANDIDATE"], null));
		apiMocks.compileLifecycle.mockRejectedValue(new Error("当前模型代码编译失败"));

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("创建并运行")?.click());

		expect(apiMocks.createCandidate).not.toHaveBeenCalled();
		expect(apiMocks.lockCandidate).not.toHaveBeenCalled();
		expect(container.textContent).toContain("当前模型代码编译失败");
	});

	it("renders the server-owned BUILD and REUSE dependency plan before candidate creation", async () => {
		apiMocks.getWorkbench.mockResolvedValue(workspace(["CREATE_CANDIDATE"], null));
		apiMocks.previewMaterializationPlan.mockResolvedValue({
			...materializationPreview([model.id]),
			orderedEntries: [
				{
					...materializationPreview([secondModel.id]).orderedEntries[0],
					modelName: secondModel.name,
					dependencyRole: "DIMENSION",
					action: "REUSE",
					reasonCode: "EXACT_VERIFIED_RELATION",
					targetRelation: "public.dim_budget_subject",
				},
				materializationPreview([model.id]).orderedEntries[0],
			],
		});

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();

		expect(container.textContent).toContain("依赖构建计划");
		expect(container.textContent).toContain("REUSE");
		expect(container.textContent).toContain("BUILD");
		expect(container.textContent).toContain("public.dim_budget_subject");
		expect(container.textContent).toContain("aaaaaaaaaaaa…");
	});

	it("compiles every server-planned BUILD node including an automatically expanded upstream", async () => {
		const created = candidate("BATCH_WORKBENCH");
		apiMocks.getWorkbench.mockResolvedValue(workspace(["CREATE_CANDIDATE"], null));
		apiMocks.createCandidate.mockResolvedValue({ candidate: created });
		apiMocks.lockCandidate.mockResolvedValue({ candidate: created });
		apiMocks.previewMaterializationPlan.mockResolvedValue({
			...materializationPreview([model.id]),
			orderedEntries: [
				{
					...materializationPreview([secondModel.id]).orderedEntries[0],
					dependencyRole: "UPSTREAM",
					reasonCode: "UPSTREAM_MATERIALIZATION_REQUIRED",
				},
				materializationPreview([model.id]).orderedEntries[0],
			],
		});

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("创建并运行")?.click());

		expect(apiMocks.getModelSpec).toHaveBeenCalledWith(secondModel.id);
		expect(apiMocks.compileLifecycle).toHaveBeenCalledTimes(2);
		expect(apiMocks.compileLifecycle).toHaveBeenCalledWith(secondModel, implementation, "idem-1");
		expect(apiMocks.compileLifecycle).toHaveBeenCalledWith(model, implementation, "idem-1");
		expect(apiMocks.createCandidate).toHaveBeenCalled();
	});

	it("compiles and submits one bounded candidate scope for multiple selected models", async () => {
		const created = candidate("BATCH_WORKBENCH");
		apiMocks.getWorkbench.mockResolvedValue(workspace(["CREATE_CANDIDATE"], null));
		apiMocks.createCandidate.mockResolvedValue({ candidate: created });
		apiMocks.lockCandidate.mockResolvedValue({ candidate: created });

		await act(async () =>
			root.render(<ModelPublishDialog canMaintain models={[model, secondModel]} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("创建并运行 2 个模型")?.click());

		expect(apiMocks.compileLifecycle).toHaveBeenCalledTimes(2);
		expect(apiMocks.createCandidate).toHaveBeenCalledWith(
			model.planId,
			"idem-1",
			expect.objectContaining({
				entries: [
					{ modelSpecId: model.id, sortOrder: 0, selectedReason: "从模型工作台选择" },
					{ modelSpecId: secondModel.id, sortOrder: 1, selectedReason: "从模型工作台选择" },
				],
			}),
		);
	});

	it("does not create a release candidate when the saved implementation is missing", async () => {
		apiMocks.getWorkbench.mockResolvedValue(workspace(["CREATE_CANDIDATE"], null));
		apiMocks.getLifecycle.mockResolvedValue({ implementation: null, artifacts: [], events: [] });

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("创建并运行")?.click());

		expect(apiMocks.compileLifecycle).not.toHaveBeenCalled();
		expect(apiMocks.createCandidate).not.toHaveBeenCalled();
		expect(container.textContent).toContain("尚未保存可编译的加工配置");
	});

	it("uses retry for a failed candidate instead of replaying the single-model build intent", async () => {
		const failed = candidate("BATCH_WORKBENCH", "BUILD_FAILED");
		apiMocks.getWorkbench.mockResolvedValue(workspace(["RETRY_BUILD"], failed));
		apiMocks.retryCandidate.mockResolvedValue({ candidate: failed });

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("重试构建")?.click());

		expect(apiMocks.retryCandidate).toHaveBeenCalledWith(model.planId, failed, "idem-1", "从模型工作台重试构建");
		expect(apiMocks.startBuildIntent).not.toHaveBeenCalled();
	});

	it("offers an explicit two-step exit from a build whose dispatch outcome stays unconfirmed", async () => {
		const building = candidate("BATCH_WORKBENCH", "BUILDING");
		const failed = candidate("BATCH_WORKBENCH", "BUILD_FAILED");
		apiMocks.getWorkbench.mockResolvedValue({
			...workspace(["ABANDON_BUILD"], building),
			entryEvidence: [
				{
					candidateEntryId: "entry-1",
					modelSpecId: model.id,
					modelName: model.name,
					modelRevision: model.revision,
					runStatus: "UNKNOWN",
					relationState: "UNKNOWN",
					repairCode: "MODEL_AIRFLOW_TRIGGER_UNKNOWN",
				},
			],
		} as ReleaseCandidateWorkbench);
		apiMocks.abandonBuild.mockImplementation(async () => {
			apiMocks.getWorkbench.mockResolvedValue(workspace(["RETRY_BUILD", "CANCEL_CANDIDATE"], failed));
			return { candidate: failed };
		});

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();

		expect(container.textContent).toContain("MODEL_AIRFLOW_TRIGGER_UNKNOWN");
		await act(async () => button("放弃本次构建")?.click());
		expect(apiMocks.abandonBuild).not.toHaveBeenCalled();
		await act(async () => button("确认放弃本次构建")?.click());
		await flush();

		expect(apiMocks.abandonBuild).toHaveBeenCalledWith(model.planId, building, "idem-1", "用户放弃长时间无进展的构建");
		expect(button("重试构建")).toBeDefined();
	});

	it("keeps the abandon exit reachable in the single release flow while a build runs", async () => {
		const building = candidate("BATCH_WORKBENCH", "BUILDING");
		apiMocks.getWorkbench.mockResolvedValue(workspace(["ABANDON_BUILD"], building));
		apiMocks.abandonBuild.mockResolvedValue({ candidate: candidate("BATCH_WORKBENCH", "BUILD_FAILED") });

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="release" model={model} onClose={vi.fn()} />),
		);
		await flush();

		// F15-T02: no build/publish tabs to switch; the running build and its exit stay on the one flow.
		expect(Array.from(container.querySelectorAll("nav button")).some((item) => item.textContent === "发布模型")).toBe(false);
		expect(container.textContent).toContain("构建");

		await act(async () => button("放弃本次构建")?.click());
		await act(async () => button("确认放弃本次构建")?.click());
		await flush();
		expect(apiMocks.abandonBuild).toHaveBeenCalledTimes(1);
	});

	it("explains a rejected abandonment in Chinese and keeps the build running", async () => {
		const building = candidate("BATCH_WORKBENCH", "BUILDING");
		apiMocks.getWorkbench.mockResolvedValue(workspace(["ABANDON_BUILD"], building));
		apiMocks.abandonBuild.mockRejectedValue({
			response: { status: 409, data: { code: "MODEL_MATERIALIZATION_BUILD_IN_PROGRESS", message: "The build is still progressing" } },
		});

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("放弃本次构建")?.click());
		await act(async () => button("确认放弃本次构建")?.click());
		await flush();

		expect(container.textContent).toContain("构建派发正在处理中，暂时不能放弃");
		expect(container.textContent).not.toContain("The build is still progressing");
		expect(button("重试构建")).toBeUndefined();
	});

	it("keeps the last known state and keeps polling when a background refresh fails", async () => {
		vi.useFakeTimers();
		try {
			const building = candidate("BATCH_WORKBENCH", "BUILDING");
			apiMocks.getWorkbench.mockResolvedValue(workspace([], building));
			await act(async () =>
				root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
			);
			await flush();
			apiMocks.getWorkbench.mockRejectedValueOnce(new Error("network down"));

			await act(async () => {
				await vi.advanceTimersByTimeAsync(5000);
			});
			await flush();

			expect(container.textContent).toContain("构建进行中");
			expect(container.textContent).not.toContain("发布单读取失败");
			const readsAfterFailure = apiMocks.getWorkbench.mock.calls.length;
			await act(async () => {
				await vi.advanceTimersByTimeAsync(5000);
			});
			expect(apiMocks.getWorkbench.mock.calls.length).toBeGreaterThan(readsAfterFailure);
		} finally {
			vi.useRealTimers();
		}
	});

	it("does not offer abandonment while the server still considers the build progressing", async () => {
		const building = candidate("BATCH_WORKBENCH", "BUILDING");
		apiMocks.getWorkbench.mockResolvedValue(workspace([], building));

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();

		expect(container.textContent).toContain("构建进行中");
		expect(button("放弃本次构建")).toBeUndefined();
	});

	it("keeps refreshing an in-flight build without clearing the dialog until the server settles it", async () => {
		vi.useFakeTimers();
		try {
			const building = candidate("BATCH_WORKBENCH", "BUILDING");
			const failed = candidate("BATCH_WORKBENCH", "BUILD_FAILED");
			apiMocks.getWorkbench.mockResolvedValue(workspace([], building));

			await act(async () =>
				root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
			);
			await flush();
			const initialReads = apiMocks.getWorkbench.mock.calls.length;
			apiMocks.getWorkbench.mockResolvedValue(workspace(["RETRY_BUILD"], failed));

			await act(async () => {
				await vi.advanceTimersByTimeAsync(5000);
			});
			await flush();

			expect(apiMocks.getWorkbench.mock.calls.length).toBeGreaterThan(initialReads);
			expect(button("重试构建")).toBeDefined();
			const settledReads = apiMocks.getWorkbench.mock.calls.length;
			await act(async () => {
				await vi.advanceTimersByTimeAsync(15000);
			});
			expect(apiMocks.getWorkbench.mock.calls.length).toBe(settledReads);
		} finally {
			vi.useRealTimers();
		}
	});

	it("shows durable physical evidence and atomically rematerializes a successful candidate", async () => {
		const built = candidate("BATCH_WORKBENCH", "BUILT");
		apiMocks.getWorkbench.mockResolvedValue({
			...workspace(["RUN_QUALITY", "REMATERIALIZE"], built),
			entryEvidence: [
				{
					candidateEntryId: "entry-1",
					modelSpecId: model.id,
					modelName: model.name,
					modelRevision: model.revision,
					implementationRevision: 1,
					targetRelation: "public.dim_budget_date",
					runStatus: "BUILT",
					relationState: "VERIFIED",
					attempt: 2,
					finishedAt: "2026-08-09T02:47:00Z",
					observedAt: "2026-08-09T02:47:01Z",
				},
			],
		});
		apiMocks.rematerializeCandidate.mockResolvedValue({ candidate: built });

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();

		expect(container.textContent).toContain("public.dim_budget_date");
		expect(container.textContent).toContain("关系已核验");
		await act(async () => button("重新构建")?.click());

		expect(apiMocks.rematerializeCandidate).toHaveBeenCalledWith(
			model.planId,
			built,
			"idem-1",
			expect.objectContaining({
				entries: [expect.objectContaining({ modelSpecId: model.id })],
				materializationPlanChecksum: "a".repeat(64),
			}),
		);
	});

	it("matches an expanded candidate by its roots and previews only those roots before rematerializing", async () => {
		const built = {
			...candidate("BATCH_WORKBENCH", "BUILT"),
			entries: [
				{
					modelSpecId: secondModel.id,
					revision: secondModel.revision,
					checksum: secondModel.checksum,
					selectedReason: "AUTO_DEPENDENCY",
				},
				{
					modelSpecId: model.id,
					revision: model.revision,
					checksum: model.checksum,
					selectedReason: "MATERIALIZATION_ROOT",
				},
			],
		} as ReleaseCandidate;
		apiMocks.getWorkbench.mockResolvedValue(workspace(["RUN_QUALITY", "REMATERIALIZE"], built));
		apiMocks.rematerializeCandidate.mockResolvedValue({ candidate: built });

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("重新构建")?.click());

		expect(apiMocks.previewMaterializationPlan).toHaveBeenLastCalledWith(model.planId, {
			environment: "dev",
			requestedModelSpecIds: [model.id],
			strategy: "WITH_MISSING_UPSTREAMS",
		});
		expect(apiMocks.rematerializeCandidate).toHaveBeenCalledWith(
			model.planId,
			built,
			"idem-1",
			expect.objectContaining({
				entries: [expect.objectContaining({ modelSpecId: model.id })],
			}),
		);
	});

	it("shows only the selected model materialization when the plan workspace points at another model", async () => {
		const foreign = {
			...candidate("BATCH_WORKBENCH", "PUBLISHED"),
			version: 7,
			entries: [{ modelSpecId: secondModel.id, revision: model.revision, checksum: model.checksum }],
		} as ReleaseCandidate;
		apiMocks.getWorkbench.mockResolvedValue({
			...workspace(["CREATE_CANDIDATE", "ROLLBACK"], foreign),
			entryEvidence: [
				{
					candidateEntryId: "foreign-entry",
					modelSpecId: secondModel.id,
					modelName: "其他计划模型",
					modelRevision: 1,
					targetRelation: "public.other_model",
					runStatus: "BUILT",
					relationState: "VERIFIED",
				},
			],
		});
		apiMocks.getMaterializationStatuses.mockResolvedValue([
			{
				modelSpecId: model.id,
				candidateId: "selected-candidate",
				candidateVersion: 8,
				environment: "dev",
				candidateStatus: "STALE",
				candidateUpdatedAt: "2026-08-17T00:00:00Z",
				currentImplementationRevision: 1,
				evidence: {
					candidateEntryId: "selected-entry",
					modelSpecId: model.id,
					modelName: model.name,
					modelRevision: model.revision,
					targetRelation: "public.dim_budget_date",
					runStatus: "BUILT",
					relationState: "VERIFIED",
					attempt: 2,
				},
			},
		]);

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();

		expect(apiMocks.getMaterializationStatuses).toHaveBeenCalledWith(model.planId, [model.id]);
		expect(container.textContent).toContain("已过期 · v8");
		expect(container.textContent).toContain("public.dim_budget_date");
		expect(container.textContent).not.toContain("public.other_model");
	});

	it.each([
		{ matching: true, qualityState: "PASSED" },
		{ matching: false, qualityState: "PASSED" },
		{ matching: true, qualityState: "FAILED" },
		{ matching: false, qualityState: "FAILED" },
	] as const)(
		"scopes release and quality evidence to the selected model ($matching, $qualityState)",
		async ({ matching, qualityState }) => {
			const current = {
				...candidate("BATCH_WORKBENCH", "PUBLISHED"),
				entries: [
					{ modelSpecId: matching ? model.id : secondModel.id, revision: model.revision, checksum: model.checksum },
				],
			} as ReleaseCandidate;
			apiMocks.getWorkbench.mockResolvedValue({
				...workspace(["ROLLBACK"], current),
				evidence: [{ type: "QUALITY_RUN", state: "PASSED" }],
				primaryBlocker: { code: "EVIDENCE_BLOCKER", message: "当前发布单的专属阻断" },
				governanceQuality: {
					required: true,
					state: qualityState,
					maxAgeSeconds: 86400,
					evidence: [
						{
							assetKey: "candidate-specific-asset",
							ruleId: "candidate-rule",
							ruleVersionId: "candidate-rule-version",
							bindingId: "candidate-binding",
							runId: "candidate-quality-run",
							status: qualityState,
							violations: qualityState === "FAILED" ? ["FAILED"] : [],
						},
					],
				},
			});
			await act(async () => root.render(<ModelPublishDialog canMaintain mode="release" models={[model]} onClose={vi.fn()} />));
			await flush();
			for (const text of [
				"candidate-specific-asset",
				"candidate-rule-version",
				"candidate-quality-run",
				"1/1 项记录已通过",
				"当前发布单的专属阻断",
			]) {
				if (matching) expect(container.textContent).toContain(text);
				else expect(container.textContent).not.toContain(text);
			}
			if (matching && qualityState === "FAILED") {
				await act(async () => button("重新运行治理质量")?.click());
				await flush();
				expect(apiMocks.rerunGovernanceQuality).toHaveBeenCalledWith(model.planId, current, expect.any(String));
			} else {
				expect(button("重新运行治理质量")).toBeUndefined();
				expect(apiMocks.rerunGovernanceQuality).not.toHaveBeenCalled();
			}
			if (!matching) {
				expect(container.textContent).toContain("尚无发布记录");
				expect(container.textContent).not.toContain("规则版本、资产关联和有效运行记录均已通过");
				expect(container.querySelector('a[href*="candidate-quality-run"]')).toBeNull();
			}
			if (matching) {
				await act(async () => root.render(<ModelPublishDialog canMaintain mode="release" models={[secondModel]} onClose={vi.fn()} />));
				await flush();
				expect(container.textContent).not.toContain("candidate-quality-run");
				expect(container.textContent).not.toContain("1/1 项记录已通过");
				expect(button("重新运行治理质量")).toBeUndefined();
			}
		},
	);

	it.each(["PUBLISHED", "BUILDING"])(
		"handles cancelled selected history behind a %s foreign candidate",
		async (foreignStatus) => {
			const foreign = {
				...candidate("BATCH_WORKBENCH", foreignStatus),
				entries: [{ modelSpecId: secondModel.id, revision: model.revision, checksum: model.checksum }],
			} as ReleaseCandidate;
			apiMocks.getWorkbench.mockResolvedValue(
				workspace(foreignStatus === "PUBLISHED" ? ["CREATE_CANDIDATE", "ROLLBACK"] : [], foreign),
			);
			apiMocks.getMaterializationStatuses.mockResolvedValue([
				{
					modelSpecId: model.id,
					candidateId: "cancelled-history",
					candidateVersion: 8,
					environment: "dev",
					candidateStatus: "CANCELLED",
					currentImplementationRevision: 1,
					evidence: {
						candidateEntryId: "old-entry",
						modelSpecId: model.id,
						modelName: model.name,
						modelRevision: 1,
						targetRelation: "public.old_detail",
						runStatus: "BLOCKED",
						relationState: "FAILED",
						observedAt: null,
						repairCode: "MODEL_AIRFLOW_DAG_NOT_REGISTERED",
					},
				},
			]);
			const replacement = { ...candidate("BATCH_WORKBENCH"), id: "replacement", version: 1 };
			apiMocks.createCandidate.mockResolvedValue({ candidate: replacement });
			apiMocks.lockCandidate.mockResolvedValue({ candidate: { ...replacement, status: "BUILDING" } });
			await act(async () => root.render(<ModelPublishDialog canMaintain models={[model]} onClose={vi.fn()} />));
			await flush();
			expect(container.textContent).toContain("历史发布单");
			expect(container.textContent).toContain("不代表当前模型修订的核验结果");
			expect(container.textContent).toContain("未完成核验");
			expect(container.textContent).toContain("执行任务尚未就绪，构建未启动");
			expect(container.textContent).not.toContain("FAILED");
			if (foreignStatus === "PUBLISHED") {
				expect(button("创建并运行").disabled).toBe(false);
				await act(async () => button("创建并运行").click());
				await flush();
				expect(apiMocks.createCandidate).toHaveBeenCalledWith(
					model.planId,
					"idem-1",
					expect.objectContaining({
						environment: "dev",
						entries: [expect.objectContaining({ modelSpecId: model.id })],
						materializationPlanChecksum: "a".repeat(64),
					}),
				);
				expect(apiMocks.lockCandidate).toHaveBeenCalledWith(model.planId, replacement, "idem-1", expect.any(String));
			} else {
				expect(button("创建并运行").disabled).toBe(true);
				expect(apiMocks.createCandidate).not.toHaveBeenCalled();
			}
			expect(apiMocks.createReplacementCandidate).not.toHaveBeenCalled();
			expect(apiMocks.cancelCandidate).not.toHaveBeenCalled();
			expect(apiMocks.rematerializeCandidate).not.toHaveBeenCalled();
		},
	);

	it("preserves a failed physical observation as a real verification failure", async () => {
		apiMocks.getWorkbench.mockResolvedValue({
			...workspace([], candidate("BATCH_WORKBENCH", "BUILD_FAILED")),
			entryEvidence: [
				{
					candidateEntryId: "observed-entry",
					modelSpecId: model.id,
					modelName: model.name,
					modelRevision: model.revision,
					runStatus: "BLOCKED",
					relationState: "FAILED",
					observedAt: "2026-09-06T08:20:12Z",
					repairCode: "MODEL_PHYSICAL_RELATION_MISSING",
				},
			],
		});
		await act(async () => root.render(<ModelPublishDialog canMaintain models={[model]} onClose={vi.fn()} />));
		await flush();
		expect(container.textContent).toContain("FAILED");
		expect(container.textContent).not.toContain("未完成核验");
	});

	it("cancels an unpublished candidate and creates a fresh candidate when the selected scope changed", async () => {
		const built = candidate("BATCH_WORKBENCH", "BUILT");
		const cancelled = { ...built, status: "CANCELLED", version: 5 } as ReleaseCandidate;
		const replacement = {
			...candidate("BATCH_WORKBENCH"),
			id: "30000000-0000-0000-0000-000000000002",
			version: 1,
			entries: [{ modelSpecId: secondModel.id, revision: model.revision, checksum: model.checksum }],
		} as ReleaseCandidate;
		apiMocks.getWorkbench.mockResolvedValue(workspace(["RUN_QUALITY", "CANCEL_CANDIDATE", "REMATERIALIZE"], built));
		apiMocks.cancelCandidate.mockResolvedValue({ candidate: cancelled });
		apiMocks.createCandidate.mockResolvedValue({ candidate: replacement });
		apiMocks.lockCandidate.mockResolvedValue({ candidate: replacement });

		await act(async () => root.render(<ModelPublishDialog canMaintain models={[secondModel]} onClose={vi.fn()} />));
		await flush();
		expect(button("替换发布单并构建")?.disabled).toBe(true);
		await act(async () => container.querySelector<HTMLInputElement>('input[type="checkbox"]')?.click());
		expect(button("替换发布单并构建")?.disabled).toBe(false);
		await act(async () => button("替换发布单并构建")?.click());

		expect(apiMocks.cancelCandidate).toHaveBeenCalledWith(
			model.planId,
			built,
			"idem-1",
			"所选模型范围已变化，关闭旧发布单",
		);
		expect(apiMocks.createCandidate).toHaveBeenCalledWith(
			model.planId,
			"idem-1",
			expect.objectContaining({
				entries: [{ modelSpecId: secondModel.id, sortOrder: 0, selectedReason: "从模型工作台选择" }],
			}),
		);
		expect(apiMocks.rematerializeCandidate).not.toHaveBeenCalled();
		expect(apiMocks.createReplacementCandidate).not.toHaveBeenCalled();
		expect(apiMocks.lockCandidate).toHaveBeenCalledWith(
			model.planId,
			replacement,
			"idem-1",
			"从模型工作台启动新范围构建",
		);
	});

	it("refreshes a drifted candidate and creates a fresh candidate when the selected scope is different", async () => {
		const reviewPending = candidate("BATCH_WORKBENCH", "REVIEW_PENDING");
		const stale = { ...reviewPending, status: "STALE", version: 5 } as ReleaseCandidate;
		const created = {
			...candidate("BATCH_WORKBENCH"),
			id: "30000000-0000-0000-0000-000000000002",
			version: 1,
			entries: [{ modelSpecId: secondModel.id, revision: model.revision, checksum: model.checksum }],
		} as ReleaseCandidate;
		apiMocks.getWorkbench.mockResolvedValue(workspace(["REFRESH_CANDIDATE"], reviewPending));
		apiMocks.refreshCandidate.mockResolvedValue({ candidate: stale });
		apiMocks.createCandidate.mockResolvedValue({ candidate: created });
		apiMocks.lockCandidate.mockResolvedValue({ candidate: created });

		await act(async () => root.render(<ModelPublishDialog canMaintain models={[secondModel]} onClose={vi.fn()} />));
		await flush();
		await act(async () => button("按新范围重新构建")?.click());

		expect(apiMocks.refreshCandidate).toHaveBeenCalledWith(
			model.planId,
			reviewPending,
			"idem-1",
			"模型已发生新修订，废弃旧发布单",
		);
		expect(apiMocks.createCandidate).toHaveBeenCalledWith(
			model.planId,
			"idem-1",
			expect.objectContaining({
				entries: [{ modelSpecId: secondModel.id, sortOrder: 0, selectedReason: "从模型工作台选择" }],
			}),
		);
		expect(apiMocks.createReplacementCandidate).not.toHaveBeenCalled();
		expect(apiMocks.lockCandidate).toHaveBeenCalledWith(model.planId, created, "idem-1", "从模型工作台启动新范围构建");
	});

	it("supersedes a drifted review candidate and builds a replacement without reviewer approval", async () => {
		const reviewPending = candidate("BATCH_WORKBENCH", "REVIEW_PENDING");
		const stale = { ...reviewPending, status: "STALE", version: 5 } as ReleaseCandidate;
		const replacement = {
			...candidate("BATCH_WORKBENCH"),
			id: "30000000-0000-0000-0000-000000000002",
			version: 1,
		} as ReleaseCandidate;
		apiMocks.getWorkbench.mockResolvedValue(workspace(["REFRESH_CANDIDATE"], reviewPending));
		apiMocks.refreshCandidate.mockResolvedValue({ candidate: stale });
		apiMocks.createReplacementCandidate.mockResolvedValue({ candidate: replacement });
		apiMocks.lockCandidate.mockResolvedValue({ candidate: replacement });
		apiMocks.previewMaterializationPlan.mockImplementation(
			(_planId: string, request: { requestedModelSpecIds: string[] }) =>
				Promise.resolve({
					...materializationPreview(request.requestedModelSpecIds),
					planChecksum: (apiMocks.refreshCandidate.mock.calls.length ? "e" : "a").repeat(64),
				}),
		);

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("按新修订重新构建")?.click());

		expect(apiMocks.refreshCandidate).toHaveBeenCalledWith(
			model.planId,
			reviewPending,
			"idem-1",
			"模型已发生新修订，废弃旧发布单",
		);
		expect(apiMocks.createReplacementCandidate).toHaveBeenCalledWith(
			model.planId,
			stale,
			"idem-1",
			expect.objectContaining({
				entries: [{ modelSpecId: model.id, sortOrder: 0, selectedReason: "从模型工作台选择" }],
				materializationPlanChecksum: "e".repeat(64),
			}),
		);
		expect(apiMocks.lockCandidate).toHaveBeenCalledWith(
			model.planId,
			replacement,
			"idem-1",
			"从模型工作台启动新修订构建",
		);
		expect(apiMocks.refreshCandidate.mock.invocationCallOrder[0]).toBeLessThan(
			apiMocks.previewMaterializationPlan.mock.invocationCallOrder.at(-1) ?? 0,
		);
		expect(apiMocks.previewMaterializationPlan.mock.invocationCallOrder.at(-1) ?? 0).toBeLessThan(
			apiMocks.createReplacementCandidate.mock.invocationCallOrder[0],
		);
		expect(apiMocks.createReplacementCandidate.mock.invocationCallOrder[0]).toBeLessThan(
			apiMocks.lockCandidate.mock.invocationCallOrder[0],
		);
		expect(apiMocks.rematerializeCandidate).not.toHaveBeenCalled();
	});

	it("reloads authoritative candidate and plan state after a partially applied build failure", async () => {
		const reviewPending = candidate("BATCH_WORKBENCH", "REVIEW_PENDING");
		const stale = { ...reviewPending, status: "STALE", version: 5 } as ReleaseCandidate;
		apiMocks.getWorkbench
			.mockResolvedValueOnce(workspace(["REFRESH_CANDIDATE"], reviewPending))
			.mockResolvedValue(workspace(["CREATE_REPLACEMENT_CANDIDATE"], stale));
		apiMocks.refreshCandidate.mockResolvedValue({ candidate: stale });
		apiMocks.createReplacementCandidate.mockRejectedValue(new Error("替代发布单创建失败"));

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("按新修订重新构建")?.click());
		await flush();

		expect(apiMocks.refreshCandidate).toHaveBeenCalled();
		expect(apiMocks.createReplacementCandidate).toHaveBeenCalled();
		expect(apiMocks.getWorkbench).toHaveBeenCalledTimes(2);
		expect(apiMocks.previewMaterializationPlan.mock.calls.length).toBeGreaterThanOrEqual(5);
		expect(container.textContent).toContain("替代发布单创建失败");
	});

	it("publishes a batch candidate through the plan-owned endpoint", async () => {
		const approved = candidate("BATCH_WORKBENCH", "APPROVED");
		apiMocks.getWorkbench.mockResolvedValue(workspace(["PUBLISH"], approved));
		apiMocks.publishCandidate.mockResolvedValue({ candidate: approved });

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="release" model={model} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("确认发布")?.click());

		expect(apiMocks.publishCandidate).toHaveBeenCalledWith(model.planId, approved, "idem-1", "从模型工作台发布");
		expect(apiMocks.startPublicationIntent).not.toHaveBeenCalled();
	});

    it("keeps build reads independent of registration analysis and operations", async () => {
        apiMocks.getWorkbench.mockResolvedValue(workspace([], candidate("BATCH_WORKBENCH", "BUILT")));
        apiMocks.getDeliveryStatus.mockRejectedValue(new Error("downstream unavailable"));
        await act(async () => root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={model} onClose={vi.fn()} />));
        await flush();
        expect(apiMocks.getBuildStatus).toHaveBeenCalledWith(model.id, "dev");
        expect(apiMocks.getDeliveryStatus).not.toHaveBeenCalled();
        expect(apiMocks.getExecutionWorkspace).not.toHaveBeenCalled();
        expect(container.textContent).not.toContain("资产登记结果");
        expect(container.textContent).not.toContain("分析准备");
        expect(container.textContent).toContain("构建完成");
    });

	it("starts the strict single-model publication intent at the quality boundary", async () => {
		const built = candidate("SINGLE_MODEL_INTENT", "BUILT");
		apiMocks.getWorkbench.mockResolvedValue(workspace(["RUN_QUALITY"], built));
		apiMocks.startPublicationIntent.mockResolvedValue({ candidateId: built.id });

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="release" model={model} onClose={vi.fn()} />),
		);
		await flush();
		await act(async () => button("运行工程验证")?.click());

		expect(apiMocks.startPublicationIntent).toHaveBeenCalledWith(model.id, built, "idem-1", "从模型工作台发布");
		expect(apiMocks.runQualityCandidate).not.toHaveBeenCalled();
	});

	it("shows the data-owner self-service handoff without a review gate", async () => {
		const reviewPending = {
			...candidate("BATCH_WORKBENCH", "REVIEW_PENDING"),
			audit: {
				createdBy: "model-owner",
				createdAt: "2026-08-12T01:00:00Z",
				submittedBy: "model-owner",
				submittedAt: "2026-08-12T01:10:00Z",
				approvedBy: null,
				approvedAt: null,
				publishedBy: null,
				publishedAt: null,
			},
		} as ReleaseCandidate;
		apiMocks.getWorkbench.mockResolvedValue(workspace(["PUBLISH"], reviewPending));

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="release" model={model} onClose={vi.fn()} />),
		);
		await flush();

		expect(container.textContent).toContain("发布流程");
		expect(container.textContent).toContain("工程验证");
		expect(container.textContent).toContain("治理数据质量");
		expect(container.textContent).toContain("确认发布");
		expect(container.textContent).toContain("无需另行审批");
		expect(container.textContent).not.toContain("发布评审");
		expect(container.textContent).toContain("提交人：model-owner");
		expect(button("确认发布")?.disabled).toBe(false);
	});

	it("shows an ADVISORY quality warning as a hint and still offers publication once", async () => {
		const passed = candidate("BATCH_WORKBENCH", "QUALITY_PASSED");
		apiMocks.getWorkbench.mockResolvedValue({
			...workspace(["PUBLISH"], passed),
			governanceQuality: {
				required: false,
				state: "FAILED",
				code: "MODEL_SPEC_GOVERNANCE_QUALITY_MISSING",
				message: "缺少质量规则，当前为提示策略",
				maxAgeSeconds: 86400,
				evidence: [],
			},
		});
		apiMocks.publishCandidate.mockResolvedValue({ candidate: { ...passed, status: "PUBLISHED" } });

		await act(async () => root.render(<ModelPublishDialog canMaintain mode="release" models={[model]} onClose={vi.fn()} />));
		await flush();

		expect(container.textContent).toContain("缺少质量规则，当前为提示策略");
		expect(container.textContent).toContain("提示项");
		// The same command is not offered twice.
		expect(Array.from(container.querySelectorAll("button")).filter((item) => item.textContent === "确认发布")).toHaveLength(1);
		await act(async () => button("确认发布")?.click());
		await flush();
		expect(apiMocks.publishCandidate).toHaveBeenCalledWith(model.planId, passed, "idem-1", "从模型工作台发布");
	});

	it("does not present a published candidate as online while its plan binding is deploying", async () => {
		const published = {
			...candidate("BATCH_WORKBENCH", "PUBLISHED"),
			environment: "dev",
			executionTargetKey: "postgres-primary",
		} as ReleaseCandidate;
		apiMocks.getWorkbench.mockResolvedValue(workspace(["ROLLBACK"], published));
		apiMocks.getExecutionWorkspace.mockResolvedValue({
			planId: model.planId,
			state: "READY",
			bindings: [
				{
					id: "binding-1",
					version: 1,
					environment: "dev",
					state: "DEPLOYING",
					deploymentStatus: "DEPLOYING",
					scheduleMode: "MANUAL_ONLY",
					desiredDeploymentChecksum: "desired",
					airflowDagId: "dts_plan_dev",
					airflowState: "NOT_REGISTERED",
					latestOperationalRun: {},
					latestRelation: { verified: true, exists: true },
					allowedActions: [],
				},
			],
		} as PlanExecutionWorkspace);

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="release" model={model} onClose={vi.fn()} />),
		);
		await flush();

		expect(apiMocks.getExecutionWorkspace).not.toHaveBeenCalled();
		expect(container.textContent).toContain("正式版本已发布");
		expect(container.textContent).not.toContain("运行计划部署中");
		expect(container.textContent).not.toContain("上线完成");
	});

	it("shows online completion only for an online binding with a healthy relation", async () => {
		const published = {
			...candidate("BATCH_WORKBENCH", "PUBLISHED"),
			environment: "dev",
		} as ReleaseCandidate;
		apiMocks.getWorkbench.mockResolvedValue(workspace(["ROLLBACK"], published));
		apiMocks.getExecutionWorkspace.mockResolvedValue({
			planId: model.planId,
			state: "READY",
			bindings: [
				{
					id: "binding-1",
					version: 2,
					environment: "dev",
					state: "ONLINE",
					deploymentStatus: "ACTIVE",
					scheduleMode: "MANUAL_ONLY",
					desiredDeploymentChecksum: "deployed",
					deployedChecksum: "deployed",
					airflowDagId: "dts_plan_dev",
					airflowState: "OBSERVED",
					latestOperationalRun: {},
					latestRelation: { verified: true, exists: true },
					allowedActions: ["RUN_NOW"],
				},
			],
		} as PlanExecutionWorkspace);

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="release" model={model} onClose={vi.fn()} />),
		);
		await flush();

		expect(container.textContent).not.toContain("上线完成");
		expect(apiMocks.getExecutionWorkspace).not.toHaveBeenCalled();
	});

	it("sends the data owner to 调度计划 to run an online binding instead of running from the release dialog", async () => {
		const published = {
			...candidate("BATCH_WORKBENCH", "PUBLISHED"),
			environment: "dev",
		} as ReleaseCandidate;
		apiMocks.getWorkbench.mockResolvedValue(workspace(["ROLLBACK"], published));
		apiMocks.getExecutionWorkspace.mockResolvedValue({
			planId: model.planId,
			state: "READY",
			bindings: [
				{
					id: "binding-1",
					version: 1,
					environment: "dev",
					state: "ONLINE",
					deploymentStatus: "ACTIVE",
					scheduleMode: "MANUAL_ONLY",
					desiredDeploymentChecksum: "deployed",
					deployedChecksum: "deployed",
					airflowDagId: "dts_plan_dev",
					airflowState: "OBSERVED",
					latestOperationalRun: {},
					latestRelation: {},
					allowedActions: ["RUN_NOW"],
				},
			],
		} as PlanExecutionWorkspace);
		apiMocks.runExecutionNow.mockResolvedValue({
			pipelineRunGroupId: "run-group-1",
			bindingId: "binding-1",
			bindingVersion: 1,
			triggerType: "MANUAL",
			airflowDagId: "dts_plan_dev",
			airflowRunId: "airflow-run-1",
			status: "DISPATCHED",
			replayed: false,
		});

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="release" model={model} onClose={vi.fn()} />),
		);
		await flush();

		expect(button("立即运行并核验")).toBeUndefined();
		expect(apiMocks.runExecutionNow).not.toHaveBeenCalled();
		expect(container.innerHTML).toContain(`href="/ops/instances?tab=schedule&amp;planId=${model.planId}"`);
	});

	it("leaves deployment repair to 调度计划 when a newer draft candidate occupies the plan workspace", async () => {
		const draft = {
			...candidate("BATCH_WORKBENCH", "DRAFT"),
			environment: "dev",
		} as ReleaseCandidate;
		const publishedModel = { ...model, status: "PUBLISHED" } as ModelSpecView;
		apiMocks.getWorkbench.mockResolvedValue(workspace(["START_BUILD"], draft));
		apiMocks.getMaterializationStatuses.mockResolvedValue([
			{
				modelSpecId: model.id,
				candidateId: draft.id,
				candidateVersion: draft.version,
				environment: "dev",
				candidateStatus: "DRAFT",
				candidateUpdatedAt: "2026-08-17T04:07:03Z",
				currentImplementationRevision: 1,
				evidence: {
					candidateEntryId: draft.entries[0]?.id || "draft-entry",
					modelSpecId: model.id,
					modelName: model.name,
					modelRevision: model.revision,
					targetRelation: null,
					runStatus: null,
					relationState: "NOT_STARTED",
				},
			},
		]);
		apiMocks.getExecutionWorkspace.mockResolvedValue({
			planId: model.planId,
			state: "READY",
			bindings: [
				{
					id: "binding-1",
					version: 10,
					environment: "dev",
					state: "DEPLOYING",
					deploymentStatus: "DEPLOYING",
					scheduleMode: "MANUAL_ONLY",
					desiredDeploymentChecksum: "desired",
					deployedChecksum: "previous",
					airflowDagId: "dts_plan_dev",
					airflowState: "NOT_REGISTERED",
					latestOperationalRun: {},
					latestRelation: { verified: true, exists: true },
					allowedActions: ["REPAIR_DEPLOYMENT"],
				},
			],
		} as PlanExecutionWorkspace);
		apiMocks.repairExecutionBinding.mockResolvedValue({
			bindingId: "binding-1",
			bindingVersion: 11,
			deploymentStatus: "DEPLOYING",
		});

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={publishedModel} onClose={vi.fn()} />),
		);
		await flush();

		expect(apiMocks.getExecutionWorkspace).not.toHaveBeenCalled();
		expect(button("修复部署")).toBeUndefined();
		expect(apiMocks.repairExecutionBinding).not.toHaveBeenCalled();
		expect(apiMocks.compileLifecycle).not.toHaveBeenCalled();
		expect(apiMocks.createCandidate).not.toHaveBeenCalled();
	});

	it("does not rebuild or run an unchanged published model and points to 调度计划", async () => {
		const publishedModel = { ...model, status: "PUBLISHED" } as ModelSpecView;
		apiMocks.getWorkbench.mockResolvedValue(workspace([], candidate("BATCH_WORKBENCH", "PUBLISHED")));
		apiMocks.getMaterializationStatuses.mockResolvedValue([
			{
				modelSpecId: model.id,
				candidateId: "published-candidate",
				candidateVersion: 8,
				environment: "dev",
				candidateStatus: "PUBLISHED",
				candidateUpdatedAt: "2026-08-17T03:30:19Z",
				currentImplementationRevision: 1,
				evidence: {
					candidateEntryId: "published-entry",
					modelSpecId: model.id,
					modelName: model.name,
					modelRevision: model.revision,
					targetRelation: "public.biz_ads_budget_kpi_v2",
					runStatus: "BUILT",
					relationState: "VERIFIED",
				},
			},
		]);
		apiMocks.getExecutionWorkspace.mockResolvedValue({
			planId: model.planId,
			state: "READY",
			bindings: [
				{
					id: "binding-1",
					version: 11,
					environment: "dev",
					state: "ONLINE",
					deploymentStatus: "ACTIVE",
					scheduleMode: "MANUAL_ONLY",
					desiredDeploymentChecksum: "deployed",
					deployedChecksum: "deployed",
					airflowDagId: "dts_plan_dev",
					airflowState: "OBSERVED",
					latestOperationalRun: {},
					latestRelation: { verified: true, exists: true },
					allowedActions: ["RUN_NOW"],
				},
			],
		} as PlanExecutionWorkspace);
		apiMocks.runExecutionNow.mockResolvedValue({
			pipelineRunGroupId: "run-group-2",
			bindingId: "binding-1",
			bindingVersion: 11,
			triggerType: "MANUAL",
			airflowDagId: "dts_plan_dev",
			airflowRunId: "airflow-run-2",
			status: "DISPATCHED",
			replayed: false,
		});

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="build" model={publishedModel} onClose={vi.fn()} />),
		);
		await flush();
		expect(button("再次运行并核验")).toBeUndefined();
		expect(container.textContent).toContain("当前版本已发布且没有改动，无需重新构建");
		expect(container.innerHTML).toContain(`href="/ops/instances?tab=schedule&amp;planId=${model.planId}"`);
		expect(apiMocks.runExecutionNow).not.toHaveBeenCalled();
		expect(apiMocks.compileLifecycle).not.toHaveBeenCalled();
		expect(apiMocks.createCandidate).not.toHaveBeenCalled();
	});

	it("allows a release reviewer to act from server duties without model-maintainer permission", async () => {
		const reviewPending = candidate("BATCH_WORKBENCH", "REVIEW_PENDING");
		apiMocks.getWorkbench.mockResolvedValue(workspace(["APPROVE", "REJECT"], reviewPending));
		apiMocks.approveCandidate.mockResolvedValue({ candidate: reviewPending });

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain={false} dialog="release" model={model} onClose={vi.fn()} />),
		);
		await flush();
		expect(button("审核通过")?.disabled).toBe(false);
		await act(async () => button("审核通过")?.click());

		expect(apiMocks.approveCandidate).toHaveBeenCalledWith(model.planId, reviewPending, "idem-1", "从模型工作台发布");
	});

	it.each([
		["BUILT", "RUN_QUALITY", "运行工程验证", "runQualityCandidate"],
		["QUALITY_PASSED", "SUBMIT_REVIEW", "提交发布评审", "submitReviewCandidate"],
		["REVIEW_PENDING", "APPROVE", "审核通过", "approveCandidate"],
		["REVIEW_PENDING", "REJECT", "驳回", "rejectCandidate"],
		["PARTIAL", "RETRY_PUBLICATION", "重试发布", "retryRegistrationCandidate"],
		["PUBLISHED", "ROLLBACK", "回滚发布", "rollbackCandidate"],
	] as const)(
		"dispatches %s candidate action %s from the release workflow",
		async (status, action, label, mockName) => {
			const current = candidate("BATCH_WORKBENCH", status);
			apiMocks.getWorkbench.mockResolvedValue(workspace([action], current));
			apiMocks[mockName].mockResolvedValue({ candidate: current });

			await act(async () =>
				root.render(<ModelWorkbenchDialog canMaintain dialog="release" model={model} onClose={vi.fn()} />),
			);
			await flush();
			await act(async () => button(label)?.click());

			expect(apiMocks[mockName]).toHaveBeenCalledWith(model.planId, current, "idem-1", "从模型工作台发布");
		},
	);
});

describe("stage gate dispatch", () => {
	it("binds submit check to DESIGNED instead of future RELEASE_READY blockers", async () => {
		apiMocks.getStageGates.mockResolvedValue([
			{
				modelSpecId: model.id,
				revision: model.revision,
				checksum: model.checksum,
				stage: "DESIGNED",
				status: "READY",
				blockers: [],
			},
			{
				modelSpecId: model.id,
				revision: model.revision,
				checksum: model.checksum,
				stage: "RELEASE_READY",
				status: "BLOCKED",
				blockers: [
					{
						code: "MODEL_SPEC_PERMISSION_EVIDENCE_STALE",
						field: "fields",
						message: "字段权限分级未完成",
						repairRoute: "/modeling/models/model-1?tab=governance",
					},
				],
			},
		] satisfies ModelSpecStageGate[]);

		await act(async () =>
			root.render(<ModelWorkbenchDialog canMaintain dialog="gates" model={model} onClose={vi.fn()} />),
		);
		await flush();

		expect(container.textContent).toContain("设计提交检查");
		expect(container.querySelectorAll("tbody tr.ant-table-row")).toHaveLength(1);
		expect(container.querySelector("tbody")?.textContent).toContain("DESIGNED");
		expect(container.textContent).not.toContain("MODEL_SPEC_PERMISSION_EVIDENCE_STALE");
	});
});

describe.skip("legacy advanced dbt draft lifecycle (replaced by the unified authoring facade)", () => {
	it("keeps generated dependency files read-only and commits the validated dependency checksum", async () => {
		apiMocks.getRepresentation.mockResolvedValue({
			allowedActions: ["OPEN_ADVANCED_DBT"],
			capabilityReasons: [],
			implementationRevision: 2,
			implementationChecksum: "impl-2",
			ownershipMode: "DBT_MANAGED",
		});
		apiMocks.createDbtDraft.mockResolvedValue({
			draftId: "draft-dependencies",
			planId: model.planId,
			modelSpecId: model.id,
			baseModelRevision: model.revision,
			baseModelChecksum: model.checksum,
			state: "DRAFT",
			etag: "e1",
			expiresAt: "2026-08-04T00:00:00Z",
			sourceBundle: {
				dependencyChecksum: "dependency-checksum",
				files: [
					{ path: "models/.dts_dependencies/sources.yml", content: "version: 2" },
					{ path: "models/budget.sql", content: "select 1" },
				],
			},
		});
		apiMocks.saveDbtFiles.mockResolvedValue({ etag: "e2", expiresAt: "2026-08-04T00:00:00Z" });
		apiMocks.validateDbtDraft.mockResolvedValue({
			draftId: "draft-dependencies",
			state: "VALIDATED",
			etag: "e3",
			expiresAt: "2026-08-04T00:00:00Z",
			validatedChecksum: "validated-checksum",
			diagnostics: [],
			proposedStructure: [],
			dependencyValidation: {
				dependencyChecksum: "dependency-checksum",
				matched: ["source.system.binding"],
				missing: [],
				undeclared: [],
			},
		});
		apiMocks.commitDbtDraft.mockResolvedValue({
			draftId: "draft-dependencies",
			modelSpecId: model.id,
			modelRevision: model.revision,
			modelChecksum: model.checksum,
			implementationId: "impl-1",
			implementationRevision: 3,
			implementationChecksum: "impl-3",
			artifactCount: 1,
			etag: "e4",
			dependencyChecksum: "dependency-checksum",
		});

		await act(async () => root.render(<AdvancedDbtWorkspace canMaintain model={model} onBack={vi.fn()} />));
		await flush();
		await act(async () => button("创建高级草稿")?.click());
		await flush();

		expect(container.textContent).toContain("系统依赖");
		expect(
			(
				container.querySelector(
					'textarea[aria-label="编辑 models/.dts_dependencies/sources.yml"]',
				) as HTMLTextAreaElement
			).disabled,
		).toBe(true);
		expect(button("删除文件")?.disabled).toBe(true);

		await act(async () => button("校验")?.click());
		await flush();
		expect(container.textContent).toContain("依赖关系已匹配 1 项");
		await act(async () => button("提交加工配置")?.click());
		await flush();
		expect(apiMocks.commitDbtDraft).toHaveBeenCalledWith(
			model.id,
			"draft-dependencies",
			expect.objectContaining({ dependencyChecksum: "dependency-checksum" }),
		);
	});

	it("does not request the technical representation for a read-only account", async () => {
		await act(async () => root.render(<AdvancedDbtWorkspace canMaintain={false} model={model} onBack={vi.fn()} />));
		await flush();

		expect(apiMocks.getRepresentation).not.toHaveBeenCalled();
		expect(container.textContent).toContain("无高级实现维护权限");
	});

	it("allows a new advanced draft from the prior implementation after the logical model advances", async () => {
		const priorImplementation = {
			...implementation,
			revision: model.revision - 1,
			modelChecksum: "prior-model-checksum",
		};
		apiMocks.getLifecycle.mockResolvedValue({ implementation: priorImplementation, artifacts: [], events: [] });
		apiMocks.getRepresentation.mockResolvedValue({
			allowedActions: ["OPEN_ADVANCED_DBT"],
			capabilityReasons: [],
			implementationRevision: null,
			implementationChecksum: null,
			ownershipMode: "DBT_MANAGED",
		});
		apiMocks.createDbtDraft.mockResolvedValue({
			draftId: "draft-forward",
			planId: model.planId,
			modelSpecId: model.id,
			baseModelRevision: model.revision,
			baseModelChecksum: model.checksum,
			baseImplementationRevision: priorImplementation.implementationRevision,
			baseImplementationChecksum: priorImplementation.implementationChecksum,
			state: "DRAFT",
			etag: "e1",
			expiresAt: "2026-08-04T00:00:00Z",
			sourceBundle: { files: [{ path: "models/budget.sql", content: "select 1" }] },
		});

		await act(async () => root.render(<AdvancedDbtWorkspace canMaintain model={model} onBack={vi.fn()} />));
		await flush();

		expect(apiMocks.getRepresentation).toHaveBeenCalledWith(model.id, {
			modelRevision: model.revision,
			representationScope: "TECHNICAL",
		});
		expect(button("创建高级草稿")?.disabled).toBe(false);
		await act(async () => button("创建高级草稿")?.click());
		await flush();
		expect(apiMocks.createDbtDraft).toHaveBeenCalledWith(
			model.id,
			expect.objectContaining({
				baseModelRevision: model.revision,
				baseImplementationRevision: priorImplementation.implementationRevision,
				baseImplementationChecksum: priorImplementation.implementationChecksum,
			}),
		);
	});

	it("uses the explicit target physical name when creating the first dbt implementation", async () => {
		apiMocks.getLifecycle.mockResolvedValue({ implementation: null, artifacts: [], events: [] });
		apiMocks.getRepresentation.mockResolvedValue({
			allowedActions: ["OPEN_ADVANCED_DBT"],
			capabilityReasons: [],
			implementationRevision: null,
			implementationChecksum: null,
			ownershipMode: "DBT_MANAGED",
		});
		apiMocks.createDbtDraft.mockResolvedValue({
			draftId: "draft-first",
			planId: model.planId,
			modelSpecId: model.id,
			baseModelRevision: model.revision,
			baseModelChecksum: model.checksum,
			state: "DRAFT",
			etag: "e1",
			expiresAt: "2026-08-04T00:00:00Z",
			sourceBundle: { files: [{ path: "models/biz_dwd_project_follow_up_v2.sql", content: "select 1" }] },
		});

		await act(async () =>
			root.render(
				<AdvancedDbtWorkspace
					canMaintain
					initialTargetPhysicalName="biz_dwd_project_follow_up_v2"
					model={model}
					onBack={vi.fn()}
				/>,
			),
		);
		await flush();

		const input = container.querySelector('input[aria-label="目标物理表名"]') as HTMLInputElement;
		expect(input.value).toBe("biz_dwd_project_follow_up_v2");
		expect(button("创建高级草稿")?.disabled).toBe(false);
		await act(async () => button("创建高级草稿")?.click());
		await flush();

		expect(apiMocks.createDbtDraft).toHaveBeenCalledWith(
			model.id,
			expect.objectContaining({
				baseImplementationRevision: null,
				targetPhysicalName: "biz_dwd_project_follow_up_v2",
			}),
		);
	});

	it("locks a committed draft and offers a new draft instead of allowing further edits", async () => {
		apiMocks.getRepresentation.mockResolvedValue({
			allowedActions: ["OPEN_ADVANCED_DBT"],
			capabilityReasons: [],
			implementationRevision: 2,
			implementationChecksum: "impl-2",
			ownershipMode: "DBT_MANAGED",
		});
		apiMocks.createDbtDraft.mockResolvedValue({
			draftId: "draft-1",
			planId: model.planId,
			modelSpecId: model.id,
			baseModelRevision: model.revision,
			baseModelChecksum: model.checksum,
			state: "DRAFT",
			etag: "e1",
			expiresAt: "2026-08-04T00:00:00Z",
			sourceBundle: { files: [{ path: "models/budget.sql", content: "select 1" }] },
		});
		apiMocks.saveDbtFiles.mockResolvedValue({ etag: "e2", expiresAt: "2026-08-04T00:00:00Z" });
		apiMocks.validateDbtDraft.mockResolvedValue({
			draftId: "draft-1",
			state: "VALIDATED",
			etag: "e3",
			expiresAt: "2026-08-04T00:00:00Z",
			validatedChecksum: "validated-1",
			diagnostics: [],
			proposedStructure: [],
		});
		apiMocks.commitDbtDraft.mockResolvedValue({
			draftId: "draft-1",
			modelSpecId: model.id,
			modelRevision: 4,
			modelChecksum: "model-4",
			implementationId: "impl-1",
			implementationRevision: 3,
			implementationChecksum: "impl-3",
			artifactCount: 2,
			etag: "e4",
		});

		await act(async () => root.render(<AdvancedDbtWorkspace canMaintain model={model} onBack={vi.fn()} />));
		await flush();
		expect(apiMocks.getRepresentation).toHaveBeenNthCalledWith(1, model.id, {
			modelRevision: model.revision,
			implementationRevision: implementation.implementationRevision,
			representationScope: "TECHNICAL",
		});
		await act(async () => button("创建高级草稿")?.click());
		await flush();
		await act(async () => button("校验")?.click());
		await flush();
		await act(async () => button("提交加工配置")?.click());
		await flush();

		expect(button("创建新草稿")).toBeDefined();
		expect(
			(container.querySelector('textarea[aria-label="编辑 models/budget.sql"]') as HTMLTextAreaElement).disabled,
		).toBe(true);
		// 草稿状态已从裸枚举改为本地化标签（dbtDraftStatusLabel）；JSX 换行会插入空白，先归一化。
		expect((container.textContent ?? "").replace(/\s/g, "")).toContain("状态：实现已提交");
		await act(async () => button("创建新草稿")?.click());
		await flush();
		expect(apiMocks.getRepresentation).toHaveBeenLastCalledWith(model.id, {
			modelRevision: 4,
			implementationRevision: 3,
			representationScope: "TECHNICAL",
		});
		expect(apiMocks.createDbtDraft).toHaveBeenLastCalledWith(
			model.id,
			expect.objectContaining({ baseModelRevision: 4, baseModelChecksum: "model-4" }),
		);
	});
});

describe("model-scoped historical release workspace", () => {
	it("uses the selected published model aggregate instead of the plan's other candidate", async () => {
		const own = { ...candidate("BATCH_WORKBENCH", "PUBLISHED"), id: "own-candidate", version: 7 };
		const foreign = {
			...candidate("BATCH_WORKBENCH", "PUBLISHED"),
			id: "foreign-candidate",
			entries: [{ ...own.entries[0], modelSpecId: secondModel.id }],
		};
		apiMocks.getWorkbench.mockResolvedValue(workspace(["ROLLBACK"], foreign));
		apiMocks.getDeliveryStatus.mockResolvedValue(deliveryStatusFor(workspace(["ROLLBACK"], own)));
		await act(async () => root.render(<ModelPublishDialog canMaintain mode="release" models={[model]} onClose={vi.fn()} />));
		await flush();
		expect(apiMocks.getDeliveryStatus).toHaveBeenCalledWith(model.id, "dev");
		expect(apiMocks.getWorkbench).not.toHaveBeenCalled();
		expect(button("回滚发布")).toBeDefined();
		await act(async () => root.render(<ModelPublishDialog canMaintain mode="release" models={[model]} onClose={vi.fn()} />));
		await flush();
		expect(button("回滚发布")).toBeDefined();
		expect(container.textContent).not.toContain("暂无发布单");
	});

	it("does not let a late old-environment response replace the new candidate", async () => {
		let resolveDev!: (status: ModelDeliveryStatus) => void;
		const pendingDev = new Promise<ModelDeliveryStatus>((resolve) => {
			resolveDev = resolve;
		});
		const current = {
			...candidate("BATCH_WORKBENCH", "PUBLISHED"),
			id: "prod-current",
			environment: "prod",
			version: 9,
		};
		apiMocks.getDeliveryStatus.mockImplementation((_id: string, env?: string) =>
			env === "dev"
				? pendingDev
				: Promise.resolve(deliveryStatusFor(workspace(["ROLLBACK"], current), model, env || "prod")),
		);
		await act(async () => root.render(<ModelPublishDialog canMaintain mode="release" models={[model]} onClose={vi.fn()} />));
		await flush();
		await act(async () => {
			const select = container.querySelector("select")!;
			select.value = "prod";
			select.dispatchEvent(new Event("change", { bubbles: true }));
		});
		await flush();
		expect(apiMocks.getDeliveryStatus).toHaveBeenCalledWith(model.id, "prod");
		expect(button("回滚发布")).toBeDefined();
		await act(async () =>
			resolveDev(deliveryStatusFor(workspace(["PUBLISH"], candidate("BATCH_WORKBENCH", "APPROVED")))),
		);
		await flush();
		expect(button("回滚发布")).toBeDefined();
		expect(button("确认发布")).toBeUndefined();
        await act(async () => button("回滚发布")?.click());
        expect(apiMocks.rollbackCandidate).toHaveBeenCalledWith(model.planId, current, "idem-1", expect.any(String));
        expect(apiMocks.previewMaterializationPlan).not.toHaveBeenCalled();
	});

	it.each(["revision", "checksum", "environment"])(
		"does not publish aggregate evidence with mismatched %s",
		async (field) => {
			const own = candidate("BATCH_WORKBENCH", "APPROVED");
			if (field === "revision") own.entries[0] = { ...own.entries[0], revision: model.revision - 1 };
			if (field === "checksum") own.entries[0] = { ...own.entries[0], checksum: "older-checksum" };
			if (field === "environment") own.environment = "test";
			apiMocks.getDeliveryStatus.mockResolvedValue(deliveryStatusFor(workspace(["PUBLISH"], own)));
			await act(async () => root.render(<ModelPublishDialog canMaintain mode="release" models={[model]} onClose={vi.fn()} />));
			await flush();
			expect(button("确认发布")).toBeUndefined();
			expect(apiMocks.publishCandidate).not.toHaveBeenCalled();
		},
	);

	it("does not run a historical published binding from a different selected environment", async () => {
		apiMocks.getDeliveryStatus.mockResolvedValue(deliveryStatusFor(workspace(["CREATE_CANDIDATE"], null)));
		apiMocks.getMaterializationStatuses.mockResolvedValue([
			{
				modelSpecId: model.id,
				environment: "test",
				candidateStatus: "PUBLISHED",
				candidateVersion: 7,
				evidence: { modelSpecId: model.id, modelRevision: model.revision },
			},
		]);
		apiMocks.getExecutionWorkspace.mockResolvedValue({
			planId: model.planId,
			state: "READY",
			bindings: [
				{
					id: "test-binding",
					environment: "test",
					allowedActions: ["RUN_NOW"],
					latestOperationalRun: {},
					latestRelation: {},
				},
			],
		});
		await act(async () =>
			root.render(
				<ModelPublishDialog
					canMaintain
					models={[{ ...model, status: "PUBLISHED" } as ModelSpecView]}
					onClose={vi.fn()}
				/>,
			),
		);
		await flush();
		expect(button("立即运行并核验")).toBeUndefined();
		expect(apiMocks.runExecutionNow).not.toHaveBeenCalled();
	});

	it("keeps a multi-model command scoped to its plan workspace", async () => {
		const both = {
			...candidate("BATCH_WORKBENCH", "APPROVED"),
			entries: [
				candidate("BATCH_WORKBENCH").entries[0],
				{ ...candidate("BATCH_WORKBENCH").entries[0], modelSpecId: secondModel.id },
			],
		};
		apiMocks.getWorkbench.mockResolvedValue(workspace(["PUBLISH"], both));
		apiMocks.getDeliveryStatus.mockResolvedValue(
			deliveryStatusFor(workspace(["ROLLBACK"], candidate("BATCH_WORKBENCH", "PUBLISHED"))),
		);
		await act(async () =>
			root.render(<ModelPublishDialog canMaintain mode="release" models={[model, secondModel]} onClose={vi.fn()} />),
		);
		await flush();
		expect(apiMocks.getWorkbench).toHaveBeenCalledWith(model.planId, { environment: "dev", modelSpecIds: [model.id, secondModel.id] });
		expect(apiMocks.getDeliveryStatus.mock.calls.every((args) => args.length === 1)).toBe(true);
		expect(button("确认发布")).toBeDefined();
		expect(button("回滚发布")).toBeUndefined();
	});
});
