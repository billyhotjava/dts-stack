// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { DimensionDefinitionView } from "@/features/modeling/contracts/dimensionDefinitionContract";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelWorkbenchCatalogList } from "./ModelWorkbenchCatalogList";

// 整树渲染在并行跑批下会超过 vitest 默认的 5s（单跑 <2s），放宽文件级超时避免假红。
vi.setConfig({ testTimeout: 20_000 });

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
	getDeliveryStatus: vi.fn(),
	getSummaries: vi.fn(),
	listWorkbenchCatalogPage: vi.fn(),
}));
const accessState = vi.hoisted(() => ({ denied: false, unavailable: false }));
vi.mock("./useModelingAccess", () => ({
	useModelingAuthorization: () => ({ data: { canModel: true, canReleaseModels: true } }),
	useModelAccess: (ids: string[]) => ({
		isError: accessState.unavailable,
		data: Object.fromEntries(ids.map((id) => [id, { canEdit: !accessState.denied, canManage: !accessState.denied }])),
	}),
}));
const routerPush = vi.hoisted(() => vi.fn());
const planDepartmentState = vi.hoisted(() => ({ value: new Map<string, unknown>() }));
vi.mock("./useModelPlanDepartments", async (importOriginal) => ({
	...(await importOriginal<typeof import("./useModelPlanDepartments")>()),
	useModelPlanDepartments: () => planDepartmentState.value,
}));

vi.mock("@/api/modelSpecApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelSpecApi")>()),
	listModelWorkbenchCatalogPage: apiMocks.listWorkbenchCatalogPage,
}));
vi.mock("@/api/modelDeliveryStatusApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelDeliveryStatusApi")>()),
	getModelDeliveryStatus: apiMocks.getDeliveryStatus,
	getModelWorkbenchSummaries: apiMocks.getSummaries,
}));

vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: routerPush }) }));

let container: HTMLDivElement;
let root: Root;

const draftModel = {
	id: "model-draft",
	name: "日期维度表",
	modelType: "DIMENSION",
	layer: "DWD",
	status: "DRAFT",
	revision: 2,
	checksum: "chk-draft",
	compatibilityMode: "CANONICAL",
	domainId: "domain-1",
	planId: "plan-1",
	updatedAt: "2026-11-18T09:30:00Z",
	implementationPolicy: { physicalName: "dim_date", loadStrategy: "FULL", partitionFields: [] },
} as ModelSpecView;
const publishedModel = {
	...draftModel,
	id: "model-published",
	name: "订单明细表",
	modelType: "FACT",
	status: "PUBLISHED",
	checksum: "chk-pub",
	updatedAt: "2026-11-20T14:15:00Z",
	implementationPolicy: { physicalName: "dwd_order_detail", loadStrategy: "FULL", partitionFields: [] },
} as ModelSpecView;
const emptyDeliveryStatus = {
	modelRevision: 2,
	candidate: null,
	steps: [
		{ key: "materialization", state: "NOT_STARTED", matchesCurrentTarget: false, resourceId: null },
		{ key: "quality", state: "NOT_STARTED", matchesCurrentTarget: false, resourceId: null },
		{ key: "publication", state: "NOT_STARTED", matchesCurrentTarget: false, resourceId: null },
		{ key: "catalog", state: "UNKNOWN", matchesCurrentTarget: false, resourceId: null },
		{ key: "analysis", state: "UNKNOWN", matchesCurrentTarget: false, resourceId: null },
	],
} as never;

// F15 K1 summary row: the latest build of the current revision and the latest published version.
const summaryFor = (id: string, buildState?: string, publishedRevision?: number) => ({
	modelSpecId: id,
	modelRevision: 2,
	modelChecksum: null,
	readState: "OK",
	reasonCode: null,
	progress: {
		state:
			buildState === "SUCCEEDED"
				? "READY"
				: buildState === "RUNNING"
					? "PROCESSING"
					: buildState === "FAILED"
						? "NEEDS_ATTENTION"
						: "NOT_READY",
		reasonCode: "TEST",
		message:
			buildState === "SUCCEEDED"
				? "构建完成"
				: buildState === "RUNNING"
					? "正在构建数据"
					: buildState === "FAILED"
						? "构建失败"
						: "尚未构建",
		taskId: null,
		executionId: null,
		upstreams: [],
		observedAt: null,
	},
	build: buildState
		? {
				state: buildState,
				reasonCode: null,
				modelSpecId: id,
				modelRevision: 2,
				modelChecksum: "checksum",
				implementationRevision: 1,
				implementationChecksum: null,
				buildMode: "DATA_BUILD",
				environment: "dev",
				candidateId: null,
				runGroupId: null,
				targetRelation: "public.orders",
				matchesCurrentTarget: true,
				observedAt: null,
			}
		: null,
	publishedReadState: "OK",
	published: publishedRevision
		? {
				releaseId: `release-${id}`,
				modelRevision: publishedRevision,
				environment: "prod",
				publishedAt: "2026-09-20T02:00:00Z",
			}
		: null,
});

const currentDimension = {
	id: "dimension-current",
	name: "日期",
	systemCode: "DIM_DATE",
	domainId: "domain-1",
	status: "CURRENT",
	revision: 3,
} as DimensionDefinitionView;

