// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { ReleaseProgress } from "@/api/modelReleaseProgressApi";
const api = vi.hoisted(() => ({
	progress: vi.fn(),
	build: vi.fn(),
	check: vi.fn(),
	inspect: vi.fn(),
	confirm: vi.fn(),
	publications: vi.fn(),
}));
vi.mock("@/api/modelReleaseProgressApi", () => ({
	getReleaseProgress: api.progress,
	startReleaseProgressBuild: api.build,
}));
vi.mock("@/api/odsPreparationApi", () => ({ inspectOdsTarget: api.inspect, confirmOdsData: api.confirm }));
vi.mock("@/api/modelSpecApi", () => ({ checkModels: api.check, listPlanExecutionPublications: api.publications }));
vi.mock("./useModelingAccess", () => ({ useModelingAuthorization: () => ({ data: { canReleaseModels: true } }) }));
vi.mock("./DeliveryContainer", () => ({
	DeliveryContainer: ({ children, embedded }: any) => <section data-embedded={String(embedded)}>{children}</section>,
}));
vi.mock("./ModelModuleFactsPanel", () => ({
	ModelModuleFactsPanel: ({ models }: { models?: ModelSpecView[] }) => (
		<span data-testid="facts-panel" data-model-count={String(models?.length ?? 1)}>
			独立运行事实
		</span>
	),
}));
import { ModelPublishDialog } from "./ModelPublishDialog";
import { releaseSelectionProblem, summarizeBuildNotice } from "./ModelReleaseProgressDialog";
const model = {
	id: "model-1",
	planId: "plan-1",
	name: "项目付款",
	revision: 2,
	checksum: "hash",
	compatibilityMode: "CANONICAL",
	contractVersion: 2,
} as ModelSpecView;
const version = { modelSpecId: model.id, revision: 2, implementationRevision: 1 };
const checkedModel = { ...version, modelName: model.name, issues: [] };
const progress = (): ReleaseProgress => ({
	environment: "dev",
	summary: "独立事实",
	primary: { action: "BUILD", label: "创建表结构", hint: null, candidateId: null, candidateVersion: null },
	models: [
		{
			modelSpecId: model.id,
			modelName: model.name,
			revision: 2,
			structure: "NONE",
			data: "NONE",
			waitingFor: [],
			candidateId: null,
			note: null,
		},
	],
});
let host: HTMLDivElement, root: Root;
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
	vi.clearAllMocks();
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
	api.progress.mockResolvedValue(progress());
	api.check.mockResolvedValue({
		models: [checkedModel],
		general: [],
		counts: {},
		canBuild: true,
		plan: { odsPreparation: [] },
	});
	api.build.mockResolvedValue({ started: true, structureBuild: null, progress: progress() });
	api.publications.mockResolvedValue([]);
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});
const clickBuild = async () => {
	const button = [...host.querySelectorAll("button")].find((item) => item.textContent === "创建表结构");
	expect(button).toBeDefined();
	await act(async () => button!.click());
};
it.each([false, true])("list and embedded wizard use the same structure command (embedded=%s)", async (embedded) => {
	await act(async () =>
		root.render(
			<ModelPublishDialog
				models={[model]}
				canMaintain
				step={embedded ? "verification" : undefined}
				onClose={() => {}}
			/>,
		),
	);
	expect(host.querySelector("section")?.dataset.embedded).toBe(String(embedded));
	await clickBuild();
	expect(api.build).not.toHaveBeenCalled();
	await clickBuild();
	expect(api.build).toHaveBeenCalledWith("plan-1", expect.any(String), {
		environment: "dev",
		modelSpecIds: [model.id],
		expectedVersions: [version],
	});
	expect(host.textContent).toContain("数据计算需另行确认运行计划");
});
it("retains the same command identity when the first response is uncertain", async () => {
	api.build.mockRejectedValueOnce(new Error("network"));
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	await clickBuild();
	await clickBuild();
	await clickBuild();
	expect(api.build.mock.calls[0][1]).toBe(api.build.mock.calls[1][1]);
});
it("can narrow an incompatible batch before checking and sends the same scope to the build", async () => {
	const research = { ...model, id: "research", name: "科研经费明细" };
	const value = progress();
	value.models.push({ ...value.models[0], modelSpecId: research.id, modelName: research.name, structure: "READY" });
	api.progress.mockResolvedValue(value);
	api.check.mockRejectedValueOnce(new Error("科研经费明细同时需要 V1、V2"));
	await act(async () => root.render(<ModelPublishDialog models={[model, research]} canMaintain onClose={() => {}} />));

	await clickBuild();
	expect(api.check).toHaveBeenCalledWith("plan-1", { environment: "dev", modelSpecIds: [model.id, research.id] });
	expect(host.textContent).toContain("科研经费明细同时需要 V1、V2");
	const scopeCheckbox = host.querySelector<HTMLInputElement>('[aria-label="本次构建 科研经费明细"]');
	expect(scopeCheckbox?.checked).toBe(true);
	await act(async () => scopeCheckbox!.click());
	expect(host.textContent).toContain("本次选择 1 / 2 个模型");

	await clickBuild();
	expect(api.check).toHaveBeenLastCalledWith("plan-1", { environment: "dev", modelSpecIds: [model.id] });
	expect(api.build).not.toHaveBeenCalled();
	await clickBuild();
	expect(api.build).toHaveBeenCalledWith("plan-1", expect.any(String), {
		environment: "dev",
		modelSpecIds: [model.id],
		expectedVersions: [version],
	});
	expect(host.textContent).toContain(research.name);
});
it("shows a failed data run without offering another structure build when structures are ready", async () => {
	const value = progress();
	value.primary.action = "NONE";
	value.primary.label = "表结构已就绪";
	value.models[0].structure = "READY";
	value.models[0].data = "FAILED";
	value.models[0].progress = {
		state: "NEEDS_ATTENTION",
		reasonCode: "MODEL_BUILD_FAILED",
		message: "运行未完成",
		taskId: null,
		executionId: null,
		upstreams: [],
		observedAt: null,
	};
	api.progress.mockResolvedValue(value);
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	expect(host.textContent).toContain("运行未完成");
	expect([...host.querySelectorAll("button")].find((item) => item.textContent === "表结构已就绪")?.disabled).toBe(true);
});

