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
	buildCandidate: vi.fn(),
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
	buildReleaseCandidate: apiMocks.buildCandidate,
	// The build dialog reads trial-build waits; these tests have none.
	listBuildWaits: vi.fn(async () => []),
	cancelReleaseCandidate: apiMocks.cancelCandidate,
	createReleaseCandidate: apiMocks.createCandidate,
	createReplacementReleaseCandidate: apiMocks.createReplacementCandidate,
	getPlanExecutionWorkspace: apiMocks.getExecutionWorkspace,
	getModelSpec: apiMocks.getModelSpec,
	getModelMaterializationStatuses: apiMocks.getMaterializationStatuses,
	getModelServingSyncStatuses: apiMocks.getServingSyncStatuses,
	previewMaterializationPlan: apiMocks.previewMaterializationPlan,
	// The dialog checks through one request; these tests describe the plan part, so the check wraps the plan preview.
	checkModels: vi.fn(
		async (planId: string, data: { environment: string; modelSpecIds: string[]; strategy?: string }) => {
			const plan = await apiMocks.previewMaterializationPlan(planId, {
				environment: data.environment,
				requestedModelSpecIds: data.modelSpecIds,
				strategy: data.strategy,
			});
			const general = (plan?.blockers || []).map((blocker: { code: string; message: string }) => ({
				category: blocker.code === "ODS_UPSTREAM_DATA_NOT_READY" ? "WAIT_DATA" : "MODEL_CHANGE",
				code: blocker.code,
				message: `${blocker.code}：${blocker.message}`,
				blocking: blocker.code !== "ODS_UPSTREAM_DATA_NOT_READY",
			}));
			return {
				checksum: "c".repeat(64),
				checkedAt: "2026-11-02T00:00:00Z",
				canBuild: general.every((issue: { blocking: boolean }) => !issue.blocking),
				waitingForData: general.some((issue: { category: string }) => issue.category === "WAIT_DATA"),
				counts: {},
				models: [],
				general,
				plan,
			};
		},
	),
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

	// The standalone build and release dialogs are covered by ModelReleaseProgressDialog.test.tsx: the server now
	// chooses the next action, so the client-side recovery and dispatch cases that used to live here are gone.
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

vi.mock("./useModelingAccess", async (original) => ({
	...(await original<typeof import("./useModelingAccess")>()),
	useModelingAuthorization: () => ({ data: { canModel: true, canReleaseModels: true } }),
}));
