// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { DataModelingRoute } from "../types";

// antd 会给“恰好两个汉字”的纯文字按钮自动插入空格（删除 → 删 除），断言前先去掉空白。
const buttonText = (button: Element) => button.textContent?.replace(/\s/g, "") ?? "";

const mocks = vi.hoisted(() => ({
	loadPlanningProjection: vi.fn(),
	createWarehouseLayer: vi.fn(),
	deleteWarehouseLayer: vi.fn(),
	deleteBusinessProcessApi: vi.fn(),
	createDataMart: vi.fn(),
	confirmDataMart: vi.fn(),
	retireDataMart: vi.fn(),
	updateDataMart: vi.fn(),
	createSubjectDomain: vi.fn(),
	confirmSubjectDomain: vi.fn(),
	retireSubjectDomain: vi.fn(),
	updateSubjectDomain: vi.fn(),
	listPlanningCatalogDomains: vi.fn(),
	listDataMarts: vi.fn(),
	normalizeModelingRequestFailure: vi.fn(),
	canMaintain: false,
	architectureCanMaintain: true,
	confirmDialog: vi.fn(),
}));

vi.mock("@/utils/confirmDialog", () => ({ confirmDialog: mocks.confirmDialog }));

vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ id: "user-1" }) }));
vi.mock("@/pages/data-architecture/useArchitectureDictionaryWriteAccess", () => ({
	useArchitectureDictionaryWriteAccess: () => mocks.architectureCanMaintain,
}));
vi.mock("@/api/warehouseLayerApi", () => ({
	createWarehouseLayer: mocks.createWarehouseLayer,
	deleteWarehouseLayer: mocks.deleteWarehouseLayer,
}));
vi.mock("@/api/sprint64GovernanceApi", () => ({
	createBusinessProcessApi: vi.fn(),
	deleteBusinessProcessApi: mocks.deleteBusinessProcessApi,
	listBusinessProcessesApi: vi.fn(),
}));
vi.mock("@/api/dataMartApi", () => ({
	createDataMart: mocks.createDataMart,
	confirmDataMart: mocks.confirmDataMart,
	retireDataMart: mocks.retireDataMart,
	updateDataMart: mocks.updateDataMart,
	listDataMarts: mocks.listDataMarts,
}));
vi.mock("@/api/subjectDomainApi", () => ({
	createSubjectDomain: mocks.createSubjectDomain,
	confirmSubjectDomain: mocks.confirmSubjectDomain,
	retireSubjectDomain: mocks.retireSubjectDomain,
	updateSubjectDomain: mocks.updateSubjectDomain,
	listSubjectDomains: vi.fn(),
}));
vi.mock("./services/planningCatalogDomainService", () => ({
	listPlanningCatalogDomains: mocks.listPlanningCatalogDomains,
	createPlanningCatalogDomain: vi.fn(),
	updatePlanningCatalogDomain: vi.fn(),
	deletePlanningCatalogDomain: vi.fn(),
}));
vi.mock("./services/planningProjectionService", () => ({
	loadPlanningProjection: mocks.loadPlanningProjection,
	normalizeModelingRequestFailure: mocks.normalizeModelingRequestFailure,
}));
vi.mock("./useDataModelingMenuGrant", () => ({ useDataModelingMenuGrant: () => mocks.canMaintain }));

import { PlanningPage } from "./PlanningPage";
import { SubjectDomainForm } from "./PlanningEditors";

let container: HTMLDivElement;
let root: Root;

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

beforeEach(() => {
	mocks.canMaintain = false;
	mocks.architectureCanMaintain = true;
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.clearAllMocks();
});

async function renderPlanning(route: DataModelingRoute) {
	await act(async () =>
		root.render(
			<MemoryRouter>
				<PlanningPage route={route} />
			</MemoryRouter>,
		),
	);
}

