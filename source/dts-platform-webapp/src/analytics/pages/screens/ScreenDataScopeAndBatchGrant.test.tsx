// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DataSourceConfig } from "./types";
import { buildApiRuntimeRequest } from "./apiDataSourceRuntime";
import { formatViewerScopeBadgeText, isDepartmentVariableKey } from "./ScreenRuntimeContext";
import {
	ALL_DEPTS_GRANT_TOKEN,
	buildDepartmentLabelMap,
	flattenPlatformOrgDepartments,
	isAllDeptsGrantToken,
	resolveSelectableDepartmentOptions,
} from "./components/orgDepartmentOptions";

const runDatasetQuery = vi.fn();
const getScreenAcl = vi.fn().mockResolvedValue([]);
const revokeScreenGrant = vi.fn();
const addScreenGrant = vi.fn();
const batchAddScreenGrants = vi.fn();

vi.mock("../../api/analyticsApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("../../api/analyticsApi")>();
	return {
		...actual,
		analyticsApi: {
			...actual.analyticsApi,
			runDatasetQuery: (...args: unknown[]) => runDatasetQuery(...args),
			addScreenGrant: (...args: unknown[]) => addScreenGrant(...args),
			batchAddScreenGrants: (...args: unknown[]) => batchAddScreenGrants(...args),
			getCurrentUser: () => Promise.resolve({ id: 9, platform_username: "xiezm" }),
			getScreenAcl,
			revokeScreenGrant,
			listScreenGrants: () =>
				Promise.resolve([
					{
						id: 101,
						screenId: 10,
						granteeType: "USER",
						granteeId: "test1",
						granteeUsername: "test1",
						permission: "VIEWER",
						extraDeptCodes: ["__ALL_DEPTS__"],
					},
				]),
			listPlatformUsers: () =>
				Promise.resolve([{ id: "23", username: "test1", displayName: "测试员工1", deptCode: "2201", deptName: "动力室" }]),
			listPlatformRoles: () =>
				Promise.resolve([{ name: "ROLE_DEPT_LEADER", description: "部门领导" }]),
			listPlatformOrgs: () =>
				Promise.resolve([
					{
						id: 1201,
						name: "S10",
						deptCode: "1201",
						isRoot: true,
						children: [{ id: 1202, name: "财务部", deptCode: "1202" }],
					},
				]),
		},
	};
});

const { ScreenGrantManager } = await import("./components/ScreenGrantManager");
const { ScreenBatchGrantModal } = await import("./components/ScreenBatchGrantModal");

const { clearCardDataSourceCache, isPublishedScreenComponentRuntime, useCardDataSource } = await import(
	"./hooks/useCardDataSource"
);

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

type HookResult = ReturnType<typeof useCardDataSource>;