it.each([false, true])("offers the next data step after the selected table finishes building (embedded=%s)", async (embedded) => {
	const calculable = { ...model, modelType: "FACT", layer: "DWD", materialization: "table" } satisfies ModelSpecView;
	const ready = progress();
	ready.models[0].structure = "READY";
	ready.primary = { ...ready.primary, action: "NONE", label: "表结构已就绪" };
	api.build.mockResolvedValueOnce({ started: true, structureBuild: null, progress: ready });
	api.publications.mockResolvedValue([
		{
			candidateId: "candidate-1",
			candidateVersion: 1,
			environment: "dev",
			executionTargetKey: "postgres-primary",
			models: [],
			releaseIds: [],
			canDeploy: true,
			entries: [{ releaseId: "entry-1", modelSpecId: model.id, modelRevision: 2, name: model.name }],
		},
	]);
	await act(async () => root.render(<ModelPublishDialog models={[calculable]} canMaintain step={embedded ? "verification" : undefined} onClose={() => {}} />));
	const button = (label: string) => [...host.querySelectorAll("button")].find((item) => item.textContent === label);
	expect(button("重算预览")?.disabled).toBe(true);
	expect(button("重算预览")?.title).toBe("表结构还没在该环境建好，请先创建表结构");
	expect(host.textContent).not.toContain("表结构已建好");
	await clickBuild();
	await clickBuild();
	expect(button("重算预览")?.disabled).toBe(false);
	expect(host.textContent).toContain("表结构已建好。请同步默认加工任务");
	expect(api.publications).toHaveBeenCalledWith("plan-1");
	expect(button("加入加工任务")?.disabled).toBe(false);
});

