// @vitest-environment jsdom
import { act } from "react";
import { expect, it, vi } from "vitest";
import {
	actorId,
	archiveDefinition,
	archivePath,
	archiveVersion,
	buttonNamed,
	domainPath,
	financeDomainId,
	financeObjectsPath,
	get,
	type ObjectDefinition,
	post,
	press,
	projectDomainId,
	put,
	render,
	setupMasterDataPages,
	state,
	typeInto,
	waitForLocation,
	waitForText,
} from "./masterDataPages.test.harness";

vi.mock("@/api/apiClient", () => ({ default: { get: vi.fn(), post: vi.fn(), put: vi.fn() } }));
vi.mock("@/hooks/useMenuRouteAccess", () => ({ useMenuRouteAccess: vi.fn() }));
vi.mock("@/store/contextStore", () => ({ useActiveDept: () => "INSTITUTE" }));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ id: "reader" }) }));

setupMasterDataPages();

const objects = "/governance/master-data/objects";
const archiveDetail = `${objects}/${projectDomainId}/PROJECT_ARCHIVE`;
const requested = () => get.mock.calls.map(([config]) => config.url);

it("lists the domain's objects and opens a definition on its own page", async () => {
	state.archiveCatalog.currentVersion = 1;
	await render(objects);
	await waitForText("项目档案");
	expect(buttonNamed("新建业务对象")).toBeUndefined();
	expect(buttonNamed("管理记录")).toBeDefined();
	await press("查看定义");
	await waitForLocation(archiveDetail);
	await waitForText("项目档案定义");
	expect(document.querySelector(".ant-drawer")).toBeNull();
});

it("lets a maintainer start a draft on the edit page without fetching a template", async () => {
	state.archiveCatalog.permissions = { edit: true, review: false, publish: true };
	await render(archiveDetail);
	await waitForText("项目档案定义");
	await press("新建草稿");
	await waitForLocation(`${archiveDetail}/edit`);
	await vi.waitFor(() => expect(document.querySelector<HTMLInputElement>("#name")?.value).toBe("项目档案"));
	expect(state.host.textContent).toContain("新建项目档案草稿");
	expect(state.host.textContent).toContain("归口部门字段");
	expect(document.querySelector(".ant-drawer, .ant-modal")).toBeNull();
	expect(requested().some((url) => url.includes("template"))).toBe(false);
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
	post
		.mockRejectedValueOnce(
			Object.assign(new Error("Incompatible"), {
				isAxiosError: true,
				response: {
					status: 409,
					data: { code: "MDM_OBJECT_INCOMPATIBLE_DEFINITION", fields: ["closing", "ownerDepartmentField"] },
				},
			}),
		)
		.mockResolvedValueOnce({ version: 1 });
	await render(`${objects}?domain=${financeDomainId}`);
	await press("新建业务对象");
	await waitForLocation(`${objects}/new?domain=${financeDomainId}`);
	await waitForText("导入定义文件");
	const input = state.host.querySelector<HTMLInputElement>('input[type="file"]') as HTMLInputElement;
	const file = new File([], "financial-record.json", { type: "application/json" });
	Object.defineProperty(file, "text", {
		value: async () => JSON.stringify({ objectCode: "FINANCIAL_RECORD", definition }),
	});
	Object.defineProperty(input, "files", { value: [file] });
	await act(async () => input.dispatchEvent(new Event("change", { bubbles: true })));
	await vi.waitFor(() =>
		expect(state.host.querySelector<HTMLInputElement>("#objectCode")?.value).toBe("FINANCIAL_RECORD"),
	);
	expect(state.host.textContent).toContain("档案编码（reference_id）");
	expect(state.host.textContent).toContain("归口部门（account_owner）");
	expect(state.host.textContent).toContain("归档密级（security_tier）");
	expect(state.host.textContent).toContain("条件唯一");
	expect(buttonNamed("新增规则")).toBeDefined();
	expect(
		Array.from(state.host.querySelectorAll("button")).filter((button) => button.textContent === "删除规则"),
	).toHaveLength(3);
	const editedRules = definition.rules?.map((rule) => ({ ...rule, message: `${rule.message}，请检查预算数据` })) ?? [];
	for (const [index, rule] of editedRules.entries()) {
		await typeInto(state.host.querySelector(`#rules_${index}_message`) as HTMLInputElement, rule.message);
	}
	await press("保存草稿");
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
	await waitForText("本次变更与正式版本不兼容。");
	expect(state.host.textContent).toContain("closing、ownerDepartmentField");
	await press("保存草稿");
	await waitForLocation(`${objects}/${financeDomainId}/FINANCIAL_RECORD`);
}, 30_000);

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
	state.archiveCatalog.permissions = { edit: false, review: true, publish: false };
	state.archiveCatalog.currentVersion = 1;
	state.archiveCatalog.versions = [
		{ ...archiveVersion(2, "IN_REVIEW"), definition: definitionWith(["A、B"]) },
		{ ...archiveVersion(1, "PUBLISHED"), definition: definitionWith(["A", "B"]) },
	];
	await render(archiveDetail);
	await press("待审核（1）");
	await waitForLocation(`${archiveDetail}?version=2`);
	await waitForText("V2 字段定义");
	const fieldRow = Array.from(state.host.querySelectorAll("tr")).find((row) => row.textContent?.includes("业务阶段"));
	expect(fieldRow?.textContent).toContain("修改");
	expect(fieldRow?.textContent).toContain('"A、B"');
	expect(fieldRow?.textContent).toContain('"A"、"B"');
	const rules = state.host.querySelector('[aria-label="版本校验规则"]');
	expect(rules?.textContent).toContain('新增当 stage 属于 "A、B"');
	expect(rules?.textContent).toContain('删除当 stage 属于 "A"、"B"');
});

