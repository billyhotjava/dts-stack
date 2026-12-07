// @vitest-environment jsdom
import { notifyManager, QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import apiClient from "@/api/apiClient";
import type { BusinessRecordDetail, BusinessRecordVersion } from "@/api/services/masterDataBusinessService";
import type {
	DefinitionStatus,
	DefinitionVersion,
	ObjectDefinition,
	ObjectDefinitionCatalog,
} from "@/api/services/masterDataDefinitionService";
import { useMenuRouteAccess } from "@/hooks/useMenuRouteAccess";
import MasterDataPage from "./MasterDataPage";

vi.mock("@/api/apiClient", () => ({ default: { get: vi.fn(), post: vi.fn() } }));
vi.mock("@/hooks/useMenuRouteAccess", () => ({ useMenuRouteAccess: vi.fn() }));
vi.mock("@/store/contextStore", () => ({ useActiveDept: () => "INSTITUTE" }));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ id: "reader" }) }));

const organizations = [
	{ id: "1", parentId: null, code: "INSTITUTE", name: "机构总部", enabled: true },
	{ id: "2", parentId: "1", code: null, name: "第一研究部门", enabled: true },
];
const people = [
	{
		id: "person-1",
		name: "目录用户",
		personCode: "P001",
		deptCode: null,
		organizationName: "第一研究部门",
		enabled: true,
	},
];
const domainTree = [
	{
		id: "10000000-0000-0000-0000-000000000001",
		name: "研究所业务",
		code: "INSTITUTE",
		children: [
			{ id: "10000000-0000-0000-0000-000000000002", name: "财务管理域", code: "FINANCE", children: [] },
			{ id: "10000000-0000-0000-0000-000000000003", name: "项目管理域", code: "PROJECT", children: [] },
		],
	},
	{ id: "10000000-0000-0000-0000-000000000004", name: "财务域", code: null, children: [] },
];
const get = vi.mocked(apiClient.get);
const post = vi.mocked(apiClient.post);
const domainPath = "/master-data/business-domains";
const projectDomainId = domainTree[0].children[1].id;
const financeDomainId = domainTree[0].children[0].id;
const projectObjectsPath = `${domainPath}/${projectDomainId}/objects`;
const financeObjectsPath = `${domainPath}/${financeDomainId}/objects`;
const archivePath = `${projectObjectsPath}/PROJECT_ARCHIVE`;
const archiveQuery = "object=PROJECT_ARCHIVE";
const projectRecordId = "20000000-0000-0000-0000-000000000001";
const archiveDefinition: ObjectDefinition = {
	name: "项目档案",
	businessKey: "project_no",
	minimumClassification: "SECRET",
	fields: [
		{ code: "project_no", label: "项目编号", required: true, dataType: "STRING", maxLength: 64, reference: null },
		{ code: "project_model", label: "项目名称", required: true, dataType: "STRING", maxLength: 256, reference: null },
	],
};
const financeDefinition: ObjectDefinition = {
	name: "成本中心",
	businessKey: "cost_center_code",
	ownerDepartmentField: "cost_owner",
	classificationField: "access_tier",
	minimumClassification: "INTERNAL",
	fields: [
		{
			code: "cost_center_code",
			label: "成本中心编码",
			required: true,
			dataType: "STRING",
			maxLength: 64,
			reference: null,
		},
		{
			code: "accounting_rate",
			label: "核算费率",
			required: true,
			dataType: "DECIMAL",
			maxLength: null,
			reference: null,
		},
		{
			code: "cost_owner",
			label: "核算归口",
			dataType: "STRING",
			required: true,
			maxLength: 64,
			reference: "ORGANIZATION",
		},
		{
			code: "access_tier",
			label: "访问密级",
			dataType: "STRING",
			required: false,
			maxLength: 32,
			reference: null,
			allowedValues: ["INTERNAL", "SECRET"],
		},
	],
};
const actorId = "signed-in-account";
const timestamp = "2026-12-07T01:00:00Z";

function archiveVersion(version: number, status: DefinitionStatus, authorId = "another-account"): DefinitionVersion {
	return {
		version,
		revision: 1,
		status,
		definition: archiveDefinition,
		authorId,
		reviewerId: null,
		publisherId: null,
		reviewComment: null,
		createdAt: timestamp,
		updatedAt: timestamp,
		submittedAt: null,
		reviewedAt: null,
		publishedAt: null,
	};
}