it.each([
	["revision", "模型已有新版本，请先重新创建表结构"],
	["target", "请先读取该环境的构建进度"],
])("keeps build preview visible but disabled without current calculable evidence (%s)", async (variant, reason) => {
	const candidate = { ...model, modelType: "FACT", layer: "DWD", materialization: "table" } satisfies ModelSpecView;
	const value = progress();
	value.models[0].structure = "READY";
	if (variant === "revision") value.models[0].revision--;
	if (variant === "target") value.environment = "test";
	api.progress.mockResolvedValueOnce(value);
	await act(async () => root.render(<ModelPublishDialog models={[candidate]} canMaintain onClose={() => {}} />));
	const preview = [...host.querySelectorAll("button")].find((item) => item.textContent === "重算预览");
	expect(preview?.disabled).toBe(true);
	expect(preview?.title).toBe(reason);
	expect(host.textContent).not.toContain("表结构已建好");
	expect(api.publications).not.toHaveBeenCalled();
});
it("uses current implementation eligibility when the build selection mixes schema-only, table and view models", async () => {
	const table = { ...model, modelType: "FACT", layer: "DWD", materialization: "table", implementationSchemaOnly: true } satisfies ModelSpecView;
	const view = { ...table, id: "view", materialization: "view" };
	const schema = { ...table, id: "only-structure", implementationSchemaOnly: false };
	const value = progress();
	value.models = [table, view, schema].map((member) => ({
		...value.models[0], modelSpecId: member.id,
		structure: member === schema ? "BUILDING" : "READY",
		implementationSchemaOnly: member === schema,
	}));
	api.progress.mockResolvedValue(value);
	api.publications.mockResolvedValue([{ environment: "dev", executionTargetKey: "pg", canDeploy: true,
		entries: [{ modelSpecId: table.id }, { modelSpecId: view.id }] }]);
	await act(async () => root.render(<ModelPublishDialog models={[table, view, schema]} canMaintain onClose={() => {}} />));
	const button = (label: string) => [...host.querySelectorAll("button")].find((item) => item.textContent === label);
	expect(button("重算预览")?.disabled).toBe(false);
	expect(button("加入加工任务")?.disabled).toBe(false);
});

it.each(["READY", "FAILED"] as const)("checks a selected business view before opening its task scope (%s)", async (structure) => {
	const table = { ...model, modelType: "FACT", layer: "DWS", materialization: "table" } satisfies ModelSpecView;
	const view = { ...table, id: "view-1", name: "业务视图", materialization: "view" } satisfies ModelSpecView;
	const value = progress();
	value.models[0].structure = "READY";
	value.models.push({ ...value.models[0], modelSpecId: view.id, modelName: view.name, structure });
	api.progress.mockResolvedValue(value);
	api.publications.mockResolvedValue([{ environment: "dev", executionTargetKey: "pg", canDeploy: true,
		entries: [{ modelSpecId: view.id }] }]);
	const models = structure === "READY" ? [view] : [table, view];
	await act(async () => root.render(<ModelPublishDialog models={models} canMaintain onClose={() => {}} />));
	const buttons = [...host.querySelectorAll("button")];
	expect(buttons.find(item => item.textContent === "重算预览")?.disabled).toBe(structure !== "READY");
	expect(buttons.some(item => item.textContent === "加入加工任务" && !item.disabled)).toBe(structure === "READY");
});

it("enables structure repair when inspection finds an existing view needs its definition refreshed", async () => {
	const value = progress();
	value.primary.action = "NONE";
	value.primary.label = "表结构已就绪";
	value.models[0].structure = "READY";
	api.progress.mockResolvedValue(value);
	api.check.mockResolvedValueOnce({
		models: [{ ...checkedModel, targetAction: "CREATE" }],
		general: [],
		counts: {},
		canBuild: true,
		plan: { odsPreparation: [] },
	});
	api.build.mockResolvedValueOnce({ started: true, structureBuild: null, progress: value });
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	const inspect = [...host.querySelectorAll("button")].find((item) => item.textContent === "检查模型");
	await act(async () => inspect!.click());
	await clickBuild();
	expect(api.build).toHaveBeenCalledWith("plan-1", expect.any(String), {
		environment: "dev",
		modelSpecIds: [model.id],
		expectedVersions: [version],
	});
	expect([...host.querySelectorAll("button")].find((item) => item.textContent === "表结构已就绪")?.disabled).toBe(true);
});
it("shows the ODS receipt without a contradictory data-run status", async () => {
	const value = progress();
	value.models[0].structure = "READY";
	value.models[0].progress = {
		state: "READY",
		reasonCode: "ODS_DATA_READY",
		message: "接入成功",
		taskId: 48,
		executionId: 8,
		upstreams: [],
		observedAt: null,
	};
	api.progress.mockResolvedValue(value);
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	expect(host.textContent).toContain("接入成功");
	expect(host.textContent).not.toContain("尚未运行");
});
it("keeps historical and cross-plan selections out of the write entry", () => {
	expect(releaseSelectionProblem([{ ...model, compatibilityMode: "LEGACY" } as ModelSpecView])).toContain("历史只读");
	expect(releaseSelectionProblem([model, { ...model, id: "other", planId: "other-plan" }])).toContain("同一规划");
});