beforeEach(() => {
	planDepartmentState.value = new Map();
	accessState.denied = false;
	accessState.unavailable = false;
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	apiMocks.getDeliveryStatus.mockReset();
	apiMocks.getDeliveryStatus.mockResolvedValue(emptyDeliveryStatus);
	apiMocks.getSummaries.mockReset();
	apiMocks.getSummaries.mockImplementation(async (ids: string[]) => ids.map((id) => summaryFor(id)));
	routerPush.mockReset();
	apiMocks.listWorkbenchCatalogPage.mockReset();
	const content = [
		{
			kind: "DIMENSION_DEFINITION",
			id: currentDimension.id,
			name: currentDimension.name,
			code: currentDimension.systemCode,
			planId: null,
			domainId: currentDimension.domainId,
			objectType: "DIMENSION_DEFINITION",
			layer: null,
			status: currentDimension.status,
			revision: currentDimension.revision,
		},
		...[draftModel, publishedModel].map((model) => ({
			kind: "MODEL_SPEC" as const,
			id: model.id,
			name: model.name,
			code: model.implementationPolicy?.physicalName || "—",
			planId: model.planId,
			domainId: model.domainId,
			objectType: model.modelType,
			layer: model.layer,
			status: model.status,
			revision: model.revision,
		})),
	];
	apiMocks.listWorkbenchCatalogPage.mockImplementation(
		async (params: { query?: string; page: number; size: number }) => {
			const query = params.query?.toLowerCase();
			const filtered = query
				? content.filter((entry) =>
						[entry.name, entry.code, entry.objectType, entry.status].join(" ").toLowerCase().includes(query),
					)
				: content;
			return {
				content: filtered,
				totalElements: filtered.length,
				page: params.page,
				size: params.size,
				totalPages: filtered.length ? Math.ceil(filtered.length / params.size) : 0,
			};
		},
	);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

describe("ModelWorkbenchCatalogList", () => {
	it.each(["selected-plan", null])("keeps department catalog queries within %s", async (scopePlanId) => {
		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					scopePlanId={scopePlanId}
					canMaintain
					dimensions={[]}
					domains={[]}
					failureMessage=""
					models={[]}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		if (scopePlanId)
			expect(apiMocks.listWorkbenchCatalogPage).toHaveBeenCalledWith(expect.objectContaining({ planId: scopePlanId }));
		else expect(apiMocks.listWorkbenchCatalogPage).not.toHaveBeenCalled();
		expect(container.querySelector('[aria-label="按规划筛选"]')).toBeNull();
		// S10DC-171: a department without a public layer is an empty state, never a paging outage.
		expect(container.textContent).not.toContain("分页服务暂不可用");
		if (!scopePlanId) expect(container.textContent).toContain("当前部门暂无模型");
	});

    it("filters locally loaded unplanned drafts by backend readiness before paging", async () => {
        apiMocks.getSummaries.mockImplementation(async (ids: string[]) => ids.map(id => summaryFor(id,id===draftModel.id?"SUCCEEDED":"FAILED")));
        await act(async () => root.render(<ModelWorkbenchCatalogList
            busy={false} scopePlanId={null} canMaintain dimensions={[]} domains={[]} failureMessage=""
            models={[draftModel,publishedModel]} onCloneDimension={vi.fn()} onChooseDimension={vi.fn()}
            onChooseModel={vi.fn()} onCreate={vi.fn()} onGoToGraphDimension={vi.fn()} onGoToGraphModel={vi.fn()}
            onMaterialize={vi.fn()} onRefresh={vi.fn()} onRemoveDimension={vi.fn()} onRemoveModel={vi.fn()} onRemoveModels={vi.fn()}
        />));
        const select=container.querySelector<HTMLSelectElement>('select[aria-label="按状态筛选"]');
        await act(async () => {
            if(select){select.value="READY";select.dispatchEvent(new Event("change",{bubbles:true}));}
            await new Promise(resolve=>setTimeout(resolve,20));
        });
        await act(async () => {await new Promise(resolve=>setTimeout(resolve,20));});
        const rows=Array.from(container.querySelectorAll("tbody tr")).map(row=>row.textContent);
        expect(rows.some(text=>text?.includes(draftModel.name))).toBe(true);
        expect(rows.some(text=>text?.includes(publishedModel.name))).toBe(false);
        expect(apiMocks.listWorkbenchCatalogPage).not.toHaveBeenCalled();
    });

	it("still reports a real paging outage for a department that has a public layer", async () => {
		apiMocks.listWorkbenchCatalogPage.mockRejectedValueOnce(new Error("503"));
		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					scopePlanId="selected-plan"
					canMaintain
					dimensions={[]}
					domains={[]}
					failureMessage=""
					models={[]}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		expect(container.textContent).toContain("分页服务暂不可用");
		expect(container.textContent).not.toContain("当前部门暂无模型");
	});

	it("shows searchable records with explicit edit and view actions", async () => {
		const onChooseModel = vi.fn();
		const onChooseDimension = vi.fn();
		const onCreate = vi.fn();
		const onRemoveModel = vi.fn();
		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[currentDimension]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={[draftModel, publishedModel]}
					onCloneDimension={vi.fn()}
					onChooseDimension={onChooseDimension}
					onChooseModel={onChooseModel}
					onCreate={onCreate}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={onRemoveModel}
					onRemoveModels={vi.fn()}
				/>,
			),
		);

		expect(container.textContent).not.toContain("进入目录编辑器");
		const create = Array.from(container.querySelectorAll("button")).find((button) => button.textContent === "新建模型");
		expect(create).toBeDefined();
		await act(async () => create?.click());
		const createDimensionTable = Array.from(container.querySelectorAll("button")).find(
			(button) => button.textContent === "创建维度表",
		);
		await act(async () => createDimensionTable?.click());
		expect(onCreate).toHaveBeenCalledWith("dimension-table", "");

		expect(container.textContent).toContain("日期维度表");
		expect(container.textContent).toContain("dim_date");
		expect(container.textContent).toContain("订单明细表");
		expect(container.textContent).toContain("dwd_order_detail");
		expect(container.textContent).toContain("日期");
		const headers = Array.from(container.querySelectorAll("th")).map((th) => th.textContent?.trim() || "");
		expect(headers).toEqual(["", "模型", "数据域", "版本与更新", "结构与运行", "操作"]);
		// antd 给“恰好两个汉字”的带边框按钮自动插空格（打开 → 打 开），比对前先去掉空白。
		const label = (button: Element) => (button.textContent ?? "").replace(/\s/g, "");
		const opens = Array.from(container.querySelectorAll("tbody tr td:last-child button")).filter(
			(button) => label(button) === "打开",
		);
		expect(opens).toHaveLength(2);
		expect(onChooseDimension).not.toHaveBeenCalled();
		const draftModelRow = Array.from(container.querySelectorAll("tr")).find((row) =>
			row.textContent?.includes("日期维度表"),
		);
		const draftRowButtons = Array.from(draftModelRow?.querySelectorAll("td:last-child button") || []);
		expect(draftRowButtons.length).toBeLessThanOrEqual(3);
		expect(draftRowButtons.map(label)).toEqual(["打开", "版本记录", "删除"]);
		await act(async () => draftRowButtons[0]?.click());
		expect(onChooseModel).toHaveBeenCalledWith(draftModel);
		const publishedModelRow = Array.from(container.querySelectorAll("tr")).find((row) =>
			row.textContent?.includes("订单明细表"),
		);
		const publishedOpen = Array.from(publishedModelRow?.querySelectorAll("td:last-child button") || []).find(
			(button) => label(button) === "打开",
		);
		await act(async () => publishedOpen?.click());
		expect(onChooseModel).toHaveBeenCalledWith(publishedModel);
		expect(Array.from(draftModelRow?.querySelectorAll("button") || []).map(label)).not.toContain("归档");
		expect(Array.from(publishedModelRow?.querySelectorAll("button") || []).map(label)).toContain("删除");
		expect(Array.from(publishedModelRow?.querySelectorAll("button") || []).map(label)).not.toContain("归档");

		const sortSelect = container.querySelector<HTMLSelectElement>('select[aria-label="模型排序"]');
		expect(sortSelect?.value).toBe("updatedAt,desc");
		expect(apiMocks.listWorkbenchCatalogPage).toHaveBeenCalledWith(expect.objectContaining({ sort: "updatedAt,desc" }));
		await act(async () => {
			if (sortSelect) {
				sortSelect.value = "name,asc";
				sortSelect.dispatchEvent(new Event("change", { bubbles: true }));
			}
		});
		expect(apiMocks.listWorkbenchCatalogPage).toHaveBeenLastCalledWith(expect.objectContaining({ sort: "name,asc", page: 0 }));

		const statusFilter = container.querySelector<HTMLSelectElement>('select[aria-label="按状态筛选"]');
		expect(statusFilter?.options[0]?.textContent).toBe("全部状态");
		expect(Array.from(statusFilter?.options || []).map((option) => option.textContent)).toEqual([
			"全部状态",
			"草稿",
			"构建中",
			"构建完成",
			"构建失败",
		]);
		await act(async () => {
			if (statusFilter) {
				statusFilter.value = "READY";
				statusFilter.dispatchEvent(new Event("change", { bubbles: true }));
			}
		});
		expect(apiMocks.listWorkbenchCatalogPage).toHaveBeenLastCalledWith(expect.objectContaining({ status: "READY", page: 0 }));
		await act(async () => {
			if (statusFilter) {
				statusFilter.value = "";
				statusFilter.dispatchEvent(new Event("change", { bubbles: true }));
			}
		});

		const search = container.querySelector<HTMLInputElement>('input[aria-label="搜索模型列表"]');
		await act(async () => {
			if (!search) return;
			const valueSetter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
			valueSetter?.call(search, "订单");
			search.dispatchEvent(new Event("input", { bubbles: true }));
		});
		expect(container.textContent).not.toContain("日期维度表");
		expect(container.textContent).toContain("订单明细表");
	});

	it.each(["individual", "page"])("selects models with per-action eligibility and skips cross-plan models in batch deploy (%s)", async (selection) => {
		const onMaterialize = vi.fn();
		const otherPlanModel = { ...publishedModel, id: "other-plan-model", name: "其他规划模型", planId: "plan-2" };
		const originalPage = await apiMocks.listWorkbenchCatalogPage({ page: 0, size: 10 });
		apiMocks.listWorkbenchCatalogPage.mockResolvedValue({
			...originalPage,
			content: [
				...originalPage.content,
				{
					kind: "MODEL_SPEC",
					id: otherPlanModel.id,
					name: otherPlanModel.name,
					code: "dwd_other",
					planId: otherPlanModel.planId,
					domainId: otherPlanModel.domainId,
					objectType: otherPlanModel.modelType,
					layer: otherPlanModel.layer,
					status: otherPlanModel.status,
					revision: otherPlanModel.revision,
				},
			],
			totalElements: originalPage.totalElements + 1,
		});
		apiMocks.getSummaries.mockImplementation(async (ids: string[]) => ids.map((id) => summaryFor(id, "SUCCEEDED")));

		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[currentDimension]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={[draftModel, publishedModel, otherPlanModel]}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={onMaterialize}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		await act(async () => Promise.resolve());

		expect(container.textContent).toContain("构建完成");
		const dateSelection = container.querySelector<HTMLInputElement>('input[aria-label="选择 日期维度表"]');
		const orderSelection = container.querySelector<HTMLInputElement>('input[aria-label="选择 订单明细表"]');
		const otherSelection = container.querySelector<HTMLInputElement>('input[aria-label="选择 其他规划模型"]');
		if (selection === "individual") {
			await act(async () => dateSelection?.click());
			await act(async () => orderSelection?.click());
			await act(async () => otherSelection?.click());
		} else {
			await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择当前页"]')?.click());
		}
		// Per-action selection allows cross-plan selection (all 3 deletable), while deploy skips the cross-plan model.
		expect(otherSelection?.checked).toBe(true);
		const deployBtn = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("批量部署结构（2）"),
		);
		expect(deployBtn).toBeDefined();
		await act(async () => deployBtn?.click());
		expect(document.body.textContent).toContain("已选 3 个模型，可执行 2 个，跳过 1 个");
		const confirmDeploy = Array.from(document.body.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("确认进入结构部署（2）"),
		);
		await act(async () => confirmDeploy?.click());

		expect(onMaterialize).toHaveBeenCalledWith([draftModel, publishedModel]);
	});

	it("reads build and published summaries for the page in one request without other modules", async () => {
		apiMocks.getSummaries.mockImplementation(async (ids: string[]) =>
			ids.map((id) => (id === publishedModel.id ? summaryFor(id, "SUCCEEDED", 1) : summaryFor(id))),
		);

		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[currentDimension]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={[draftModel, publishedModel]}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		await act(async () => Promise.resolve());

		expect(apiMocks.getSummaries).toHaveBeenCalledTimes(1);
		expect(apiMocks.getSummaries).toHaveBeenCalledWith(
			[draftModel.id, publishedModel.id],
			undefined,
			expect.any(AbortSignal),
		);
		expect(apiMocks.getDeliveryStatus).not.toHaveBeenCalled();
		const row = (name: string) =>
			Array.from(container.querySelectorAll("tr")).find((item) => item.textContent?.includes(name));
		expect(row("订单明细表")?.textContent).toContain("构建完成");
		expect(row("日期维度表")?.textContent).toContain("草稿");
		expect(container.textContent).not.toContain("发布情况");
		expect(container.textContent).not.toContain("资产已登记");
		expect(container.textContent).not.toContain("分析准备");
	});

	it("requests a server page and preserves model selection while paging", async () => {
		const models = Array.from({ length: 11 }, (_, index) => ({
			...draftModel,
			id: `model-${index + 1}`,
			name: `模型 ${index + 1}`,
		})) as ModelSpecView[];
		const entry = (model: ModelSpecView) => ({
			kind: "MODEL_SPEC" as const,
			id: model.id,
			name: model.name,
			code: "—",
			planId: model.planId,
			domainId: model.domainId,
			objectType: model.modelType,
			layer: model.layer,
			status: model.status,
			revision: model.revision,
		});
		apiMocks.listWorkbenchCatalogPage
			.mockResolvedValueOnce({
				content: models.slice(0, 10).map(entry),
				totalElements: 11,
				page: 0,
				size: 10,
				totalPages: 2,
			})
			.mockResolvedValueOnce({
				content: [{ ...entry(models[10]), revision: 3 }],
				totalElements: 11,
				page: 1,
				size: 10,
				totalPages: 2,
			});
		const onMaterialize = vi.fn();

		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={models}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={onMaterialize}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		await act(async () => Promise.resolve());

		const selectPage = container.querySelector<HTMLInputElement>('input[aria-label="选择当前页"]');
		await act(async () => selectPage?.click());
		expect(container.textContent).toContain("批量部署结构（10）");
		const next = container.querySelector<HTMLElement>(".ant-pagination-next");
		await act(async () => next?.dispatchEvent(new MouseEvent("click", { bubbles: true })));
		await act(async () => Promise.resolve());

		expect(apiMocks.listWorkbenchCatalogPage).toHaveBeenLastCalledWith(expect.objectContaining({ page: 1, size: 10 }));
		const last = container.querySelector<HTMLInputElement>('input[aria-label="选择 模型 11"]');
		expect(
			Array.from(last?.closest("tr")?.querySelectorAll("td") ?? []).some((cell) => cell.textContent?.includes("V3")),
		).toBe(true);
		await act(async () => last?.click());
		const deployBtn = Array.from(container.querySelectorAll("button")).find((button) =>
			button.textContent?.includes("批量部署结构（11）"),
		);
		await act(async () => deployBtn?.click());
		const confirmDeploy = Array.from(document.body.querySelectorAll("button")).find((button) =>
			button.textContent?.includes("确认进入结构部署（11）"),
		);
		await act(async () => confirmDeploy?.click());

		expect(onMaterialize).toHaveBeenCalledWith(models);
	});

	it("uses the server status matches for cross-page selection and keeps empty results unselectable", async () => {
		const readyModels = Array.from({ length: 11 }, (_, index) => ({
			...draftModel,
			id: `ready-model-${index}`,
			name: `已构建模型 ${index}`,
		}));
		const models = [...readyModels, publishedModel];
		let finishDraftQuery!: () => void;
		const draftQuery = new Promise<void>((resolve) => {
			finishDraftQuery = resolve;
		});
		apiMocks.listWorkbenchCatalogPage.mockImplementation(async ({ status, page, size }) => {
			if (status === "NOT_READY") await draftQuery;
			if (status === "NEEDS_ATTENTION") throw new Error("status lookup failed");
			const matches = status === "NOT_READY" ? [] : status === "READY" ? readyModels : models;
			return {
				content: matches.slice(page * size, (page + 1) * size).map((model) => ({
					kind: "MODEL_SPEC",
					id: model.id,
					name: model.name,
					code: "—",
					planId: model.planId,
					domainId: model.domainId,
					objectType: model.modelType,
					layer: model.layer,
					status: model.status,
					revision: model.revision,
				})),
				matchingModelIds: status ? matches.map((model) => model.id) : undefined,
				totalElements: matches.length,
				page,
				size,
				totalPages: Math.ceil(matches.length / size),
			};
		});
		const onMaterialize = vi.fn();
		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[]}
					domains={[]}
					failureMessage=""
					models={models}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={onMaterialize}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		const button = (label: string, scope: ParentNode = container) =>
			Array.from(scope.querySelectorAll("button")).find((item) => item.textContent?.includes(label));
		const changeStatus = async (value: string) => {
			const filter = container.querySelector<HTMLSelectElement>('select[aria-label="按状态筛选"]')!;
			await act(async () => {
				filter.value = value;
				filter.dispatchEvent(new Event("change", { bubbles: true }));
			});
		};

		// Select first item on page to reveal batch bar with "全选当前筛选（12）".
		await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 已构建模型 0"]')?.click());
		expect(button("全选当前筛选（12）")).toBeDefined();
		await act(async () => button("取消选择")?.click());

		await changeStatus("NOT_READY");
		expect(button("全选当前筛选")).toBeUndefined();
		await act(async () => finishDraftQuery());
		expect(container.textContent).toContain("没有匹配模型");
		expect(button("全选当前筛选")).toBeUndefined();

		await changeStatus("NEEDS_ATTENTION");
		expect(container.textContent).toContain("状态筛选失败");
		expect(button("全选当前筛选")).toBeUndefined();

		await changeStatus("READY");
		await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 已构建模型 0"]')?.click());
		const selectAll = button("全选当前筛选（11）");
		expect(selectAll).toBeDefined();
		await act(async () => selectAll?.click());
		await act(async () => button("批量部署结构（11）")?.click());
		await act(async () => button("确认进入结构部署（11）", document.body)?.click());
		expect(onMaterialize).toHaveBeenCalledWith(readyModels);
	});

	it("fetches missing summaries for cross-page selections before evaluating batch publish", async () => {
		const models = Array.from({ length: 12 }, (_, index) => ({
			...draftModel,
			id: `model-${index + 1}`,
			name: `就绪模型 ${index + 1}`,
		})) as ModelSpecView[];
		const toEntry = (model: ModelSpecView) => ({
			kind: "MODEL_SPEC" as const,
			id: model.id,
			name: model.name,
			code: "—",
			planId: model.planId,
			domainId: model.domainId,
			objectType: model.modelType,
			layer: model.layer,
			status: model.status,
			revision: model.revision,
		});
		apiMocks.listWorkbenchCatalogPage.mockImplementation(async ({ page, size }) => ({
			content: models.slice(page * size, (page + 1) * size).map(toEntry),
			totalElements: models.length,
			page,
			size,
			totalPages: Math.ceil(models.length / size),
		}));

		let resolveOffPage!: () => void;
		const offPagePromise = new Promise<void>((resolve) => {
			resolveOffPage = resolve;
		});
		apiMocks.getSummaries.mockImplementation(async (ids: string[]) => {
			if (ids.includes("model-11") || ids.includes("model-12")) {
				await offPagePromise;
			}
			return ids.map((id) => summaryFor(id, "SUCCEEDED"));
		});

		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={models}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		await act(async () => {
			await new Promise((resolve) => setTimeout(resolve, 20));
		});

		const findBtn = (label: string, scope: ParentNode = container) =>
			Array.from(scope.querySelectorAll("button")).find((item) => item.textContent?.includes(label));

		// Select one item on page 1, then select all 12 matching models (models 11 & 12 live on page 2).
		await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 就绪模型 1"]')?.click());
		await act(async () => findBtn("全选当前筛选（12）")?.click());

		// While off-page summaries are loading, batch publish stays guarded instead of skipping off-page rows.
		const loadingPublishBtn = findBtn("批量发布版本（状态核查中…）");
		expect(loadingPublishBtn).toBeDefined();
		expect(loadingPublishBtn?.disabled).toBe(true);
		expect(apiMocks.getSummaries).toHaveBeenCalledWith(
			["model-11", "model-12"],
			undefined,
			expect.any(AbortSignal),
		);

		// Once off-page summaries resolve, all 12 ready models become eligible for batch publish.
		await act(async () => {
			resolveOffPage();
			await new Promise((resolve) => setTimeout(resolve, 0));
		});
		const readyPublishBtn = findBtn("批量发布版本（12）");
		expect(readyPublishBtn).toBeDefined();
		expect(readyPublishBtn?.disabled).toBe(false);

		await act(async () => readyPublishBtn?.click());
		expect(document.body.textContent).toContain("已选 12 个模型，可执行 12 个，跳过 0 个");
		expect(document.body.textContent).not.toContain("构建就绪状态尚未加载");
		expect(findBtn("确认批量发布（12）", document.body)).toBeDefined();
	});

	it("preserves summaries for selected models when navigating pages before batch publish", async () => {
		const models = Array.from({ length: 11 }, (_, index) => ({
			...draftModel,
			id: `paged-ready-${index + 1}`,
			name: `分页就绪模型 ${index + 1}`,
		})) as ModelSpecView[];
		const toEntry = (model: ModelSpecView) => ({
			kind: "MODEL_SPEC" as const,
			id: model.id,
			name: model.name,
			code: "—",
			planId: model.planId,
			domainId: model.domainId,
			objectType: model.modelType,
			layer: model.layer,
			status: model.status,
			revision: model.revision,
		});
		apiMocks.listWorkbenchCatalogPage.mockImplementation(async ({ page, size }) => ({
			content: models.slice(page * size, (page + 1) * size).map(toEntry),
			totalElements: models.length,
			page,
			size,
			totalPages: Math.ceil(models.length / size),
		}));
		apiMocks.getSummaries.mockImplementation(async (ids: string[]) => ids.map((id) => summaryFor(id, "SUCCEEDED")));

		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={models}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		await act(async () => {
			await new Promise((resolve) => setTimeout(resolve, 20));
		});

		// Select first model on page 1, turn to page 2, and select model 11.
		await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 分页就绪模型 1"]')?.click());
		const next = container.querySelector<HTMLElement>(".ant-pagination-next");
		await act(async () => next?.dispatchEvent(new MouseEvent("click", { bubbles: true })));
		await act(async () => {
			await new Promise((resolve) => setTimeout(resolve, 20));
		});
		await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 分页就绪模型 11"]')?.click());

		const publishBtn = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("批量发布版本（2）"),
		);
		expect(publishBtn).toBeDefined();
		expect(publishBtn?.disabled).toBe(false);

		await act(async () => publishBtn?.click());
		expect(document.body.textContent).toContain("已选 2 个模型，可执行 2 个，跳过 0 个");
		expect(document.body.textContent).toContain("分页就绪模型 1");
		expect(document.body.textContent).toContain("分页就绪模型 11");
	});
});