describe("PlanningPage", () => {
	const layerRoute = (): DataModelingRoute => ({
		workspace: "planning",
		view: "layers",
		title: "数仓分层",
		description: "维护全局共享的自定义数仓分层。",
	});
	const builtinDwd = {
		code: "DWD",
		name: "明细事实 / 维度层",
		systemLayerCode: "DWD",
		layerGroup: "COMMON",
		modelTypes: ["DIMENSION", "FACT"],
		kind: "DETAIL",
		responsibility: "业务明细",
		namingPrefixes: ["dwd_"],
		optional: false,
		builtin: true,
		deletable: false,
		disabledReason: "平台内置分层不可删除",
	};
	const customFinDetail = {
		code: "FIN_DETAIL",
		name: "财务明细层",
		systemLayerCode: "DWD",
		layerGroup: "COMMON",
		modelTypes: ["DIMENSION", "FACT"],
		kind: "DETAIL",
		responsibility: "财务域明细",
		namingPrefixes: ["fin_dwd_"],
		optional: false,
		builtin: false,
		deletable: true,
		disabledReason: null,
	};

	it("uses the platform menu as the only warehouse-planning navigation", async () => {
		mocks.loadPlanningProjection.mockResolvedValue({ headers: [], rows: [], readOnlyReason: null });
		const route: DataModelingRoute = {
			workspace: "planning",
			view: "business-domains",
			title: "数据域",
			description: "维护平台全局数据域。",
		};

		await act(async () =>
			root.render(
				<MemoryRouter>
					<PlanningPage route={route} surface="architecture" />
				</MemoryRouter>,
			),
		);

		expect(mocks.loadPlanningProjection).toHaveBeenCalledWith("business-domains", { includeUncodedDomains: true });
		expect(container.textContent).toContain("数仓规划 / 平台规划");
		expect(container.textContent).not.toContain("平台数仓规划");
		expect(container.querySelector('nav[aria-label="数仓规划目录"]')).toBeNull();
		expect(container.querySelectorAll("a")).toHaveLength(0);
		expect(
			[...container.querySelectorAll("button")].find((button) => button.textContent?.includes("新建数据域"))?.disabled,
		).toBe(false);
		expect(
			[...container.querySelectorAll("button")].find((button) => button.textContent?.includes("新建业务分类")),
		).toBeUndefined();
	});

	it("renders layer rows with built-in protection and opens the create drawer", async () => {
		mocks.canMaintain = true;
		mocks.loadPlanningProjection.mockResolvedValue({
			headers: ["分层编码", "分层名称", "分层归属"],
			rows: [
				{ id: "DWD", cells: ["DWD", "明细事实 / 维度层", "公共层"], source: builtinDwd },
				{ id: "FIN_DETAIL", cells: ["FIN_DETAIL", "财务明细层", "公共层"], source: customFinDetail },
			],
			readOnlyReason: null,
		});

		await renderPlanning(layerRoute());

		for (const label of ["分层编码", "分层名称", "分层归属"]) {
			expect(container.textContent).toContain(label);
		}
		expect(container.textContent).toContain("新建数仓分层");
		expect(container.textContent).toContain("财务明细层");
		// antd 给两字中文按钮插空格（内置 → 内 置），断言前归一化
		expect((container.textContent ?? "").replace(/\s/g, "")).toContain("内置");

		await act(async () => {
			(
				[...container.querySelectorAll("button")].find((button) =>
					button.textContent?.includes("新建数仓分层"),
				) as HTMLButtonElement
			).click();
		});

		const codeInput = [...container.querySelectorAll("input")].find(
			(input) => input.placeholder === "例如：FIN_DETAIL",
		);
		expect(codeInput).toBeDefined();
	});

	it("paginates layer records without counting or truncating group headings (S10DC-104)", async () => {
		mocks.loadPlanningProjection.mockResolvedValue({
			headers: ["分层编码", "分层名称"],
			rows: Array.from({ length: 12 }, (_, index) => ({
				id: `LAYER_${index}`,
				cells: [`LAYER_${index}`, `分层${index}`],
				source: { ...builtinDwd, code: `LAYER_${index}`, layerGroup: ["STAGING", "COMMON", "APPLICATION"][index % 3] },
			})),
		});
		await renderPlanning(layerRoute());
		expect(container.querySelector('[data-row-key="LAYER_9"]')).not.toBeNull();
		expect(container.querySelector('[data-row-key="LAYER_10"]')).toBeNull();
		expect(container.textContent).toContain("共 12 条");
		await act(async () => {
			(container.querySelector(".ant-pagination-item-2") as HTMLElement).click();
		});
		expect(container.querySelector('[data-row-key="LAYER_10"]')).not.toBeNull();
		expect(container.querySelector('[data-row-key="LAYER_11"]')).not.toBeNull();
		expect(container.querySelector('[data-row-key="LAYER_0"]')).toBeNull();
	});

	it("creates a custom layer from the drawer with normalized values and refreshes", async () => {
		mocks.canMaintain = true;
		mocks.createWarehouseLayer.mockResolvedValue(customFinDetail);
		mocks.normalizeModelingRequestFailure.mockReturnValue({ message: "失败" });
		mocks.loadPlanningProjection.mockResolvedValue({
			headers: ["分层编码"],
			rows: [],
			readOnlyReason: null,
		});

		await renderPlanning(layerRoute());

		await act(async () => {
			(
				[...container.querySelectorAll("button")].find((button) =>
					button.textContent?.includes("新建数仓分层"),
				) as HTMLButtonElement
			).click();
		});

		const setReactInputValue = (input: HTMLInputElement, value: string) => {
			const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
			setter?.call(input, value);
			input.dispatchEvent(new Event("input", { bubbles: true }));
		};
		const codeInput = [...container.querySelectorAll("input")].find(
			(input) => input.placeholder === "例如：FIN_DETAIL",
		);
		const nameInput = [...container.querySelectorAll("input")].find(
			(input) => input.placeholder === "例如：财务明细层",
		);
		const prefixInput = [...container.querySelectorAll("input")].find(
			(input) => input.placeholder === "例如：fin_dwd_",
		);
		await act(async () => {
			setReactInputValue(codeInput!, "fin_detail");
			setReactInputValue(nameInput!, "财务明细层");
			setReactInputValue(prefixInput!, "FIN_DWD_");
		});
		await act(async () => {
			(
				[...container.querySelectorAll('[data-testid="planning-editor-page"] button')].find((button) =>
					button.textContent?.includes("新建数仓分层"),
				) as HTMLButtonElement
			).click();
		});

		expect(mocks.createWarehouseLayer).toHaveBeenCalledWith({
			code: "FIN_DETAIL",
			name: "财务明细层",
			systemLayerCode: "DWD",
			description: undefined,
			namingPrefix: "fin_dwd_",
		});
		expect(mocks.loadPlanningProjection).toHaveBeenCalledTimes(2);
	});

	it("explains a reserved layer code conflict and returns focus to the code field", async () => {
		mocks.canMaintain = true;
		mocks.createWarehouseLayer.mockRejectedValue({
			response: { status: 409, data: { code: "WAREHOUSE_LAYER_CODE_CONFLICT" } },
		});
		mocks.normalizeModelingRequestFailure.mockReturnValue({
			kind: "request",
			message: "数仓分层创建失败。（错误码 WAREHOUSE_LAYER_CODE_CONFLICT）",
			code: "WAREHOUSE_LAYER_CODE_CONFLICT",
		});
		mocks.loadPlanningProjection.mockResolvedValue({
			headers: ["分层编码"],
			rows: [],
			readOnlyReason: null,
		});

		await renderPlanning(layerRoute());
		await act(async () => {
			(
				[...container.querySelectorAll("button")].find((button) =>
					button.textContent?.includes("新建数仓分层"),
				) as HTMLButtonElement
			).click();
		});

		const setReactInputValue = (input: HTMLInputElement, value: string) => {
			const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
			setter?.call(input, value);
			input.dispatchEvent(new Event("input", { bubbles: true }));
		};
		const codeInput = [...container.querySelectorAll("input")].find(
			(input) => input.placeholder === "例如：FIN_DETAIL",
		) as HTMLInputElement;
		const nameInput = [...container.querySelectorAll("input")].find(
			(input) => input.placeholder === "例如：财务明细层",
		) as HTMLInputElement;
		await act(async () => {
			setReactInputValue(codeInput, "test1");
			setReactInputValue(nameInput, "测试分层");
		});
		await act(async () => {
			(
				[...container.querySelectorAll('[data-testid="planning-editor-page"] button')].find((button) =>
					button.textContent?.includes("新建数仓分层"),
				) as HTMLButtonElement
			).click();
		});

		expect(container.querySelector('[role="alert"]')?.textContent).toContain(
			"分层编码 TEST1 已存在或曾被使用，请更换一个未使用过的编码",
		);
		expect(document.activeElement).toBe(codeInput);
		expect(mocks.loadPlanningProjection).toHaveBeenCalledTimes(1);
	});

	it("deletes a custom layer through the row action after confirmation", async () => {
		mocks.canMaintain = true;
		mocks.deleteWarehouseLayer.mockResolvedValue({});
		mocks.loadPlanningProjection.mockResolvedValue({
			headers: ["分层编码"],
			rows: [{ id: "FIN_DETAIL", cells: ["FIN_DETAIL"], source: customFinDetail }],
			readOnlyReason: null,
		});

		await renderPlanning(layerRoute());

		mocks.confirmDialog.mockResolvedValue(false);
		const deleteButton = [...container.querySelectorAll("button")].find((button) =>
			buttonText(button).includes("删除"),
		) as HTMLButtonElement;
		expect(deleteButton).toBeDefined();
		await act(async () => deleteButton.click());
		expect(mocks.deleteWarehouseLayer).not.toHaveBeenCalled();
		mocks.confirmDialog.mockResolvedValue(true);
		await act(async () => deleteButton.click());
		expect(mocks.deleteWarehouseLayer).toHaveBeenCalledWith("FIN_DETAIL");
		expect(mocks.loadPlanningProjection).toHaveBeenCalledTimes(2);
		expect(mocks.confirmDialog).toHaveBeenLastCalledWith(
			expect.objectContaining({ title: "确认删除自定义分层", danger: true }),
		);
	});

	it("keeps rows intact and shows a stable error when an in-use delete is rejected", async () => {
		mocks.canMaintain = true;
		mocks.deleteWarehouseLayer.mockRejectedValue({
			response: { data: { code: "WAREHOUSE_LAYER_IN_USE", message: "存在活动模型引用该分层" } },
		});
		mocks.normalizeModelingRequestFailure.mockReturnValue({ message: "数仓分层删除失败：存在活动模型引用该分层" });
		mocks.loadPlanningProjection.mockResolvedValue({
			headers: ["分层编码"],
			rows: [{ id: "FIN_DETAIL", cells: ["FIN_DETAIL"], source: customFinDetail }],
			readOnlyReason: null,
		});

		await renderPlanning(layerRoute());
		mocks.confirmDialog.mockResolvedValue(true);
		const deleteButton = [...container.querySelectorAll("button")].find((button) =>
			buttonText(button).includes("删除"),
		) as HTMLButtonElement;
		await act(async () => deleteButton.click());

		expect(container.textContent).toContain("数仓分层删除失败：存在活动模型引用该分层");
		expect(container.textContent).toContain("FIN_DETAIL");
		expect(mocks.loadPlanningProjection).toHaveBeenCalledTimes(1);
	});

	it("disables create and row actions without maintain permission", async () => {
		mocks.canMaintain = false;
		mocks.loadPlanningProjection.mockResolvedValue({
			headers: ["分层编码"],
			rows: [{ id: "FIN_DETAIL", cells: ["FIN_DETAIL"], source: customFinDetail }],
			readOnlyReason: null,
		});

		await renderPlanning(layerRoute());

		const createButton = [...container.querySelectorAll("button")].find((button) =>
			button.textContent?.includes("新建数仓分层"),
		) as HTMLButtonElement;
		expect(createButton.disabled).toBe(true);
		const deleteButton = [...container.querySelectorAll("button")].find((button) =>
			buttonText(button).includes("删除"),
		) as HTMLButtonElement;
		expect(deleteButton.disabled).toBe(true);
	});

	it("allows an empty optional subject-domain purpose in an update", async () => {
		mocks.listDataMarts.mockResolvedValue([
			{ id: "mart-1", code: "PJM_ANALYTICS", name: "项目管理分析集市", status: "CURRENT" },
		]);
		mocks.updateSubjectDomain.mockResolvedValue({});
		const onDone = vi.fn();

		await act(async () =>
			root.render(
				<SubjectDomainForm
					canMaintain
					initial={{
						id: "subject-1",
						code: "PATENT",
						name: "专利主题",
						purpose: "",
						martId: "mart-1",
						status: "DRAFT",
						revision: 1,
						checksum: "checksum-1",
					}}
					onDone={onDone}
				/>,
			),
		);

		const purpose = container.querySelector("textarea") as HTMLTextAreaElement;
		const purposeLabel = purpose.closest("label");
		const saveButton = [...container.querySelectorAll("button")].find((button) =>
			button.textContent?.includes("保存主题域"),
		) as HTMLButtonElement;
		await act(async () => saveButton.click());

		expect(purposeLabel?.querySelector(".required")).toBeNull();
		expect(container.querySelector('[role="alert"]')).toBeNull();
		expect(mocks.updateSubjectDomain).toHaveBeenCalledWith(expect.objectContaining({ id: "subject-1" }),
			expect.objectContaining({ purpose: undefined, martId: "mart-1" }));
		expect(onDone).toHaveBeenCalledWith("主题域已更新");
	});
});