it.each([false, true])(
	"confirms the inspected historical table from the build or detail view (embedded=%s)",
	async (embedded) => {
		const value = progress();
		value.models[0].progress = {
			state: "NOT_READY",
			reasonCode: "ODS_HISTORY_CONFIRMATION_REQUIRED",
			message: "原表已复用 · 历史数据待确认",
			taskId: null,
			executionId: null,
			upstreams: [],
			observedAt: null,
		};
		api.progress.mockResolvedValue(value);
		api.inspect.mockResolvedValue({
			modelSpecId: model.id,
			managed: true,
			action: "REUSE",
			dataState: "EXISTING_UNVERIFIED",
			databaseName: "warehouse",
			schemaName: "public",
			tableName: "ods_budget",
			fingerprint: "snapshot",
		});
		api.confirm.mockResolvedValue({ dataState: "READY_CONFIRMED" });
		await act(async () =>
			root.render(
				<ModelPublishDialog
					models={[model]}
					canMaintain
					step={embedded ? "verification" : undefined}
					onClose={() => {}}
				/>,
			),
		);
		const click = async (text: string) => {
			const button = [...host.querySelectorAll("button")].find((item) => item.textContent === text);
			expect(button).toBeDefined();
			await act(async () => button!.click());
		};
		await click("核对历史数据");
		expect(host.textContent).toContain("warehouse.public.ods_budget");
		await click("确认使用此表的历史数据");
		expect(api.confirm).toHaveBeenCalledWith(model.id, "snapshot");
		expect(api.progress).toHaveBeenCalledTimes(2);
	},
);

it("does not render obsolete ODS ownership adoption controls or submit odsSelections (F3/S16/T02)", async () => {
	api.check.mockResolvedValueOnce({
		models: [checkedModel],
		general: [],
		counts: {},
		canBuild: true,
		plan: {
			odsPreparation: [
				{
					modelSpecId: model.id,
					modelName: model.name,
					databaseName: "warehouse",
					schemaName: "public",
					dataSourceId: "source",
					tableName: "ods_payment",
					blockers: ["ODS_TARGET_OWNERSHIP_REQUIRED"],
					review: {
						baseline: "original",
						maintainer: "NONE",
						departments: {},
						options: ["OBSERVE", "ADOPT"],
						defaultDecision: "ADOPT",
						replacementChanges: [],
					},
				},
			],
		},
	});
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	await clickBuild();
	expect(host.querySelector("fieldset select")).toBeNull();
	expect(host.textContent).not.toContain("将结构维护方设为此模型");
	await clickBuild();
	expect(api.build).toHaveBeenCalledWith("plan-1", expect.any(String), {
		environment: "dev",
		modelSpecIds: [model.id],
		expectedVersions: [version],
	});
	expect(api.build.mock.calls[0][2]).not.toHaveProperty("odsSelections");
});

it("shows read-only ODS physical table blockers without ownership claim controls (F3/S16/T02)", async () => {
	api.check.mockResolvedValueOnce({
		models: [checkedModel],
		general: [],
		counts: {},
		canBuild: false,
		plan: {
			odsPreparation: [
				{
					modelSpecId: model.id,
					modelName: model.name,
					databaseName: "warehouse",
					schemaName: "public",
					dataSourceId: "source",
					tableName: "ods_payment",
					blockers: ["ODS_MISSING_COLUMN:amount"],
					reasons: ["物理表 public.ods_payment 缺少下游模型所需字段 amount，请到数据集成补齐"],
				},
			],
		},
	});
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	await clickBuild();
	expect(host.textContent).toContain("引用 ODS 物理表只读检查");
	expect(host.textContent).toContain("物理表 public.ods_payment 缺少下游模型所需字段 amount");
	expect(host.querySelector("fieldset select")).toBeNull();
});