// F4: one unreadable model must not discard the other rows.
it("keeps successful summary rows when another model cannot be read", async () => {
	apiMocks.getSummaries.mockImplementation(async (ids: string[]) =>
		ids.map((id) =>
			id === draftModel.id
				? { ...summaryFor(id), readState: "FAILED", reasonCode: "MODEL_NOT_VISIBLE" }
				: summaryFor(id),
		),
	);
	await act(async () =>
		root.render(
			<ModelWorkbenchCatalogList
				busy={false}
				canMaintain
				dimensions={[]}
				domains={[]}
				failureMessage=""
				models={[draftModel, publishedModel]}
				onCloneDimension={vi.fn()}
				onChooseDimension={vi.fn()}
				onChooseModel={vi.fn()}
				onCreate={vi.fn()}
				onGoToGraphDimension={vi.fn()}
				onGoToGraphModel={vi.fn()}
				onMaterialize={vi.fn()}
				onRefresh={vi.fn()}
				onRemoveDimension={vi.fn()}
				onRemoveModel={vi.fn()}
				onRemoveModels={vi.fn()}
			/>,
		),
	);
	await act(async () => Promise.resolve());
	const rows = Array.from(container.querySelectorAll("tr"));
	expect(rows.find((row) => row.textContent?.includes(draftModel.name))?.textContent).toContain("状态读取失败");
	expect(rows.find((row) => row.textContent?.includes(publishedModel.name))?.textContent).not.toContain("状态读取失败");
});

