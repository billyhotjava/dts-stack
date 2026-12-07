// @vitest-environment jsdom

import { act } from "react";
import { expect, it, vi } from "vitest";
import type { ApprovalTicket, BusinessRecordVersion } from "@/api/services/masterDataBusinessService";
import { useMenuRouteAccess } from "@/hooks/useMenuRouteAccess";
import {
	actorId,
	archivePath,
	archiveVersion,
	buttonNamed,
	click,
	domainPath,
	financeDomainId,
	financeObjectsPath,
	get,
	press,
	projectDomainId,
	projectObjectsPath,
	projectRecordId,
	render,
	setupMasterDataPages,
	state,
	timestamp,
	typeInto,
	waitForLocation,
	waitForText,
} from "./masterDataPages.test.harness";

vi.mock("@/api/apiClient", () => ({ default: { get: vi.fn(), post: vi.fn(), put: vi.fn() } }));
vi.mock("@/hooks/useMenuRouteAccess", () => ({ useMenuRouteAccess: vi.fn() }));
vi.mock("@/store/contextStore", () => ({ useActiveDept: () => "INSTITUTE" }));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ id: "reader" }) }));

setupMasterDataPages();

const base = "/governance/master-data";
const requested = () => get.mock.calls.map(([config]) => config.url);
const selectedTab = () => state.host.querySelector('[role="tab"][aria-selected="true"]')?.textContent;

it.each([
	["", `${base}/records`],
	[
		`?tab=records&domain=${financeDomainId}&object=COST_CENTER`,
		`${base}/records?domain=${financeDomainId}&object=COST_CENTER`,
	],
	["?tab=objects", `${base}/objects`],
	[
		`?tab=objects&domain=${projectDomainId}&object=PROJECT_ARCHIVE`,
		`${base}/objects/${projectDomainId}/PROJECT_ARCHIVE`,
	],
	["?tab=organizations", `${base}/directory`],
	["?tab=people&orgId=2", `${base}/directory?tab=people&orgId=2`],
	["?tab=domains", `${base}/sources`],
	["?tab=erp", `${base}/sources?tab=erp`],
])("redirects the old master-data link %s to its submenu page", async (search, target) => {
	await render(`${base}${search}`);
	await waitForLocation(target);
});

it("opens business records and connects an unpublished object to its configuration page", async () => {
	state.archiveCatalog.permissions = { edit: true, review: false, publish: true };
	await render(`${base}/records`);
	await waitForText("该数据域暂无已发布的业务对象");
	expect(requested()).toEqual([domainPath, projectObjectsPath]);
	await press("配置对象定义");
	await waitForLocation(`${base}/objects?domain=${projectDomainId}`);
	await waitForText("项目档案");
	expect(requested()).not.toContain(`${archivePath}/definition`);
});

it("uses the published fields of a coded object in a data domain that has no legacy code", async () => {
	await render(`${base}/records?domain=${financeDomainId}&object=COST_CENTER`);
	await waitForText("成本中心记录");
	expect(state.host.querySelector("thead")?.textContent).toContain("核算归口");
	expect(state.host.querySelector("thead")?.textContent).toContain("访问密级");
	expect(get).toHaveBeenCalledWith(
		expect.objectContaining({
			url: `${financeObjectsPath}/COST_CENTER/records`,
			params: { page: 0, size: 10, keyword: undefined },
		}),
	);
	await press("新增记录");
	const drawer = document.querySelector(".ant-drawer-content");
	expect(drawer?.textContent).toContain("成本中心编码");
	expect(drawer?.textContent).toContain("核算费率");
	expect(drawer?.textContent).toContain("核算归口");
	expect(drawer?.textContent).toContain("访问密级");
	expect(drawer?.textContent).not.toContain("项目编号");
});