describe("Sprint 109 F5 — published screen server-side scope & cross-dept grant contracts", () => {
	let container: HTMLDivElement;
	let root: Root;
	let latest: HookResult | null = null;

	function Probe({
		dataSource,
		queryParameters,
		queryContext,
	}: {
		dataSource?: DataSourceConfig;
		queryParameters?: Array<{ name: string; value: string }>;
		queryContext?: Record<string, unknown>;
	}) {
		latest = useCardDataSource(dataSource, undefined, queryParameters, queryContext);
		return null;
	}

	beforeEach(() => {
		runDatasetQuery.mockReset();
		clearCardDataSourceCache();
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
		latest = null;
	});

	it("routes published screen SQL components to type=screen-component without raw client SQL", async () => {
		runDatasetQuery.mockResolvedValue({
			database_id: 7,
			data: { cols: [{ name: "cnt" }], rows: [[42]] },
		});

		const ds: DataSourceConfig = {
			type: "sql",
			sourceType: "sql",
			sqlConfig: {
				databaseId: 7,
				query: "SELECT COUNT(*) AS cnt FROM biz_dwd_project_node_v2 WHERE dept = {{deptCode}}",
				queryTimeoutSeconds: 15,
			},
		};
		const ctx = {
			source: "screen-component",
			componentId: "comp-kpi-1",
			componentType: "number-card",
			mode: "preview",
			globalVariables: { deptCode: "" },
			runtimeMeta: {
				accessMode: "private",
				screenId: 71,
				screenMode: "published",
				viewerScope: {
					scope: "DEPTS",
					deptCodes: ["D01", "D02"],
					deptLabels: { D01: "规划部", D02: "财务部" },
					policyVersion: "pv-1",
				},
			},
		};

		expect(isPublishedScreenComponentRuntime(ctx)).toBe(true);

		await act(async () => {
			root.render(<Probe dataSource={ds} queryContext={ctx} />);
		});

		expect(runDatasetQuery).toHaveBeenCalledTimes(1);
		const sentPayload = runDatasetQuery.mock.calls[0][0] as Record<string, unknown>;
		expect(sentPayload.type).toBe("screen-component");
		expect(sentPayload.native).toBeUndefined();
		expect(sentPayload.query_timeout).toBe(15);
		expect(sentPayload.queryContext).toMatchObject({
			componentId: "comp-kpi-1",
			runtimeMeta: { screenId: 71, screenMode: "published" },
		});
		expect(latest?.error).toBeNull();
		expect(latest?.data?.rows).toEqual([[42]]);
		expect(latest?.data?.databaseId).toBe(7);
	});

	it("routes public screen dataset components to type=screen-component without client queryBody", async () => {
		runDatasetQuery.mockResolvedValue({
			database_id: 9,
			data: { cols: [{ name: "dept" }], rows: [["规划部"]] },
		});

		const ds: DataSourceConfig = {
			type: "dataset",
			sourceType: "dataset",
			datasetConfig: {
				queryBody: { database: 9, type: "query", query: { "source-table": 12 } },
			},
		};
		const ctx = {
			source: "screen-component",
			componentId: "comp-filter-dept",
			componentType: "filter-select",
			mode: "preview",
			globalVariables: {},
			runtimeMeta: {
				accessMode: "public",
				publicScreenUuid: "uuid-screen-71",
				screenMode: "published",
				viewerScope: {
					scope: "ALL",
					deptCodes: [],
					deptLabels: {},
					policyVersion: "pv-all",
				},
			},
		};

		await act(async () => {
			root.render(<Probe dataSource={ds} queryContext={ctx} />);
		});

		expect(runDatasetQuery).toHaveBeenCalledTimes(1);
		const sentPayload = runDatasetQuery.mock.calls[0][0] as Record<string, unknown>;
		expect(sentPayload.type).toBe("screen-component");
		expect(sentPayload.query).toBeUndefined();
		expect(latest?.data?.rows).toEqual([["规划部"]]);
		expect(latest?.data?.databaseId).toBe(9);
	});

	it("flattens non-root active org departments by exact deptCode and formats viewer scope badges", () => {
		const options = flattenPlatformOrgDepartments([
			{
				id: 1201,
				name: "S10",
				deptCode: "1201",
				isRoot: true,
				children: [
					{ id: 1202, name: "财务部", deptCode: "" },
					{ id: 1204, name: "规划部", deptCode: "1204" },
					{ id: 4, name: "已停用部门", deptCode: "D99", disabled: true },
				],
			},
			{
				id: 1651,
				name: "已停用上级节点但含启用子部门",
				deptCode: "IT110",
				isRoot: true,
				disabled: true,
				children: [
					{ id: 1652, name: "S110测试一部", deptCode: "IT11001" },
				],
			},
		]);
		expect(options.map((o) => o.code)).toEqual(["1202", "1204", "IT11001"]);
		const labelMap = buildDepartmentLabelMap(options);
		expect(labelMap.get("1204")).toBe("规划部");

		// Regression for xiezm (institute admin): grant-capabilities returns ALL_DEPTS + allowedDeptCodes=["*"]
		const allSelectable = resolveSelectableDepartmentOptions(options, "ALL_DEPTS", ["*"]);
		expect(allSelectable).toEqual([
			{ value: "1202", label: "财务部（1202）" },
			{ value: "1204", label: "规划部（1204）" },
			{ value: "IT11001", label: "S110测试一部（IT11001）" },
		]);

		const selfSelectable = resolveSelectableDepartmentOptions(options, "SELF_DEPT", ["1204"]);
		expect(selfSelectable).toEqual([{ value: "1204", label: "规划部（1204）" }]);

		expect(isDepartmentVariableKey("deptId")).toBe(true);
		expect(isDepartmentVariableKey("dept_code")).toBe(true);
		expect(isDepartmentVariableKey("leadDept")).toBe(true);
		expect(isDepartmentVariableKey("filterDept")).toBe(true);
		expect(isDepartmentVariableKey("respUnit")).toBe(true);
		expect(isDepartmentVariableKey("department_name")).toBe(true);
		expect(isDepartmentVariableKey("majorProjectId")).toBe(false);

		expect(formatViewerScopeBadgeText({ scope: "ALL", deptCodes: [], deptLabels: {} })).toBe("数据范围：全所");
		expect(
			formatViewerScopeBadgeText({
				scope: "DEPTS",
				deptCodes: ["D01", "D02"],
				deptLabels: { D01: "规划部", D02: "财务部" },
			}),
		).toBe("数据范围：规划部、财务部");
	});

	it("enforces simplified fast-grant UI without expiration or remark fields", () => {
		const grantManagerSource = readFileSync(
			resolve(import.meta.dirname, "./components/ScreenGrantManager.tsx"),
			"utf8",
		);
		const batchModalSource = readFileSync(
			resolve(import.meta.dirname, "./components/ScreenBatchGrantModal.tsx"),
			"utf8",
		);
		const screensPageSource = readFileSync(
			resolve(import.meta.dirname, "./ScreensPage.tsx"),
			"utf8",
		);

		expect(grantManagerSource).toContain("大屏权限");
		expect(grantManagerSource).toContain("此屏可看数据");
		expect(grantManagerSource).toContain("全所部门");
		expect(grantManagerSource).toContain("额外可看部门");
		expect(grantManagerSource).toContain("revokeScreenGrantDept");
		expect(grantManagerSource).not.toContain("validTo");
		expect(grantManagerSource).not.toContain("grantReason");

		expect(batchModalSource).toContain("此屏可看数据");
		expect(batchModalSource).toContain("全所部门");
		expect(batchModalSource).toContain("batchAddScreenGrants");
		expect(batchModalSource).not.toContain("validTo");
		expect(batchModalSource).not.toContain("grantReason");

		// Single batch-grant trigger in toolbar (no duplicate top-right button + banner button)
		expect(screensPageSource.match(/setBatchGrantOpen\(true\)/g)?.length).toBe(1);
		expect(screensPageSource).not.toContain("打开批量权限设置");

		// 3-way scope radio in single & batch modals uses set/overwrite semantics (mergeExtraDepts: false),
		// including sending explicit extraDeptCodes=[] when "仅本部门" is selected; only row "+部门" uses mergeExtraDepts: true.
		expect(grantManagerSource).toMatch(
			/grantScopeMode === 'ALL_DEPTS'\s*\?\s*\{\s*extraDeptCodes:\s*effectiveExtraDeptCodes,\s*mergeExtraDepts:\s*false\s*\}/,
		);
		expect(grantManagerSource).toMatch(/handleAppendExtraDepts[\s\S]*?mergeExtraDepts:\s*true/);
		expect(batchModalSource).toMatch(
			/batchScopeMode === "ALL_DEPTS"\s*\?\s*\{\s*extraDeptCodes:\s*effectiveExtraDeptCodes,\s*mergeExtraDepts:\s*false\s*\}/,
		);

		expect(isAllDeptsGrantToken("*")).toBe(true);
		expect(isAllDeptsGrantToken(ALL_DEPTS_GRANT_TOKEN)).toBe(true);
		expect(isAllDeptsGrantToken("1204")).toBe(false);

		const publishedCockpitReq = buildApiRuntimeRequest(
			{ url: "/bi/api/project-cockpit/screen/overview", method: "GET", params: {} },
			{
				queryContext: {
					componentId: "proj-overview-card",
					runtimeMeta: { accessMode: "private", screenMode: "published", screenId: 21 },
				},
			},
		);
		expect(publishedCockpitReq.params).toEqual({
			screenId: "21",
			componentId: "proj-overview-card",
		});

		const standaloneCockpitReq = buildApiRuntimeRequest(
			{ url: "/bi/api/project-cockpit/summary", method: "GET", params: {} },
			{
				queryContext: {
					componentId: "custom-api",
					runtimeMeta: { accessMode: "private", screenMode: "published", screenId: 21 },
				},
			},
		);
		expect(standaloneCockpitReq.params).toEqual({});
	});

	it("paginates existing grants, excludes owners and retains failed bulk removals for retry", async () => {
		vi.stubGlobal("matchMedia", () => ({ matches: false, addListener() {}, removeListener() {} }));
		const rows = Array.from({ length: 12 }, (_, index) => ({
			id: index, subjectType: "ROLE", subjectId: `role${index}`, perm: index === 0 ? "OWNER" : "READ",
		}));
		getScreenAcl.mockResolvedValueOnce(rows);
		revokeScreenGrant.mockResolvedValueOnce(undefined).mockRejectedValueOnce(new Error("移除请求失败"));
		const confirm = vi.spyOn(window, "confirm").mockReturnValue(true);
		try {
			await act(async () => root.render(<ScreenGrantManager screenId={10} isOwner />));
			const checkboxes = () => container.querySelectorAll<HTMLInputElement>('input[aria-label^="选择权限："]');
			expect(checkboxes()).toHaveLength(9);
			await act(async () => (container.querySelector('[title="2"]') as HTMLElement).click());
			expect(checkboxes()).toHaveLength(2);
			await act(async () => (container.querySelector('[aria-label="选择本页可移除权限"]') as HTMLInputElement).click());
			const submit = Array.from(container.querySelectorAll("button")).find(b => b.textContent?.includes("批量移除"))!;
			await act(async () => submit.click());
			expect(revokeScreenGrant.mock.calls).toEqual([[10, 10], [10, 11]]);
			expect(submit.textContent).toContain("（1）");
			expect(container.textContent).toContain("已移除 1 条");
			const select = container.querySelector<HTMLSelectElement>('[aria-label="按大屏权限筛选"]')!;
			await act(async () => { select.value = "OWNER"; select.dispatchEvent(new Event("change", { bubbles: true })); });
			expect(checkboxes()).toHaveLength(0);
			expect(submit.disabled).toBe(true);
		} finally {
			confirm.mockRestore();
			vi.unstubAllGlobals();
		}
	});

	it("lets a manager grant carry the chosen data scope", async () => {
		addScreenGrant.mockReset().mockResolvedValue({ id: 102 });
		await act(async () => {
			root.render(
				<ScreenGrantManager
					screenId={10}
					isOwner={true}
					capabilities={{
						canManageGrants: true,
						canManageScreenAcl: true,
						canEditClassification: true,
						grantScopeMode: "ALL_DEPTS",
						allowedDeptCodes: ["*"],
						operatorDeptCode: "1204",
					}}
				/>,
			);
		});
		await act(async () => {
			await new Promise((r) => setTimeout(r, 300));
		});

		// 新增授权区的“大屏权限”下拉（已有授权表上方的筛选下拉带 aria-label）。
		const permSelect = Array.from(container.querySelectorAll("select")).find(
			(el) => !el.getAttribute("aria-label") && Array.from(el.options).some((o) => o.value === "MANAGE"),
		);
		if (!permSelect) throw new Error("permission select not found");
		await act(async () => {
			Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, "value")?.set?.call(permSelect, "MANAGE");
			permSelect.dispatchEvent(new Event("change", { bubbles: true }));
		});
		const radios = document.body.querySelectorAll<HTMLInputElement>('input[type="radio"][name*="data-scope"]');
		expect(radios[0].checked).toBe(true);
		expect(radios[0].parentElement?.textContent).toContain("全所部门");

		const candidateRow = Array.from(container.querySelectorAll("tr")).find((tr) => tr.textContent?.includes("test1") && tr.querySelector('input[type="checkbox"]'));
		if (!candidateRow) throw new Error("candidate row not found");
		await act(async () => {
			candidateRow.dispatchEvent(new MouseEvent("click", { bubbles: true }));
		});
		const confirmBtn = Array.from(container.querySelectorAll("button")).find((btn) => btn.textContent?.includes("授权 1 人"));
		if (!confirmBtn) throw new Error("confirm button not found");
		await act(async () => {
			confirmBtn.click();
		});

		expect(addScreenGrant).toHaveBeenCalledWith(10, {
			granteeType: "USER",
			granteeId: "test1",
			permission: "MANAGER",
			extraDeptCodes: [ALL_DEPTS_GRANT_TOKEN],
			mergeExtraDepts: false,
		});
	});

	it("sends explicit empty extraDeptCodes with mergeExtraDepts=false when re-selecting self-dept in single and batch modals", async () => {
		addScreenGrant.mockReset().mockResolvedValue({ id: 101 });
		batchAddScreenGrants.mockReset().mockResolvedValue({ appliedCount: 1, skippedCount: 0, screenCount: 1, results: [] });

		// Verify the default, then explicitly restrict to the recipient’s department.
		await act(async () => {
			root.render(
				<ScreenGrantManager
					screenId={10}
					isOwner={true}
					capabilities={{
						canManageGrants: true,
						canManageScreenAcl: true,
						canEditClassification: true,
						grantScopeMode: "ALL_DEPTS",
						allowedDeptCodes: ["*"],
						operatorDeptCode: "1204",
					}}
				/>,
			);
		});
		await act(async () => {
			await new Promise((r) => setTimeout(r, 300));
		});

		{
			const radios = document.body.querySelectorAll<HTMLInputElement>('input[type="radio"][name*="data-scope"]');
			expect(radios[0].checked).toBe(true);
			expect(radios[0].parentElement?.textContent).toContain("全所部门");
			await act(async () => radios[1].click());
		}
		const candidateRow = Array.from(container.querySelectorAll("tr")).find((tr) => tr.textContent?.includes("test1") && tr.querySelector('input[type="checkbox"]'));
		expect(candidateRow).toBeTruthy();
		await act(async () => {
			candidateRow!.dispatchEvent(new MouseEvent("click", { bubbles: true }));
		});

		const confirmBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("授权 1 人"),
		);
		expect(confirmBtn).toBeTruthy();
		await act(async () => {
			confirmBtn!.click();
		});

		expect(addScreenGrant).toHaveBeenCalledWith(10, {
			granteeType: "USER",
			granteeId: "test1",
			permission: "VIEWER",
			extraDeptCodes: [],
			mergeExtraDepts: false,
		});

		// Repeat for batch grants.
		await act(async () => {
			root.render(
				<ScreenBatchGrantModal
					open={true}
					screens={[
						{
							id: 10,
							name: "财务大屏",
							publishedVersionNo: 1,
							canManageGrants: true,
							canManageScreenAcl: true,
							grantScopeMode: "ALL_DEPTS",
							operatorDeptCode: "1204",
						},
					]}
					onClose={() => {}}
				/>,
			);
		});
		await act(async () => {
			await new Promise((r) => setTimeout(r, 50));
		});

		{
			const radios = document.body.querySelectorAll<HTMLInputElement>('input[type="radio"][name*="data-scope"]');
			expect(radios[0].checked).toBe(true);
			expect(radios[0].parentElement?.textContent).toContain("全所部门");
			await act(async () => radios[1].click());
		}
		const roleCheckbox = Array.from(
			document.body.querySelectorAll<HTMLInputElement>('input[type="checkbox"]'),
		).find((cb) => cb.parentElement?.textContent?.includes("ROLE_DEPT_LEADER") || cb.closest("div")?.parentElement?.textContent?.includes("ROLE_DEPT_LEADER"));
		expect(roleCheckbox).toBeTruthy();
		await act(async () => {
			roleCheckbox!.click();
		});

		const batchSubmitBtn = Array.from(document.body.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("确认批量授权"),
		);
		expect(batchSubmitBtn).toBeTruthy();
		await act(async () => {
			batchSubmitBtn!.click();
		});

		expect(batchAddScreenGrants).toHaveBeenCalledWith({
			screenIds: [10],
			targets: [{ granteeType: "ROLE", granteeId: "ROLE_DEPT_LEADER" }],
			permission: "VIEWER",
			extraDeptCodes: [],
			mergeExtraDepts: false,
		});
	});
});