async function renderPerformanceList(models: ModelSpecView[], detailsReady = true) {
	await act(async () =>
		root.render(
			<ModelWorkbenchCatalogList
				busy={false}
				detailsReady={detailsReady}
				canMaintain
				dimensions={[]}
				domains={[]}
				failureMessage=""
				models={models}
				onCloneDimension={vi.fn()}
				onChooseDimension={vi.fn()}
				onChooseModel={vi.fn()}
				onCreate={vi.fn()}
				onGoToGraphDimension={vi.fn()}
				onGoToGraphModel={vi.fn()}
				onMaterialize={vi.fn()}
				onRefresh={vi.fn()}
				onRemoveDimension={vi.fn()}
				onRemoveModel={vi.fn()}
				onRemoveModels={vi.fn()}
			/>,
		),
	);
}

it("marks every row unreadable when the summary request fails", async () => {
	apiMocks.getSummaries.mockRejectedValue(new Error("timeout"));
	await renderPerformanceList([draftModel, publishedModel]);
	await act(async () => Promise.resolve());
	const rows = Array.from(container.querySelectorAll("tr")).filter((row) =>
		[draftModel.name, publishedModel.name].some((name) => row.textContent?.includes(name)),
	);
	expect(rows).toHaveLength(2);
	for (const row of rows) expect(row.textContent).toContain("状态读取失败");
});