it("shows loading while domain permissions are being resolved", async () => {
	get.mockImplementationOnce(() => new Promise(() => {}));
	await render(objects);
	expect(state.host.querySelector(".ant-spin")).toBeTruthy();
	expect(buttonNamed("新建业务对象")).toBeUndefined();
});

it("explains an empty domain list and does not offer registration", async () => {
	get.mockResolvedValueOnce([]);
	await render(objects);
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
	await render(objects);
	await waitForText(message);
	expect(Boolean(buttonNamed("重试"))).toBe(canRetry);
});

it("edits the maintainer's newest draft on its own page and returns to the saved version", async () => {
	state.archiveCatalog.permissions = { edit: true, review: false, publish: true };
	state.archiveCatalog.currentVersion = 1;
	state.archiveCatalog.versions = [
		archiveVersion(1, "PUBLISHED"),
		archiveVersion(2, "DRAFT", actorId),
		{
			...archiveVersion(3, "DRAFT", actorId),
			definition: {
				...archiveDefinition,
				ownerDepartmentField: "owner_department",
				fields: [
					...archiveDefinition.fields,
					{
						code: "owner_department",
						label: "归口部门",
						dataType: "STRING",
						required: true,
						maxLength: 64,
						reference: "ORGANIZATION",
					},
				],
			},
		},
		archiveVersion(4, "DRAFT"),
		archiveVersion(5, "APPROVED"),
	];
	await render(archiveDetail);
	await press("编辑草稿");
	await waitForLocation(`${archiveDetail}/edit?version=3`);
	await waitForText("编辑项目档案 V3 草稿");
	await press("取消编辑");
	await waitForLocation(`${archiveDetail}?version=3`);
	await press("待发布（1）");
	await waitForText("V5 字段定义");
	expect(buttonNamed("发布")).toBeDefined();

	put.mockResolvedValueOnce({ version: 3 });
	await press("编辑草稿");
	await waitForText("编辑项目档案 V3 草稿");
	await press("保存草稿");
	await vi.waitFor(() =>
		expect(put).toHaveBeenCalledWith(
			expect.objectContaining({
				url: `${archivePath}/definition/versions/3`,
				data: expect.objectContaining({ revision: 1 }),
			}),
		),
	);
	await waitForLocation(`${archiveDetail}?version=3`);
}, 30_000);

it("refuses to edit a version that is not the maintainer's draft", async () => {
	state.archiveCatalog.permissions = { edit: true, review: false, publish: false };
	state.archiveCatalog.versions = [archiveVersion(4, "DRAFT")];
	await render(`${archiveDetail}/edit?version=4`);
	await waitForText("V4 不是你可以继续编辑的草稿");
	expect(buttonNamed("保存草稿")).toBeUndefined();
});

it("lets the reviewer open an actionable pending version instead of the current published or own version", async () => {
	state.archiveCatalog.permissions = { edit: false, review: true, publish: false };
	state.archiveCatalog.currentVersion = 1;
	state.archiveCatalog.versions = [
		archiveVersion(1, "PUBLISHED"),
		archiveVersion(2, "IN_REVIEW"),
		archiveVersion(3, "IN_REVIEW"),
		archiveVersion(4, "IN_REVIEW", actorId),
	];
	await render(archiveDetail);
	await waitForText("V1 字段定义");
	expect(buttonNamed("新建草稿")).toBeUndefined();
	await press("待审核（2）");
	await waitForText("V3 字段定义");
	expect(buttonNamed("审核通过")).toBeDefined();
	expect(buttonNamed("驳回")).toBeDefined();
	expect(buttonNamed("发布")).toBeUndefined();
});

it("explains read-only access instead of offering workflow actions", async () => {
	state.archiveCatalog.currentVersion = 1;
	state.archiveCatalog.versions = [archiveVersion(1, "PUBLISHED")];
	await render(archiveDetail);
	await waitForText("当前账号可查看已发布版本。");
	expect(buttonNamed("新建草稿")).toBeUndefined();
	expect(buttonNamed("编辑草稿")).toBeUndefined();
	expect(state.host.textContent).not.toMatch(/待审核|待发布/);
	expect(requested()).toEqual(expect.arrayContaining([`${archivePath}/definition`, domainPath]));
});
