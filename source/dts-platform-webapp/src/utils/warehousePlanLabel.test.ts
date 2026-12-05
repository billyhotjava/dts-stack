import { describe, expect, it } from "vitest";
import { formatDepartmentLabel, formatWarehousePlanLabel, formatWarehousePlanOptionLabels } from "./warehousePlanLabel";

describe("warehousePlanLabel", () => {
	it("formats department-scoped public layer plans with resolved department names and falls back to code", () => {
		const departments = new Map([
			["1202", "财务部"],
			["1203", "信息部"],
		]);
		expect(formatDepartmentLabel("1202", departments)).toBe("财务部");
		expect(formatDepartmentLabel("1853", departments)).toBe("部门 1853");
		expect(formatDepartmentLabel("", departments)).toBe("");

		expect(formatWarehousePlanLabel({ id: "p1", name: "部门公共层", ownerDepartmentId: "1203" }, departments)).toBe(
			"信息部 · 部门公共层",
		);
		expect(formatWarehousePlanLabel({ id: "p2", name: "部门公共层", ownerDept: "1853" }, departments)).toBe(
			"部门 1853 · 部门公共层",
		);
		expect(formatWarehousePlanLabel({ id: "p3", name: "专利分析数仓" }, departments)).toBe("专利分析数仓");
	});

	it("disambiguates duplicate option labels with plan code or short id while preserving suffixes", () => {
		const departments = new Map([
			["1202", "财务部"],
			["1203", "信息部"],
		]);
		const labels = formatWarehousePlanOptionLabels(
			[
				{ id: "plan-1", code: "WP_A", name: "部门公共层", ownerDepartmentId: "1202", status: "草稿" },
				{ id: "plan-2", code: "WP_B", name: "部门公共层", ownerDepartmentId: "1203", status: "草稿" },
				{ id: "plan-3", code: "WP_C", name: "部门公共层", ownerDepartmentId: "1203", status: "草稿" },
				{ id: "12345678-aaaa-bbbb", name: "未归属规划", status: "草稿" },
				{ id: "87654321-cccc-dddd", name: "未归属规划", status: "草稿" },
			],
			departments,
			(plan) => plan.status,
		);

		expect(labels.get("plan-1")).toBe("财务部 · 部门公共层 · 草稿");
		expect(labels.get("plan-2")).toBe("WP_B · 信息部 · 部门公共层 · 草稿");
		expect(labels.get("plan-3")).toBe("WP_C · 信息部 · 部门公共层 · 草稿");
		expect(labels.get("12345678-aaaa-bbbb")).toBe("12345678 · 未归属规划 · 草稿");
		expect(labels.get("87654321-cccc-dddd")).toBe("87654321 · 未归属规划 · 草稿");
	});
});