it("only submits a matching downstream table after the user confirms that table", async () => {
	api.check.mockResolvedValueOnce({
		models: [
			{
				modelSpecId: model.id,
				modelName: model.name,
				issues: [],
				reuseTarget: {
					databaseName: "warehouse",
					schemaName: "public",
					tableName: "dwd_old",
					objectId: 78,
					baseline: "old-table-78",
				},
			},
		],
		general: [],
		counts: {},
		canBuild: false,
		plan: { odsPreparation: [] },
	});
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	await clickBuild();
	expect(api.build).not.toHaveBeenCalled();
	expect(host.textContent).toContain("warehouse.public.dwd_old");
	const confirmation = host.querySelector('label.dmx-dialog-actions input[type="checkbox"]') as HTMLInputElement;
	expect(confirmation.checked).toBe(false);
	await act(async () => confirmation.click());
	await clickBuild();
	expect(api.build.mock.calls[0][2].reuseTargets).toEqual([{ modelSpecId: model.id, baseline: "old-table-78" }]);
});

it("skips a dependent old table without requiring reuse or losing choices after a version refresh", async () => {
	const child = { ...model, id: "dependent", name: "下游" };
	const independent = { ...model, id: "independent", name: "独立模型" };
	const preview = (revision: number) => ({
		models: [
			checkedModel,
			{
				...checkedModel,
				modelSpecId: child.id,
				modelName: child.name,
				upstreamModelIds: [model.id],
				reuseTarget: { databaseName: "db", schemaName: "public", tableName: "old", baseline: "oid-11", objectId: 11 },
			},
			{ ...checkedModel, modelSpecId: independent.id, modelName: independent.name, revision },
		],
		general: [],
		counts: {},
		canBuild: false,
		plan: { odsPreparation: [] },
	});
	api.check.mockResolvedValueOnce(preview(2)).mockResolvedValueOnce(preview(3));
	api.build.mockRejectedValueOnce({ response: { data: { code: "MODEL_BUILD_PREVIEW_VERSION_CHANGED" } } });
	await act(async () =>
		root.render(<ModelPublishDialog models={[model, child, independent]} canMaintain onClose={() => {}} />),
	);
	await clickBuild();
	const skip = host.querySelector("fieldset input") as HTMLInputElement;
	await act(async () => skip.click());
	expect(host.textContent).toContain("随上游跳过");
	expect(host.querySelector("label.dmx-dialog-actions input")).toBeNull();
	await clickBuild();
	expect(api.check).toHaveBeenCalledTimes(2);
	expect(skip.checked).toBe(true);
	expect(host.textContent).toContain("独立模型（设计 V2 → V3");
	await clickBuild();
	expect(api.build.mock.calls[1][2]).toMatchObject({
		skippedModelIds: [model.id, child.id],
		expectedVersions: expect.arrayContaining([{ ...version, modelSpecId: independent.id, revision: 3 }]),
	});
});

it("keeps build status as 构建完成 while displaying historical data confirmation for reused non-empty ODS tables", async () => {
	const odsModel = { ...model, modelType: "SOURCE" as const, layer: "ODS" as const };
	api.progress.mockResolvedValueOnce({
		environment: "dev",
		summary: "已构建完成",
		primary: { action: "NONE", label: "构建完成", hint: null, candidateId: null, candidateVersion: null },
		models: [
			{
				modelSpecId: odsModel.id,
				modelName: odsModel.name,
				revision: 2,
				structure: "READY",
				data: "NONE",
				waitingFor: [],
				candidateId: "cand-1",
				note: null,
				historyConfirmationRequired: true,
				current: { state: "READY", label: "构建完成", summary: "构建完成", updatedAt: null },
			},
		],
	});
	await act(async () => root.render(<ModelPublishDialog models={[odsModel]} canMaintain onClose={() => {}} />));
	expect(host.textContent).toContain("构建完成");
	expect(host.textContent).toContain("原表已复用 · 历史数据待确认");
	expect(host.textContent).toContain("核对历史数据");
});

it("submits recreateTargets when user confirms rebuilding a schema-changed derived table", async () => {
	api.check.mockResolvedValueOnce({
		models: [
			{
				...checkedModel,
				recreateTarget: {
					databaseName: "warehouse",
					schemaName: "public",
					tableName: "biz_dwd_budget",
					objectId: 91,
					baseline: "recreate-91",
				},
			},
		],
		general: [],
		counts: {},
		canBuild: false,
		plan: { odsPreparation: [] },
	});
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	await clickBuild();
	expect(api.build).not.toHaveBeenCalled();
	expect(host.textContent).toContain("warehouse.public.biz_dwd_budget");
	const confirmation = host.querySelector('label.dmx-dialog-actions input[type="checkbox"]') as HTMLInputElement;
	expect(confirmation.checked).toBe(false);
	await act(async () => confirmation.click());
	await clickBuild();
	expect(api.build.mock.calls[0][2].recreateTargets).toEqual([
		{ modelSpecId: model.id, baseline: "recreate-91", confirmEmptyRebuild: true },
	]);
});

