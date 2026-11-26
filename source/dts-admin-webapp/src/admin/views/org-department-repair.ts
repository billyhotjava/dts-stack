import type {
	OrganizationNode,
	UserDepartmentIssue,
	UserDepartmentOutcome,
	UserDepartmentResult,
	UserDepartmentRun,
	UserDepartmentSkipReason,
} from "@/admin/types";
import { isAssignableOrganization } from "./user-department";

export const OUTCOME_LABELS: Record<UserDepartmentOutcome, string> = {
	CONSISTENT: "一致",
	NEEDS_REPAIR: "需修复",
	REPAIRED: "已修复",
	SKIPPED: "需人工处理",
	FAILED: "修复失败",
};

export const OUTCOME_COLORS: Record<UserDepartmentOutcome, string> = {
	CONSISTENT: "default",
	NEEDS_REPAIR: "orange",
	REPAIRED: "green",
	SKIPPED: "gold",
	FAILED: "red",
};

export const ISSUE_LABELS: Record<UserDepartmentIssue, string> = {
	ATTRIBUTE: "部门属性不一致",
	MISSING_GROUP: "未在目标部门组",
	OLD_GROUP: "仍在旧部门组",
	SNAPSHOT: "用户列表部门待规整",
};

export const SKIP_REASON_LABELS: Record<UserDepartmentSkipReason, string> = {
	NO_DEPARTMENT: "未设置所属部门",
	DEPARTMENT_NOT_FOUND: "所属部门在组织机构中不存在",
	DEPARTMENT_AMBIGUOUS: "部门编码或组织 ID 有多个匹配，无法确定归属",
	DEPARTMENT_UNASSIGNABLE: "所属部门已停用或为根组织",
	KEYCLOAK_USER_MISSING: "Keycloak 中没有该账号",
	TARGET_GROUP_MISSING: "所属部门缺少 Keycloak 部门组",
	KEYCLOAK_DEPARTMENT_CONFLICT: "Keycloak 部门属性是另一个部门，需人工确认以哪边为准",
	USER_REMOVED: "检查过程中账号已删除",
	CHECK_CHANGED: "本次检查后人员部门信息发生变化，请重新检查",
	DIRECTORY_BUSY: "人员目录正在更新，请稍后重新检查",
	KEYCLOAK_USER_MISMATCH: "Keycloak 账号标识与用户目录不一致",
	KEYCLOAK_DEPARTMENT_AMBIGUOUS: "Keycloak 部门属性有多个匹配，需人工确认",
};

export type ResultFilter = "ALL" | UserDepartmentOutcome | "MDM_DIFFERS";

export function filterResults(items: readonly UserDepartmentResult[], filter: ResultFilter, keyword: string) {
	const text = keyword.trim().toLowerCase();
	return items.filter((item) => {
		if (filter === "MDM_DIFFERS" ? !item.mdmDiffers : filter !== "ALL" && item.outcome !== filter) return false;
		if (!text) return true;
		return [item.username, item.fullName, item.approvedDeptName, item.approvedDeptCode, item.targetDeptName]
			.filter(Boolean)
			.some((value) => String(value).toLowerCase().includes(text));
	});
}

export function countOf<K extends string>(counts: Partial<Record<K, number>> | undefined, key: K) {
	return counts?.[key] ?? 0;
}

/** 只有最近一次检查完成并写入审计后，才允许修复本批人员；个别人员检查失败时只修复其余待修复人员。 */
export function repairableCount(run: UserDepartmentRun | null | undefined) {
	if (!run || run.mode !== "CHECK" || (run.status !== "DONE" && run.status !== "PARTIAL") || run.auditError != null) {
		return 0;
	}
	return countOf(run.outcomes, "NEEDS_REPAIR");
}

export function describeResult(item: UserDepartmentResult) {
	if (item.outcome === "SKIPPED" && item.skipReason) return SKIP_REASON_LABELS[item.skipReason];
	if (item.outcome === "FAILED") return item.error || "修复失败";
	return item.issues.map((issue) => ISSUE_LABELS[issue]).join("、");
}

/** Keycloak 部门属性；指向另一个部门时带上部门名称。 */
export function keycloakDepartment(item: UserDepartmentResult) {
	if (!item.keycloakDeptCode) return "";
	return item.keycloakDeptName ? `${item.keycloakDeptCode}（${item.keycloakDeptName}）` : item.keycloakDeptCode;
}

function csvCell(value: unknown) {
	const text = value == null ? "" : String(value);
	const safe = /^(?:\s*[=+@-]|[\t\r\n])/u.test(text) ? `'${text}` : text;
	return /[",\r\n]/.test(safe) ? `"${safe.replace(/"/g, '""')}"` : safe;
}

/** 导出给现场核对的清单，Excel 打开不乱码（带 BOM）。 */
export function buildResultCsv(items: readonly UserDepartmentResult[]) {
	const header = [
		"账号",
		"姓名",
		"结果",
		"说明",
		"已审批部门",
		"已审批部门编码",
		"Keycloak 部门属性",
		"当前部门组",
		"目标部门组",
		"院端最近推送部门",
	];
	const rows = items.map((item) => [
		item.username,
		item.fullName,
		OUTCOME_LABELS[item.outcome],
		describeResult(item),
		item.targetDeptName || item.approvedDeptName,
		item.approvedDeptCode,
		keycloakDepartment(item),
		item.departmentGroups.join(" | "),
		item.targetGroupPath,
		item.mdmDiffers ? item.mdmDeptCode : "",
	]);
	return `﻿${[header, ...rows].map((row) => row.map(csvCell).join(",")).join("\r\n")}`;
}

export interface OrganizationStats {
	total: number;
	disabled: number;
	missingCode: number;
	missingGroup: number;
}

/** 部门概况：根组织不计入缺编码和缺组统计。 */
export function organizationStats(nodes: readonly OrganizationNode[]): OrganizationStats {
	const stats: OrganizationStats = { total: 0, disabled: 0, missingCode: 0, missingGroup: 0 };
	const visit = (list: readonly OrganizationNode[]) => {
		for (const node of list) {
			stats.total += 1;
			if (!node.isRoot) {
				if (!isAssignableOrganization(node)) stats.disabled += 1;
				if (!node.deptCode?.trim()) stats.missingCode += 1;
				if (!node.keycloakGroupId?.trim()) stats.missingGroup += 1;
			}
			if (node.children?.length) visit(node.children);
		}
	};
	visit(nodes);
	return stats;
}