let host: HTMLDivElement;
let root: Root;
let client: QueryClient;
let archiveCatalog: ObjectDefinitionCatalog;
let archiveRecord: BusinessRecordDetail;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	notifyManager.setNotifyFunction((notify) => {
		act(notify);
	});
	const getComputedStyle = window.getComputedStyle.bind(window);
	vi.spyOn(window, "getComputedStyle").mockImplementation((element) => getComputedStyle(element));
	window.matchMedia = vi.fn((query) => ({
		matches: false,
		media: query,
		onchange: null,
		addListener: vi.fn(),
		removeListener: vi.fn(),
		addEventListener: vi.fn(),
		removeEventListener: vi.fn(),
		dispatchEvent: vi.fn(() => false),
	}));
	get.mockReset();
	post.mockReset();
	archiveCatalog = {
		objectCode: "PROJECT_ARCHIVE",
		domainCode: "Domain_Prj",
		currentVersion: null,
		versions: [],
		actorId,
		permissions: { edit: false, review: false, publish: false },
	};
	archiveRecord = {
		id: projectRecordId,
		businessKey: "PROJ-001",
		currentVersion: null,
		recordStatus: null,
		actorId,
		versions: [],
	};
	vi.mocked(useMenuRouteAccess).mockReturnValue((route) => route === "/catalog/search");
	get.mockImplementation(async ({ url }) => {
		switch (url) {
			case domainPath:
				return [
					{
						id: projectDomainId,
						code: "Domain_Prj",
						name: "项目管理域",
						actorId,
						maxDataLevel: "CONFIDENTIAL",
						permissions: archiveCatalog.permissions,
						recordPermissions: archiveCatalog.permissions,
					},
					{
						id: financeDomainId,
						code: null,
						name: "财务管理域",
						actorId,
						maxDataLevel: "SECRET",
						permissions: { edit: true, review: false, publish: true },
						recordPermissions: { edit: true, review: false, publish: true },
					},
				];
			case projectObjectsPath:
				return [
					{
						objectCode: "PROJECT_ARCHIVE",
						domainCode: "Domain_Prj",
						name: "项目档案",
						currentVersion: archiveCatalog.currentVersion,
						definition: archiveCatalog.currentVersion == null ? null : archiveDefinition,
					},
				];
			case financeObjectsPath:
				return [
					{
						objectCode: "COST_CENTER",
						domainCode: null,
						name: "成本中心",
						currentVersion: 1,
						definition: financeDefinition,
					},
				];
			case `${financeObjectsPath}/COST_CENTER/records`:
				return { items: [], total: 0, page: 0, size: 10 };
			case `${financeObjectsPath}/COST_CENTER/definition`:
				return { ...archiveCatalog, objectCode: "COST_CENTER", domainCode: null, permissions: { edit: true } };
			case `${archivePath}/records`:
				return {
					items: archiveRecord.versions.length
						? [
								{
									id: projectRecordId,
									businessKey: archiveRecord.businessKey,
									classification: "SECRET",
									currentVersion: archiveRecord.currentVersion,
									recordStatus: archiveRecord.recordStatus,
									workflowVersion: archiveRecord.versions[0].version,
									workflowStatus: archiveRecord.versions[0].status,
								},
							]
						: [],
					total: archiveRecord.versions.length ? 1 : 0,
					page: 0,
					size: 10,
				};
			case `${archivePath}/records/${projectRecordId}`:
				return archiveRecord;
			case `${archivePath}/definition`:
				return archiveCatalog;
			case "/master-data/organizations":
				return organizations;
			case "/master-data/people":
				return { items: people, total: 26 };
			case "/catalog/domains/tree":
				return domainTree;
			case "/infra/data-source-selections":
				return { items: [] };
			default:
				throw new Error(`Unexpected request: ${url}`);
		}
	});
	host = document.createElement("div");
	document.body.appendChild(host);
	root = createRoot(host);
	client = new QueryClient();
});