describe("data mart lifecycle actions (S10DC-125)", () => {
	it.each(["DRAFT", "CURRENT", "RETIRED"])(
		"opens %s data marts with the correct action and drawer title",
		async (status) => {
			mocks.canMaintain = true;
			const mart = {
				id: "mart-125",
				code: "RISK_MART",
				name: "风险集市",
				purpose: "风险分析",
				ownerId: "user-1",
				businessCategoryIds: ["category-1"],
				status,
				revision: 2,
				checksum: "a".repeat(64),
			};
			mocks.listPlanningCatalogDomains.mockResolvedValue([
				{ id: "category-1", code: "RISK", name: "风险管理", parentId: null },
			]);
			mocks.loadPlanningProjection.mockResolvedValue({
				headers: ["编码", "名称"],
				rows: [{ id: mart.id, cells: [mart.code, mart.name], source: mart }],
				readOnlyReason: null,
			});
			await renderPlanning({ workspace: "planning", view: "marts", title: "数据集市", description: "维护数据集市。" });
			const row = container.querySelector('[data-row-key="mart-125"]');
			const action = [...(row?.querySelectorAll("button") ?? [])].find(
				(button) => buttonText(button) === (status === "RETIRED" ? "查看" : "编辑"),
			);
			expect(action).toBeDefined();
			await act(async () => action?.click());
			const dialog = container.querySelector('[data-testid="planning-editor-page"]');
			expect(dialog?.textContent).toContain(`${status === "RETIRED" ? "查看" : "编辑"}数据集市`);
			const save = [...(dialog?.querySelectorAll("button") ?? [])].find(
				(button) => buttonText(button) === "保存数据集市",
			);
			expect(save?.disabled).toBe(status === "RETIRED");
			if (status === "RETIRED") expect(dialog?.textContent).toContain("已退役的数据集市仅供查看");
		},
	);
});