it("aborts a stale summary request on refresh and ignores its late answer", async () => {
	const signals: AbortSignal[] = [];
	const completions: Array<() => void> = [];
	apiMocks.getSummaries.mockImplementation(
		(ids: string[], _environment: string | undefined, signal: AbortSignal) =>
			new Promise((resolve) => {
				signals.push(signal);
				completions.push(() => resolve(ids.map((id) => summaryFor(id, "SUCCEEDED"))));
			}),
	);
	await renderPerformanceList([draftModel, publishedModel]);
	await act(async () => Promise.resolve());
	expect(signals).toHaveLength(1);
	await renderPerformanceList([draftModel, publishedModel]);
	await act(async () => Promise.resolve());
	expect(signals[0].aborted).toBe(true);
	expect(signals).toHaveLength(2);
	await act(async () => completions[0]());
	// The old request cannot complete the new generation.
	expect(container.textContent).toContain("读取中…");
	await act(async () => completions[1]());
	expect(container.textContent).not.toContain("读取中…");
	expect(container.textContent).toContain("构建完成");
});

it("keeps refresh available while editor options are unavailable", async () => {
	await renderPerformanceList([draftModel, publishedModel], false);
	const buttons = Array.from(container.querySelectorAll("button"));
	const label = (button: HTMLButtonElement) => button.textContent?.replace(/\s/g, "");
	expect(buttons.find((button) => label(button) === "新建模型")?.disabled).toBe(true);
	expect(buttons.find((button) => label(button) === "刷新")?.disabled).toBe(false);
	expect(buttons.find((button) => label(button) === "打开")?.disabled).toBe(true);
});