afterEach(async () => {
	await act(async () => root.unmount());
	client.clear();
	host.remove();
	notifyManager.setNotifyFunction((notify) => notify());
	vi.restoreAllMocks();
});

async function render(path = "/governance/master-data") {
	await act(async () => {
		root.render(
			<MemoryRouter initialEntries={[path]}>
				<QueryClientProvider client={client}>
					<MasterDataPage />
				</QueryClientProvider>
			</MemoryRouter>,
		);
	});
}

async function waitForText(text: string) {
	await vi.waitFor(
		async () => {
			await act(async () => {});
			expect(host.textContent).toContain(text);
		},
		{ timeout: 5000 },
	);
}

async function click(selector: string) {
	const element = host.querySelector<HTMLElement>(selector);
	expect(element).not.toBeNull();
	await act(async () => element?.click());
}

function buttonNamed(name: string, container: ParentNode = host) {
	return Array.from(container.querySelectorAll("button")).find(
		(button) => button.textContent?.replace(/\s+/g, "") === name,
	);
}

async function openArchiveAction(name: string) {
	const button = await vi.waitFor(
		() => {
			const candidate = buttonNamed(name);
			expect(candidate).toBeDefined();
			expect(candidate?.disabled).toBe(false);
			return candidate;
		},
		{ timeout: 5000 },
	);
	await act(async () => button?.click());
	const drawer = document.querySelector(".ant-drawer-content");
	expect(drawer).not.toBeNull();
	return drawer as HTMLElement;
}