it("requires explicit archive approval for a table at a view target", async () => {
	api.check.mockResolvedValueOnce({
		models: [{ ...checkedModel, recreateTarget: { mode: "ARCHIVE_FOR_VIEW", databaseName: "warehouse",
			schemaName: "sales", tableName: "prior_output", objectId: 19, baseline: "archive-19" } }],
		general: [], counts: {}, canBuild: false, plan: { odsPreparation: [] },
	});
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	await clickBuild();
	expect(api.build).not.toHaveBeenCalled();
	expect(host.textContent).toContain("旧数据保留");
	const approve = host.querySelector('label.dmx-dialog-actions input[type="checkbox"]') as HTMLInputElement;
	await act(async () => approve.click());
	await clickBuild();
	expect(api.build.mock.calls[0][2].recreateTargets).toEqual([
		{ modelSpecId: model.id, baseline: "archive-19", confirmArchiveForView: true },
	]);
});

it("names a blocked target even after all reviewable tables were confirmed", async () => {
	const other = { ...model, id: "other", name: "外部维护的表" };
	api.check.mockResolvedValueOnce({
		models: [checkedModel, { ...checkedModel, modelSpecId: other.id, modelName: other.name,
			targetTable: "external_output", targetAction: "REBUILD", reuseTarget: null, recreateTarget: null }],
		general: [], counts: {}, canBuild: false, plan: { odsPreparation: [] },
	});
	await act(async () => root.render(<ModelPublishDialog models={[model, other]} canMaintain onClose={() => {}} />));
	await clickBuild();
	await clickBuild();
	expect(api.build).not.toHaveBeenCalled();
	expect(host.textContent).toContain("1 个目标无法按当前模型构建（external_output）");
});

it("confirms reuse in bulk and submits only explicitly selected rebuilds", async () => {
	const rebuildOnly = { ...model, id: "rebuild-only", name: "待重建模型" };
	const either = { ...model, id: "either", name: "可复用或重建模型" };
	const target = { databaseName: "warehouse", schemaName: "public", objectId: 91 };
	api.check.mockResolvedValueOnce({
		models: [
			{ ...checkedModel, reuseTarget: { ...target, tableName: "reuse_only", baseline: "reuse-1" } },
			{
				...checkedModel,
				modelSpecId: rebuildOnly.id,
				modelName: rebuildOnly.name,
				recreateTarget: { ...target, tableName: "rebuild_only", baseline: "rebuild-2" },
			},
			{
				...checkedModel,
				modelSpecId: either.id,
				modelName: either.name,
				reuseTarget: { ...target, tableName: "either", baseline: "reuse-3" },
				recreateTarget: { ...target, tableName: "either", baseline: "rebuild-3" },
			},
		],
		general: [],
		counts: {},
		canBuild: false,
		plan: { odsPreparation: [] },
	});
	await act(async () =>
		root.render(<ModelPublishDialog models={[model, rebuildOnly, either]} canMaintain onClose={() => {}} />),
	);
	await clickBuild();

	const group = host.querySelector(".dmx-build-reuse-group")!;
	const bulk = [...group.querySelectorAll("button")].find((button) => button.textContent === "一键确认复用")!;
	const inputs = [...group.querySelectorAll<HTMLInputElement>('input[type="checkbox"]')];
	const checked = () => inputs.map((input) => input.checked);
	expect(group.textContent).not.toContain("一键全部按新模型重建");
	expect(checked()).toEqual([false, false, false, false]);
	await act(async () => bulk.click());
	expect(checked()).toEqual([true, false, true, false]);
	await clickBuild();
	expect(api.build).not.toHaveBeenCalled();

	await act(async () => inputs[3].click());
	await act(async () => bulk.click());
	expect(checked()).toEqual([true, false, false, true]);
	const skip = [...host.querySelectorAll("fieldset label")]
		.find((label) => label.textContent?.includes(rebuildOnly.name))!
		.querySelector("input")!;
	await act(async () => skip.click());
	await clickBuild();
	expect(api.build.mock.calls[0][2]).toMatchObject({
		reuseTargets: [{ modelSpecId: model.id, baseline: "reuse-1" }],
		recreateTargets: [{ modelSpecId: either.id, baseline: "rebuild-3", confirmEmptyRebuild: true }],
		skippedModelIds: [rebuildOnly.id],
	});
});

