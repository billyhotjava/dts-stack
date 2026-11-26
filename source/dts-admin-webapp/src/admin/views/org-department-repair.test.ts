import { describe, expect, it } from "vitest";
import type { OrganizationNode, UserDepartmentResult, UserDepartmentRun } from "@/admin/types";
import {
	buildResultCsv,
	describeResult,
	filterResults,
	keycloakDepartment,
	organizationStats,
	repairableCount,
} from "./org-department-repair";

function result(overrides: Partial<UserDepartmentResult>): UserDepartmentResult {
	return {
		username: "zhangsan",
		fullName: "张三",
		outcome: "NEEDS_REPAIR",
		issues: ["ATTRIBUTE"],
		skipReason: null,
		error: null,
		approvedDeptCode: "D100",
		approvedDeptName: "财务部",
		keycloakDeptCode: "12",
		departmentGroups: ["/院/综合部"],
		targetDeptCode: "D100",
		targetDeptName: "财务部",
		targetGroupPath: "/院/财务部",
		mdmDeptCode: null,
		mdmDiffers: false,
		...overrides,
	};
}

function run(overrides: Partial<UserDepartmentRun>): UserDepartmentRun {
	return {
		runId: "r1",
		mode: "CHECK",
		status: "DONE",
		actor: "sysadmin",
		startedAt: "2026-11-26T08:00:00Z",
		finishedAt: "2026-11-26T08:01:00Z",
		total: 3,
		processed: 3,
		outcomes: { NEEDS_REPAIR: 2, CONSISTENT: 1 },
		issues: {},
		skipReasons: {},
		mdmDiffers: 0,
		items: [],
		error: null,
		...overrides,
	};
}

describe("人员部门检查结果", () => {
	it("按结果、院端差异和关键字筛选", () => {
		const items = [
			result({ username: "a", fullName: "张三" }),
			result({ username: "b", fullName: "李四", outcome: "SKIPPED", skipReason: "DEPARTMENT_AMBIGUOUS" }),
			result({ username: "c", fullName: "王五", mdmDiffers: true, mdmDeptCode: "D200", approvedDeptName: "人事部" }),
		];
		expect(filterResults(items, "ALL", "").map((i) => i.username)).toEqual(["a", "b", "c"]);
		expect(filterResults(items, "SKIPPED", "").map((i) => i.username)).toEqual(["b"]);
		expect(filterResults(items, "MDM_DIFFERS", "").map((i) => i.username)).toEqual(["c"]);
		expect(filterResults(items, "ALL", "李四").map((i) => i.username)).toEqual(["b"]);
		expect(filterResults(items, "ALL", "人事").map((i) => i.username)).toEqual(["c"]);
	});

	it("只有完成且审计写入成功的检查才能发起修复", () => {
		expect(repairableCount(run({}))).toBe(2);
		expect(repairableCount(run({ status: "RUNNING" }))).toBe(0);
		// 个别人员检查失败不影响修复其余人员。
		expect(repairableCount(run({ status: "PARTIAL", outcomes: { NEEDS_REPAIR: 2, FAILED: 1 } }))).toBe(2);
		expect(repairableCount(run({ status: "FAILED", error: "Keycloak 不可用" }))).toBe(0);
		expect(repairableCount(run({ auditError: "审计写入失败" }))).toBe(0);
		expect(repairableCount(run({ mode: "REPAIR", outcomes: { REPAIRED: 2 } }))).toBe(0);
		expect(repairableCount(null)).toBe(0);
	});

	it("说明文字区分跳过原因、失败信息和问题项", () => {
		expect(describeResult(result({ issues: ["ATTRIBUTE", "OLD_GROUP"] }))).toBe("部门属性不一致、仍在旧部门组");
		expect(describeResult(result({ outcome: "SKIPPED", skipReason: "DEPARTMENT_AMBIGUOUS" }))).toContain(
			"无法确定归属",
		);
		expect(describeResult(result({ outcome: "FAILED", error: "Keycloak 401" }))).toBe("Keycloak 401");
		expect(describeResult(result({ outcome: "SKIPPED", skipReason: "KEYCLOAK_DEPARTMENT_CONFLICT" }))).toContain(
			"需人工确认",
		);
	});

	it("Keycloak 部门属性指向另一个部门时带上部门名称", () => {
		expect(keycloakDepartment(result({ keycloakDeptCode: "D01", keycloakDeptName: "综合部" }))).toBe("D01（综合部）");
		expect(keycloakDepartment(result({ keycloakDeptCode: "12" }))).toBe("12");
		expect(keycloakDepartment(result({ keycloakDeptCode: null }))).toBe("");
		expect(buildResultCsv([result({ keycloakDeptCode: "D01", keycloakDeptName: "综合部" })])).toContain(
			"D01（综合部）",
		);
	});

	it("导出清单带 BOM，含逗号和引号的内容加引号", () => {
		const csv = buildResultCsv([result({ fullName: '张"三', departmentGroups: ["/院/综合部", "/院/a,b"] })]);
		expect(csv.startsWith("﻿账号,姓名,结果")).toBe(true);
		const [, row] = csv.slice(1).split("\r\n");
		expect(row).toContain('"张""三"');
		expect(row).toContain('"/院/综合部 | /院/a,b"');
		expect(row.split(",")[2]).toBe("需修复");
	});

	it("导出将公式前缀和控制字符按文本处理", () => {
		const csv = buildResultCsv([
			result({
				fullName: "=1+1",
				approvedDeptCode: "  +1",
				keycloakDeptCode: "\t@A1",
				mdmDeptCode: "-1",
				mdmDiffers: true,
			}),
		]);
		expect(csv).toContain(",'=1+1,");
		expect(csv).toContain(",'  +1,");
		expect(csv).toContain(",'\t@A1,");
		expect(csv).toContain(",'-1");
	});
});

describe("部门概况", () => {
	it("根组织不计入停用、缺编码和缺组", () => {
		const tree: OrganizationNode[] = [
			{
				id: 1,
				name: "院",
				isRoot: true,
				children: [
					{ id: 2, name: "财务部", deptCode: "D100", keycloakGroupId: "g2", status: "ACTIVE", children: [] },
					{ id: 3, name: "旧部门", deptCode: " ", status: "0", children: [] },
				],
			} as OrganizationNode,
		];
		expect(organizationStats(tree)).toEqual({ total: 3, disabled: 1, missingCode: 1, missingGroup: 1 });
	});
});