it("lets a maintainer start a draft without fetching a template", async () => {
	archiveCatalog.permissions = { edit: true, review: false, publish: true };
	await render(`/governance/master-data?tab=objects&${archiveQuery}`);
	await waitForText("项目档案定义");
	expect(host.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe("业务对象");
	expect(host.querySelector('[role="tab"]')?.textContent).toBe("业务记录");
	expect(get.mock.calls.map(([config]) => config.url)).toEqual([
		domainPath,
		projectObjectsPath,
		`${archivePath}/definition`,
	]);
	const drawer = await openArchiveAction("新建草稿");
	await vi.waitFor(() => {
		expect(drawer.querySelector<HTMLInputElement>("#name")?.value).toBe("项目档案");
	});
	expect(drawer.textContent).toContain("归口部门字段");
	expect(get.mock.calls.map(([config]) => config.url)).toEqual([
		domainPath,
		projectObjectsPath,
		`${archivePath}/definition`,
	]);
});

it("imports and edits all three rule types and registers the definition in an uncoded domain", async () => {
	const definition: ObjectDefinition = {
		name: "财务辅助档案",
		businessKey: "reference_id",
		ownerDepartmentField: "account_owner",
		classificationField: "security_tier",
		fields: [
			{ code: "reference_id", label: "档案编码", dataType: "STRING", maxLength: 40, required: true, reference: null },
			{
				code: "account_owner",
				label: "归口部门",
				dataType: "STRING",
				required: true,
				maxLength: 64,
				reference: "ORGANIZATION",
			},
			{
				code: "security_tier",
				label: "归档密级",
				dataType: "STRING",
				required: false,
				maxLength: 64,
				reference: null,
				allowedValues: ["SECRET"],
			},
			{ code: "completed", label: "已完成", dataType: "BOOLEAN", required: false, maxLength: null, reference: null },
			{ code: "ledger_no", label: "凭证号", dataType: "STRING", required: false, maxLength: 64, reference: null },
			{
				code: "opening",
				label: "期初金额",
				dataType: "DECIMAL",
				required: false,
				maxLength: null,
				reference: null,
				precision: 20,
				scale: 4,
				minValue: "0.0001",
			},
			{ code: "closing", label: "期末金额", dataType: "DECIMAL", required: false, maxLength: null, reference: null },
		],
		rules: [
			{
				type: "REQUIRED_WHEN",
				field: "closing",
				when: { field: "completed", op: "EQ", values: [true] },
				message: "完成时填写期末金额",
			},
			{ type: "COMPARE", left: "closing", op: "GE", right: "opening", message: "期末金额应大于等于期初金额" },
			{
				type: "UNIQUE_WHEN",
				field: "ledger_no",
				when: { field: "completed", op: "EQ", values: [true] },
				message: "完成后凭证号不可重复",
			},
		],
	};
	post.mockRejectedValueOnce(
		Object.assign(new Error("Incompatible"), {
			isAxiosError: true,
			response: {
				status: 409,
				data: { code: "MDM_OBJECT_INCOMPATIBLE_DEFINITION", fields: ["closing", "ownerDepartmentField"] },
			},
		}),
	);
	await render(`/governance/master-data?tab=objects&domain=${financeDomainId}`);
	await waitForText("财务管理域");
	const drawer = await openArchiveAction("新建业务对象");
	const input = drawer.querySelector<HTMLInputElement>('input[type="file"]')!;
	const file = new File([], "financial-record.json", { type: "application/json" });
	Object.defineProperty(file, "text", {
		value: async () => JSON.stringify({ objectCode: "FINANCIAL_RECORD", definition }),
	});
	Object.defineProperty(input, "files", { value: [file] });
	await act(async () => input.dispatchEvent(new Event("change", { bubbles: true })));
	await vi.waitFor(() => expect(drawer.querySelector<HTMLInputElement>("#objectCode")?.value).toBe("FINANCIAL_RECORD"));
	expect(drawer.textContent).toContain("档案编码（reference_id）");
	expect(drawer.textContent).toContain("归口部门（account_owner）");
	expect(drawer.textContent).toContain("归档密级（security_tier）");
	expect(drawer.textContent).toContain("条件唯一");
	expect(buttonNamed("新增规则", drawer)).toBeDefined();
	expect(
		Array.from(drawer.querySelectorAll("button")).filter((button) => button.textContent === "删除规则"),
	).toHaveLength(3);
	const editedRules = definition.rules?.map((rule) => ({ ...rule, message: `${rule.message}，请检查预算数据` })) ?? [];
	await act(async () => {
		const inputValue = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
		for (const [index, rule] of editedRules.entries()) {
			const message = drawer.querySelector<HTMLInputElement>(`#rules_${index}_message`)!;
			inputValue?.call(message, rule.message);
			message.dispatchEvent(new Event("input", { bubbles: true }));
		}
	});
	await act(async () => buttonNamed("保存草稿", drawer)?.click());
	await vi.waitFor(() =>
		expect(post).toHaveBeenCalledWith(
			expect.objectContaining({
				url: financeObjectsPath,
				data: {
					objectCode: "FINANCIAL_RECORD",
					definition: expect.objectContaining({
						businessKey: definition.businessKey,
						ownerDepartmentField: definition.ownerDepartmentField,
						classificationField: definition.classificationField,
						fields: expect.arrayContaining([
							expect.objectContaining({ code: "opening", minValue: "0.0001", precision: 20, scale: 4 }),
						]),
						rules: editedRules,
					}),
				},
			}),
		),
	);
	await vi.waitFor(() => expect(drawer.textContent).toContain("本次变更与正式版本不兼容。"));
	expect(drawer.textContent).toContain("closing、ownerDepartmentField");
	expect(buttonNamed("刷新", drawer)).toBeDefined();
});

it("shows differently structured enumeration and condition values as definition changes", async () => {
	const definitionWith = (values: string[]): ObjectDefinition => ({
		...archiveDefinition,
		fields: [
			...archiveDefinition.fields,
			{
				code: "stage",
				label: "业务阶段",
				dataType: "STRING",
				required: true,
				maxLength: 40,
				reference: null,
				allowedValues: values,
			},
		],
		rules: [
			{
				type: "REQUIRED_WHEN",
				field: archiveDefinition.businessKey,
				when: { field: "stage", op: "IN", values },
				message: "填写业务编码",
			},
		],
	});
	archiveCatalog.permissions = { edit: false, review: true, publish: false };
	archiveCatalog.versions = [
		{ ...archiveVersion(2, "IN_REVIEW"), definition: definitionWith(["A、B"]) },
		{ ...archiveVersion(1, "PUBLISHED"), definition: definitionWith(["A", "B"]) },
	];
	await render(`/governance/master-data?tab=objects&${archiveQuery}`);
	const drawer = await openArchiveAction("待审核（1）");
	const fieldRow = Array.from(drawer.querySelectorAll("tr")).find((row) => row.textContent?.includes("业务阶段"));
	expect(fieldRow?.textContent).toContain("修改");
	expect(fieldRow?.textContent).toContain('"A、B"');
	expect(fieldRow?.textContent).toContain('"A"、"B"');
	const rules = drawer.querySelector('[aria-label="版本校验规则"]');
	expect(rules?.textContent).toContain('新增当 stage 属于 "A、B"');
	expect(rules?.textContent).toContain('删除当 stage 属于 "A"、"B"');
});

it("shows loading while domain permissions are being resolved", async () => {
	get.mockImplementationOnce(() => new Promise(() => {}));
	await render("/governance/master-data?tab=objects");
	expect(host.querySelector(".ant-spin")).toBeTruthy();
	expect(buttonNamed("新建业务对象")).toBeUndefined();
});

it("explains an empty domain list and does not offer registration", async () => {
	get.mockResolvedValueOnce([]);
	await render("/governance/master-data?tab=objects");
	await waitForText("暂无可访问的业务数据域");
	expect(buttonNamed("新建业务对象")).toBeUndefined();
});

it.each([
	[403, "当前账号无权执行此操作。", false],
	[503, "主数据服务暂不可用，请稍后重试。", true],
])("explains domain access or service failure %s", async (status, message, canRetry) => {
	get.mockRejectedValueOnce(
		Object.assign(new Error("Domain unavailable"), { isAxiosError: true, response: { status } }),
	);
	await render("/governance/master-data?tab=objects");
	await waitForText(message);
	expect(Boolean(buttonNamed("重试"))).toBe(canRetry);
});

it("opens the newest draft authored by the maintainer and can jump to a version awaiting publication", async () => {
	archiveCatalog.permissions = { edit: true, review: false, publish: true };
	archiveCatalog.currentVersion = 1;
	archiveCatalog.versions = [
		archiveVersion(1, "PUBLISHED"),
		archiveVersion(2, "DRAFT", actorId),
		archiveVersion(3, "DRAFT", actorId),
		archiveVersion(4, "DRAFT"),
		archiveVersion(5, "APPROVED"),
	];
	await render(`/governance/master-data?tab=objects&${archiveQuery}`);
	await waitForText("项目档案定义");
	const drawer = await openArchiveAction("编辑草稿");
	expect(drawer.textContent).toContain("编辑 V3 草稿");
	const cancel = buttonNamed("取消编辑", drawer);
	expect(cancel).toBeDefined();
	await act(async () => cancel?.click());
	const close = drawer.querySelector<HTMLButtonElement>(".ant-drawer-close");
	expect(close).not.toBeNull();
	await act(async () => close?.click());
	const publishDrawer = await openArchiveAction("待发布（1）");
	expect(publishDrawer.textContent).toContain("V5 字段定义");
	expect(buttonNamed("发布", publishDrawer)).toBeDefined();
});

it("lets the reviewer open an actionable pending version instead of the current published or own version", async () => {
	archiveCatalog.permissions = { edit: false, review: true, publish: false };
	archiveCatalog.currentVersion = 1;
	archiveCatalog.versions = [
		archiveVersion(1, "PUBLISHED"),
		archiveVersion(2, "IN_REVIEW"),
		archiveVersion(3, "IN_REVIEW"),
		archiveVersion(4, "IN_REVIEW", actorId),
	];
	await render(`/governance/master-data?tab=objects&${archiveQuery}`);
	await waitForText("项目档案定义");
	expect(buttonNamed("新建草稿")).toBeUndefined();
	const drawer = await openArchiveAction("待审核（2）");
	expect(drawer.textContent).toContain("V3 字段定义");
	expect(buttonNamed("审核通过", drawer)).toBeDefined();
	expect(buttonNamed("驳回", drawer)).toBeDefined();
	expect(buttonNamed("发布", drawer)).toBeUndefined();
});

it("explains read-only access instead of offering workflow actions", async () => {
	archiveCatalog.currentVersion = 1;
	archiveCatalog.versions = [archiveVersion(1, "PUBLISHED")];
	await render(`/governance/master-data?tab=objects&${archiveQuery}`);
	await waitForText("当前账号可查看已发布版本。");
	expect(buttonNamed("新建草稿")).toBeUndefined();
	expect(buttonNamed("编辑草稿")).toBeUndefined();
	expect(host.querySelector('[role="tabpanel"][aria-hidden="false"]')?.textContent).not.toMatch(/待审核|待发布/);
});

it("opens business records by default and connects an unpublished object to configuration", async () => {
	archiveCatalog.permissions = { edit: true, review: false, publish: true };
	await render();
	await waitForText("该数据域暂无已发布的业务对象");
	expect(host.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe("业务记录");
	expect(get.mock.calls.map(([config]) => config.url)).toEqual([domainPath, projectObjectsPath]);
	await act(async () => buttonNamed("配置对象定义")?.click());
	await waitForText("请选择业务对象");
	expect(host.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe("业务对象");
	expect(buttonNamed("新建草稿")).toBeUndefined();
	expect(get.mock.calls.map(([config]) => config.url)).not.toContain(`${archivePath}/definition`);
});

it("uses the published fields of a coded object in a data domain that has no legacy code", async () => {
	await render(`/governance/master-data?tab=records&domain=${financeDomainId}&object=COST_CENTER`);
	await waitForText("成本中心记录");
	expect(host.querySelector("thead")?.textContent).toContain("核算归口");
	expect(host.querySelector("thead")?.textContent).toContain("访问密级");
	expect(get).toHaveBeenCalledWith(
		expect.objectContaining({
			url: `${financeObjectsPath}/COST_CENTER/records`,
			params: { page: 0, size: 10, keyword: undefined },
		}),
	);
	const drawer = await openArchiveAction("新增记录");
	expect(drawer.textContent).toContain("成本中心编码");
	expect(drawer.textContent).toContain("核算费率");
	expect(drawer.textContent).toContain("核算归口");
	expect(drawer.textContent).toContain("访问密级");
	expect(drawer.textContent).not.toContain("项目编号");
});

it("loads a project record awaiting approval and only offers review to a different user", async () => {
	archiveCatalog.currentVersion = 1;
	archiveCatalog.permissions = { edit: false, review: true, publish: false };
	const pending: BusinessRecordVersion = {
		...archiveVersion(2, "IN_REVIEW"),
		recordId: projectRecordId,
		operation: "UPSERT",
		definitionVersion: 1,
		classification: "SECRET",
		values: { project_no: "PROJ-001", project_model: "新项目名称" },
	};
	archiveRecord.versions = [
		pending,
		{ ...pending, version: 1, status: "PUBLISHED", values: { project_no: "PROJ-001", project_model: "原项目名称" } },
	];
	archiveRecord.currentVersion = 1;
	archiveRecord.recordStatus = "ACTIVE";
	await render(`/governance/master-data?${archiveQuery}`);
	await waitForText("PROJ-001");
	const drawer = await openArchiveAction("查看记录");
	await vi.waitFor(() => expect(drawer.textContent).toContain("V2 记录内容"));
	expect(drawer.textContent).toContain("原项目名称");
	expect(drawer.textContent).toContain("新项目名称");
	expect(buttonNamed("审核通过", drawer)).toBeDefined();
	expect(buttonNamed("编辑草稿", drawer)).toBeUndefined();
	await act(async () => drawer.querySelector<HTMLButtonElement>(".ant-drawer-close")?.click());
	archiveRecord.versions = [{ ...pending, authorId: actorId }, archiveRecord.versions[1]];
	const reopened = await openArchiveAction("查看记录");
	await vi.waitFor(() => expect(reopened.textContent).toContain("V2 记录内容"));
	expect(buttonNamed("审核通过", reopened)).toBeUndefined();
});

it("loads the organization hierarchy and opens personnel using the organization ID even without a code", async () => {
	await render("/governance/master-data?tab=organizations");
	await waitForText("机构总部");
	expect(host.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe("组织机构");
	expect(host.textContent).not.toContain("第一研究部门");
	expect(get).toHaveBeenCalledTimes(1);
	await click("button.ant-table-row-expand-icon");
	await waitForText("第一研究部门");
	await click('button[aria-label="查看第一研究部门的人员"]');
	await waitForText("P001");
	expect(host.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe("人员目录");
	expect(get).toHaveBeenCalledWith(
		expect.objectContaining({
			url: "/master-data/people",
			params: expect.objectContaining({ orgId: "2", page: 0, size: 10 }),
		}),
	);
	expect(host.querySelector('[role="tabpanel"][aria-hidden="false"] .ant-tag')?.textContent).toBe("第一研究部门");
	const clearOrganization = Array.from(host.querySelectorAll("button")).find(
		(button) => button.textContent === "清除组织筛选",
	);
	expect(clearOrganization).toBeDefined();
	await act(async () => clearOrganization?.click());
	expect(get).toHaveBeenLastCalledWith(
		expect.objectContaining({
			url: "/master-data/people",
			params: { orgId: undefined, keyword: undefined, page: 0, size: 10 },
		}),
	);
});

it("requests the next page and resets to the first page when searching within an organization", async () => {
	await render("/governance/master-data?tab=people&orgId=2");
	await waitForText("P001");
	await click('li[title="2"] a');
	expect(get).toHaveBeenCalledWith(
		expect.objectContaining({
			url: "/master-data/people",
			params: expect.objectContaining({ orgId: "2", page: 1, size: 10 }),
		}),
	);
	const input = host.querySelector<HTMLInputElement>('input[aria-label="搜索人员"]');
	expect(input).not.toBeNull();
	await act(async () => {
		Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(input, " 目录用户 ");
		input?.dispatchEvent(new Event("input", { bubbles: true }));
	});
	await click("button.ant-input-search-button");
	expect(get).toHaveBeenLastCalledWith(
		expect.objectContaining({
			url: "/master-data/people",
			params: { orgId: "2", keyword: "目录用户", page: 0, size: 10 },
		}),
	);
});

it("shows a permission error instead of an empty personnel list and leaves organization data lazy", async () => {
	get.mockRejectedValue({ isAxiosError: true, response: { status: 403 } });
	await render("/governance/master-data?tab=people");
	await waitForText("当前账号无权查看人员主数据");
	expect(host.textContent).not.toContain("暂无符合条件的人员");
	expect(get).toHaveBeenCalledTimes(1);
});

it("distinguishes a failed organization request from a successful empty result", async () => {
	get.mockRejectedValueOnce(new Error("directory service unavailable")).mockResolvedValueOnce([]);
	await render("/governance/master-data?tab=organizations");
	await waitForText("组织主数据加载失败");
	await click('[role="alert"] button');
	await waitForText("暂无符合条件的组织");
	expect(host.textContent).not.toContain("组织主数据加载失败");
});

it("opens the configured domain directory and ERP tab without querying the department or personnel directories", async () => {
	await render("/governance/master-data?tab=domains&orgId=2");
	await waitForText("财务管理域");
	expect(host.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe("数据域");
	expect(host.textContent).toContain("项目管理域");
	expect(host.querySelector('[aria-label="查看财务管理域的域内资产"]')?.getAttribute("href")).toBe(
		"/catalog/search?view=table&domain=10000000-0000-0000-0000-000000000002",
	);
	const legacyDomain = host.querySelector('[aria-label="查看财务域的域内资产"]');
	expect(legacyDomain?.getAttribute("href")).toBe(
		"/catalog/search?view=table&domain=10000000-0000-0000-0000-000000000004",
	);
	expect(legacyDomain?.closest("tr")?.textContent).toContain("—");
	const erpTab = Array.from(host.querySelectorAll<HTMLElement>('[role="tab"]')).find(
		(element) => element.textContent === "ERP 来源",
	);
	expect(erpTab).toBeDefined();
	await act(async () => erpTab?.click());
	await waitForText("当前没有可用的 ERP 接入配置");
	expect(get.mock.calls.map(([config]) => config.url)).toEqual([
		"/catalog/domains/tree",
		"/infra/data-source-selections",
	]);
});

it("shows the configured domains without asset links when the asset directory isn't authorized", async () => {
	vi.mocked(useMenuRouteAccess).mockReturnValue(() => false);
	await render("/governance/master-data?tab=domains");
	await waitForText("财务管理域");
	expect(host.querySelector('a[href^="/catalog/search?"]')).toBeNull();
});
