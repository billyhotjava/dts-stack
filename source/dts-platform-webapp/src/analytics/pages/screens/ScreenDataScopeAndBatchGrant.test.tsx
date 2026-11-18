// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DataSourceConfig } from "./types";
import { formatViewerScopeBadgeText, isDepartmentVariableKey } from "./ScreenRuntimeContext";
import {
	ALL_DEPTS_GRANT_TOKEN,
	buildDepartmentLabelMap,
	flattenPlatformOrgDepartments,
	isAllDeptsGrantToken,
	resolveSelectableDepartmentOptions,
} from "./components/orgDepartmentOptions";

const runDatasetQuery = vi.fn();

vi.mock("../../api/analyticsApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("../../api/analyticsApi")>();
	return {
		...actual,
		analyticsApi: {
			...actual.analyticsApi,
			runDatasetQuery: (...args: unknown[]) => runDatasetQuery(...args),
		},
	};
});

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

		expect(isAllDeptsGrantToken("*")).toBe(true);
		expect(isAllDeptsGrantToken(ALL_DEPTS_GRANT_TOKEN)).toBe(true);
		expect(isAllDeptsGrantToken("1204")).toBe(false);
	});
});