it.each(["denied", "unavailable"] as const)("disables model write actions when object authorization is %s", async (failure) => {
	accessState[failure] = true;
	await renderPerformanceList([draftModel]);
	const buttons = Array.from(container.querySelectorAll("button"));
	expect(buttons.some((button) => button.textContent?.replace(/\s/g, "") === "打开")).toBe(true);
	const checkbox = container.querySelector<HTMLInputElement>('input[aria-label="选择 日期维度表"]');
	expect(checkbox?.disabled).toBe(true);
	const writes = buttons.filter((button) =>
		["删除"].some((label) => (button.textContent ?? "").replace(/\s/g, "").includes(label)),
	);
	expect(writes.length).toBeGreaterThan(0);
	expect(writes.every((button) => button.disabled)).toBe(true);
});

it.each(["ready", "request_failed", "ingestion_failed"])(
	"refreshes processing ingestion and stops with %s",
	async (ending) => {
		vi.useFakeTimers();
		try {
			let reads = 0;
			apiMocks.getSummaries.mockImplementation(async (ids: string[]) => {
				reads++;
				if (reads > 1 && ending === "request_failed") throw new Error("timeout");
				return ids.map((id) => {
					const row = summaryFor(
						id,
						reads > 1 && id === draftModel.id && ending === "ingestion_failed" ? "FAILED" : "SUCCEEDED",
					);
					if (reads === 1 && id === draftModel.id)
						row.progress = { ...row.progress, state: "PROCESSING", message: "正在导入数据" };
					return row;
				});
			});
			await renderPerformanceList([draftModel, publishedModel]);
			await act(async () => {
				await vi.advanceTimersByTimeAsync(0);
			});
			expect(apiMocks.getSummaries).toHaveBeenCalledTimes(1);
			expect(container.textContent).toContain("正在导入数据");
			await act(async () => {
				await vi.advanceTimersByTimeAsync(10000);
			});
			await act(async () => {
				await vi.advanceTimersByTimeAsync(0);
			});
			expect(apiMocks.getSummaries).toHaveBeenCalledTimes(2);
			const tableText = container.querySelector("table")?.textContent || "";
			expect(tableText).toContain(
				ending === "request_failed" ? "状态读取失败" : ending === "ingestion_failed" ? "构建失败" : "构建完成",
			);
			if (ending === "request_failed") expect(tableText).not.toContain("构建完成");
			await act(async () => {
				await vi.advanceTimersByTimeAsync(60000);
			});
			expect(apiMocks.getSummaries).toHaveBeenCalledTimes(2);
		} finally {
			vi.useRealTimers();
		}
	},
);