it("passes WITH_MISSING_UPSTREAMS strategy to check and build when checked", async () => {
	await act(async () => root.render(<ModelPublishDialog models={[model]} canMaintain onClose={() => {}} />));
	const upstreamToggle = [...host.querySelectorAll("label")].find((label) =>
		label.textContent?.includes("一并构建未就绪的上游模型"),
	)?.querySelector("input") as HTMLInputElement;
	expect(upstreamToggle).toBeDefined();
	await act(async () => upstreamToggle.click());
	await clickBuild();
	expect(api.check).toHaveBeenCalledWith("plan-1", {
		environment: "dev",
		modelSpecIds: [model.id],
		strategy: "WITH_MISSING_UPSTREAMS",
	});
	await clickBuild();
	expect(api.build).toHaveBeenCalledWith("plan-1", expect.any(String), {
		environment: "dev",
		modelSpecIds: [model.id],
		strategy: "WITH_MISSING_UPSTREAMS",
		expectedVersions: [version],
	});
});

it("merges facts panels, history confirmations, derived target confirmations, and notices for multi-model builds", async () => {
	const batch = Array.from({ length: 6 }, (_, index) => ({
		...model,
		id: `model-${index + 1}`,
		name: `模型_${index + 1}`,
	}));
	api.progress.mockResolvedValue({
		environment: "dev",
		summary: "批量",
		primary: { action: "BUILD", label: "创建表结构", hint: null, candidateId: null, candidateVersion: null },
		models: batch.map((item, index) => ({
			modelSpecId: item.id,
			modelName: item.name,
			revision: 2,
			structure: index < 2 ? "READY" : "NONE",
			data: "NONE",
			waitingFor: [],
			candidateId: null,
			note: null,
			historyConfirmationRequired: index < 2,
		})),
	});
	api.check.mockResolvedValue({
		models: batch.map((item, index) => ({
			modelSpecId: item.id,
			modelName: item.name,
			revision: 2,
			implementationRevision: 1,
			issues: [],
			...(index < 2
				? {
						reuseTarget: {
							databaseName: "warehouse",
							schemaName: "public",
							tableName: `dwd_${index + 1}`,
							objectId: 10 + index,
							baseline: `reuse-${index + 1}`,
						},
					}
				: {}),
		})),
		general: [],
		counts: {},
		canBuild: false,
		plan: { odsPreparation: [] },
	});

	await act(async () => root.render(<ModelPublishDialog models={batch} canMaintain onClose={() => {}} />));

	const factsPanels = host.querySelectorAll('[data-testid="facts-panel"]');
	expect(factsPanels).toHaveLength(1);
	expect(factsPanels[0].getAttribute("data-model-count")).toBe("6");
	expect(host.querySelectorAll(".dmx-build-history-card")).toHaveLength(1);
	expect(host.textContent).toContain("历史数据待确认（共 2 个复用原表的 ODS 模型）");
	expect(host.textContent).toContain("共 6 个模型");

	await clickBuild();
	expect(host.querySelector(".dmx-build-skip-disclosure")).not.toBeNull();
	expect(host.querySelectorAll(".dmx-build-reuse-group")).toHaveLength(1);

	await clickBuild();
	expect(api.build).not.toHaveBeenCalled();
	expect(host.textContent).toContain("还有 2 张已有派生表未确认处理方式");
});

it("merges repeated KEEP and SKIPPED target notices in summarizeBuildNotice", () => {
	const notice = summarizeBuildNotice(
		true,
		[
			{ modelSpecId: "1", modelName: "m1", action: "KEEP" },
			{ modelSpecId: "2", modelName: "m2", action: "KEEP" },
			{ modelSpecId: "3", modelName: "m3", action: "SKIPPED", reason: "随上游跳过" },
			{ modelSpecId: "4", modelName: "m4", action: "SKIPPED", reason: "随上游跳过" },
		],
		(target) => target.modelName,
		(target) => target.reason || "",
	);
	expect(notice).toBe(
		"表结构构建请求已提交。数据计算需另行确认运行计划。 共 2 个模型已复用，保留现有数据（m1、m2）。 共 2 个模型已跳过（随上游跳过：m3、m4）。",
	);
});