it("loads a project record awaiting approval and only offers review to a different user", async () => {
	state.archiveCatalog.currentVersion = 1;
	state.archiveCatalog.permissions = { edit: false, review: true, publish: false };
	const pending: BusinessRecordVersion = {
		...archiveVersion(2, "IN_REVIEW"),
		recordId: projectRecordId,
		operation: "UPSERT",
		definitionVersion: 1,
		classification: "SECRET",
		values: { project_no: "PROJ-001", project_model: "新项目名称" },
	};
	state.archiveRecord.versions = [
		pending,
		{ ...pending, version: 1, status: "PUBLISHED", values: { project_no: "PROJ-001", project_model: "原项目名称" } },
	];
	state.archiveRecord.currentVersion = 1;
	state.archiveRecord.recordStatus = "ACTIVE";
	await render(`${base}/records?domain=${projectDomainId}&object=PROJECT_ARCHIVE`);
	await waitForText("PROJ-001");
	await press("查看记录");
	const drawer = document.querySelector(".ant-drawer-content") as HTMLElement;
	await vi.waitFor(() => expect(drawer.textContent).toContain("V2 记录内容"));
	expect(drawer.textContent).toContain("原项目名称");
	expect(drawer.textContent).toContain("新项目名称");
	expect(buttonNamed("审核通过", drawer)).toBeDefined();
	expect(buttonNamed("编辑草稿", drawer)).toBeUndefined();
	await act(async () => drawer.querySelector<HTMLButtonElement>(".ant-drawer-close")?.click());
	state.archiveRecord.versions = [{ ...pending, authorId: actorId }, state.archiveRecord.versions[1]];
	await press("查看记录");
	const reopened = document.querySelector(".ant-drawer-content") as HTMLElement;
	await vi.waitFor(() => expect(reopened.textContent).toContain("V2 记录内容"));
	expect(buttonNamed("审核通过", reopened)).toBeUndefined();
});

const ticket = (overrides: Partial<ApprovalTicket>): ApprovalTicket => ({
	id: "ticket-1",
	subjectType: "DEFINITION",
	domainId: projectDomainId,
	domainName: "项目管理域",
	objectCode: "PROJECT_ARCHIVE",
	objectName: "项目档案",
	recordId: null,
	businessKey: null,
	version: 2,
	provider: "BUILTIN",
	status: "PENDING",
	submitterId: "another-account",
	decidedBy: null,
	decisionComment: null,
	externalRef: null,
	createdAt: timestamp,
	decidedAt: null,
	...overrides,
});

it("lists pending approvals and opens a definition version for review", async () => {
	state.archiveCatalog.permissions = { edit: false, review: true, publish: false };
	state.archiveCatalog.versions = [archiveVersion(2, "IN_REVIEW")];
	state.approvals = [
		ticket({}),
		ticket({
			id: "ticket-2",
			subjectType: "RECORD",
			recordId: projectRecordId,
			businessKey: "PROJ-001",
			version: 4,
			provider: "EXTERNAL",
		}),
	];
	await render(`${base}/approvals`);
	await waitForText("外部审批系统");
	expect(selectedTab()).toBe("待我审批");
	expect(get).toHaveBeenCalledWith(
		expect.objectContaining({ url: `${domainPath}/approvals`, params: { scope: "review" } }),
	);
	expect(state.host.textContent).toContain("平台审批");
	expect(state.host.querySelector('[aria-label="查看项目档案 V4"]')).not.toBeNull();
	await click('[aria-label="处理项目档案 V2"]');
	await waitForLocation(`${base}/objects/${projectDomainId}/PROJECT_ARCHIVE?version=2`);
	await waitForText("V2 字段定义");
	expect(buttonNamed("审核通过")).toBeDefined();
});

it("shows the submitter's own approvals with the decision and opens the record version", async () => {
	state.approvals = [
		ticket({
			subjectType: "RECORD",
			recordId: projectRecordId,
			businessKey: "PROJ-001",
			status: "REJECTED",
			decidedBy: "reviewer-account",
			decisionComment: "项目名称与立项文件不一致",
		}),
	];
	await render(`${base}/approvals?tab=mine`);
	await waitForText("项目名称与立项文件不一致");
	expect(selectedTab()).toBe("我提交的");
	expect(get).toHaveBeenCalledWith(
		expect.objectContaining({ url: `${domainPath}/approvals`, params: { scope: "mine" } }),
	);
	expect(state.host.textContent).toContain("已驳回");
	expect(state.host.textContent).toContain("reviewer-account");
	await click('[aria-label="查看项目档案 V2"]');
	await waitForLocation(
		`${base}/records?domain=${projectDomainId}&object=PROJECT_ARCHIVE&record=${projectRecordId}&version=2`,
	);
});