it("distinguishes reusable dimension definitions from department-owned model tables", async () => {
	await act(async () =>
		root.render(
			<ModelWorkbenchCatalogList
				busy={false}
				canMaintain
				scopePlanId="plan-1"
				dimensions={[currentDimension]}
				domains={[]}
				failureMessage=""
				models={[draftModel, publishedModel]}
				onCloneDimension={vi.fn()}
				onChooseDimension={vi.fn()}
				onChooseModel={vi.fn()}
				onCreate={vi.fn()}
				onGoToGraphDimension={vi.fn()}
				onGoToGraphModel={vi.fn()}
				onMaterialize={vi.fn()}
				onRefresh={vi.fn()}
				onRemoveDimension={vi.fn()}
				onRemoveModel={vi.fn()}
				onRemoveModels={vi.fn()}
			/>,
		),
	);
	await act(async () => Promise.resolve());
	const definition = Array.from(container.querySelectorAll("tbody tr")).find((row) =>
		row.textContent?.includes("DIM_DATE"),
	);
	expect(definition).toBeUndefined();
    expect(container.textContent).not.toContain("维度定义（共享）");
});

describe("ModelWorkbenchCatalogList departments", () => {
	const otherDepartmentModel = {
		...publishedModel,
		id: "other-department-model",
		name: "专利登记表",
		planId: "plan-2",
	} as ModelSpecView;
	const unplannedModel = {
		...draftModel,
		id: "unplanned-model",
		name: "无规划草稿",
		planId: null,
	} as never as ModelSpecView;
	const twoDepartments = () =>
		new Map([
			["plan-1", { planId: "plan-1", planName: "部门公共层", departmentCode: "1204", departmentName: "规划部" }],
			["plan-2", { planId: "plan-2", planName: "部门公共层", departmentCode: "1203", departmentName: "信息部" }],
		]);
	const renderList = async (models: ModelSpecView[]) => {
		const page = await apiMocks.listWorkbenchCatalogPage({ page: 0, size: 10 });
		const extra = models
			.filter((model) => model.id !== draftModel.id && model.id !== publishedModel.id)
			.map((model) => ({
				kind: "MODEL_SPEC",
				id: model.id,
				name: model.name,
				code: "—",
				planId: model.planId,
				domainId: model.domainId,
				objectType: model.modelType,
				layer: model.layer,
				status: model.status,
				revision: model.revision,
			}));
		apiMocks.listWorkbenchCatalogPage.mockResolvedValue({
			...page,
			content: [...page.content, ...extra],
			totalElements: page.totalElements + extra.length,
		});
		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[currentDimension]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={models}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		await act(async () => Promise.resolve());
	};
	const row = (name: string) =>
		Array.from(container.querySelectorAll("tbody tr")).find((item) => item.textContent?.includes(name));

	it("shows the owning department inside the consolidated domain column and filters by it when several departments are visible", async () => {
		planDepartmentState.value = twoDepartments();
		await renderList([draftModel, publishedModel, otherDepartmentModel]);

		expect(Array.from(container.querySelectorAll("th")).map((th) => th.textContent)).toContain("数据域 / 部门");
		expect(row("订单明细表")?.textContent).toContain("规划部");
		expect(row("专利登记表")?.textContent).toContain("信息部");
		expect(row("DIM_DATE")).toBeUndefined();

		const filter = container.querySelector<HTMLSelectElement>('select[aria-label="按所属部门筛选"]');
		expect(Array.from(filter?.options || []).map((option) => option.textContent)).toEqual([
			"全部部门",
			"规划部",
			"信息部",
		]);
		await act(async () => {
			if (filter) {
				filter.value = "plan-2";
				filter.dispatchEvent(new Event("change", { bubbles: true }));
			}
		});
		expect(apiMocks.listWorkbenchCatalogPage).toHaveBeenLastCalledWith(expect.objectContaining({ planId: "plan-2" }));
	});

	it("keeps the list unchanged for an account that sees only its own department", async () => {
		planDepartmentState.value = new Map([
			["plan-1", { planId: "plan-1", planName: "部门公共层", departmentCode: "1204", departmentName: "规划部" }],
		]);
		await renderList([draftModel, publishedModel]);

		expect(Array.from(container.querySelectorAll("th")).map((th) => th.textContent)).not.toContain("数据域 / 部门");
		expect(container.querySelector('select[aria-label="按所属部门筛选"]')).toBeNull();
	});

	it("allows cross-department selection for batch delete while skipping another department in batch deploy", async () => {
		planDepartmentState.value = twoDepartments();
		await renderList([draftModel, publishedModel, otherDepartmentModel]);

		await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 日期维度表"]')?.click());
		const other = container.querySelector<HTMLInputElement>('input[aria-label="选择 专利登记表"]');
		expect(other?.disabled).toBe(false);
		await act(async () => other?.click());

		const deployBtn = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("批量部署结构（1）"),
		);
		const deleteBtn = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("批量删除（2）"),
		);
		expect(deployBtn?.title).toContain("信息部");
		expect(deleteBtn?.disabled).toBe(false);
	});

	it("skips a model without a plan during batch deploy while still allowing batch delete", async () => {
		await renderList([unplannedModel, draftModel]);

		await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 无规划草稿"]')?.click());
		await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 日期维度表"]')?.click());
		const deployBtn = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("批量部署结构（1）"),
		);
		const deleteBtn = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("批量删除（2）"),
		);
		expect(deployBtn?.title).toContain("尚未归属建模规划");
		expect(deleteBtn?.disabled).toBe(false);
	});
});

it("re-reads server rows after a model is removed from the refreshed context", async () => {
	const props = {
		busy: false,
		canMaintain: true,
		dimensions: [],
		domains: [],
		failureMessage: "",
		models: [draftModel],
		onArchiveModel: vi.fn(),
		onCloneDimension: vi.fn(),
		onChooseDimension: vi.fn(),
		onChooseModel: vi.fn(),
		onCreate: vi.fn(),
		onGoToGraphDimension: vi.fn(),
		onGoToGraphModel: vi.fn(),
		onMaterialize: vi.fn(),
		onRefresh: vi.fn(),
		onRemoveDimension: vi.fn(),
		onRemoveModel: vi.fn(),
		onRemoveModels: vi.fn(),
	};
	await act(async () => root.render(<ModelWorkbenchCatalogList {...props} />));
	expect(container.textContent).toContain(draftModel.name);
	apiMocks.listWorkbenchCatalogPage.mockResolvedValue({
		content: [],
		totalElements: 0,
		page: 0,
		size: 10,
		totalPages: 0,
	});
	await act(async () => root.render(<ModelWorkbenchCatalogList {...props} models={[]} />));
	expect(container.textContent).not.toContain(draftModel.name);
});