it("explains an empty approval list", async () => {
	await render(`${base}/approvals`);
	await waitForText("暂无待你审批的事项");
});

it("loads the organization hierarchy and opens personnel using the organization ID even without a code", async () => {
	await render(`${base}/directory`);
	await waitForText("机构总部");
	expect(selectedTab()).toBe("组织机构");
	expect(state.host.textContent).not.toContain("第一研究部门");
	expect(get).toHaveBeenCalledTimes(1);
	await click("button.ant-table-row-expand-icon");
	await waitForText("第一研究部门");
	await click('button[aria-label="查看第一研究部门的人员"]');
	await waitForText("P001");
	expect(selectedTab()).toBe("人员目录");
	expect(state.location).toBe(`${base}/directory?tab=people&orgId=2`);
	expect(get).toHaveBeenCalledWith(
		expect.objectContaining({
			url: "/master-data/people",
			params: expect.objectContaining({ orgId: "2", page: 0, size: 10 }),
		}),
	);
	expect(state.host.querySelector('[role="tabpanel"][aria-hidden="false"] .ant-tag')?.textContent).toBe("第一研究部门");
	await press("清除组织筛选");
	expect(get).toHaveBeenLastCalledWith(
		expect.objectContaining({
			url: "/master-data/people",
			params: { orgId: undefined, keyword: undefined, page: 0, size: 10 },
		}),
	);
});

it("requests the next page and resets to the first page when searching within an organization", async () => {
	await render(`${base}/directory?tab=people&orgId=2`);
	await waitForText("P001");
	await click('li[title="2"] a');
	expect(get).toHaveBeenCalledWith(
		expect.objectContaining({
			url: "/master-data/people",
			params: expect.objectContaining({ orgId: "2", page: 1, size: 10 }),
		}),
	);
	await typeInto(state.host.querySelector('input[aria-label="搜索人员"]') as HTMLInputElement, " 目录用户 ");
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
	await render(`${base}/directory?tab=people`);
	await waitForText("当前账号无权查看人员主数据");
	expect(state.host.textContent).not.toContain("暂无符合条件的人员");
	expect(get).toHaveBeenCalledTimes(1);
});

it("distinguishes a failed organization request from a successful empty result", async () => {
	get.mockRejectedValueOnce(new Error("directory service unavailable")).mockResolvedValueOnce([]);
	await render(`${base}/directory`);
	await waitForText("组织主数据加载失败");
	await click('[role="alert"] button');
	await waitForText("暂无符合条件的组织");
	expect(state.host.textContent).not.toContain("组织主数据加载失败");
});

it("opens the configured domain directory and ERP tab without querying the department or personnel directories", async () => {
	await render(`${base}/sources`);
	await waitForText("财务管理域");
	expect(selectedTab()).toBe("数据域");
	expect(state.host.textContent).toContain("项目管理域");
	expect(state.host.querySelector('[aria-label="查看财务管理域的域内资产"]')?.getAttribute("href")).toBe(
		"/catalog/search?view=table&domain=10000000-0000-0000-0000-000000000002",
	);
	const legacyDomain = state.host.querySelector('[aria-label="查看财务域的域内资产"]');
	expect(legacyDomain?.getAttribute("href")).toBe(
		"/catalog/search?view=table&domain=10000000-0000-0000-0000-000000000004",
	);
	expect(legacyDomain?.closest("tr")?.textContent).toContain("—");
	const erpTab = Array.from(state.host.querySelectorAll<HTMLElement>('[role="tab"]')).find(
		(element) => element.textContent === "ERP 来源",
	);
	await act(async () => erpTab?.click());
	await waitForText("当前没有可用的 ERP 接入配置");
	expect(state.location).toBe(`${base}/sources?tab=erp`);
	expect(requested()).toEqual(["/catalog/domains/tree", "/infra/data-source-selections"]);
});

it("shows the configured domains without asset links when the asset directory isn't authorized", async () => {
	vi.mocked(useMenuRouteAccess).mockReturnValue(() => false);
	await render(`${base}/sources`);
	await waitForText("财务管理域");
	expect(state.host.querySelector('a[href^="/catalog/search?"]')).toBeNull();
});
