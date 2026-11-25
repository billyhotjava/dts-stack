import { describe, expect, it } from "vitest";
import {
	buildOrgOptions,
	isAssignableOrganization,
	needsUserOrganizationUpdate,
	resolveUserOrganizationPath,
	type UserOrganizationNode,
} from "./user-department";

const oldPath = "/院/旧部门";
const newPath = "/院/新部门";
const organizations = {
	[oldPath]: { id: 123, deptCode: "D01", name: "旧部门" },
	[newPath]: { id: 456, deptCode: "D02", name: "新部门" },
	"/院/数字部门编码": { id: 789, deptCode: "456", name: "数字部门编码" },
};

describe("user department editing", () => {
	it("shows the approved department even while the previous group remains", () => {
		expect(resolveUserOrganizationPath(" d02 ", [oldPath], organizations)).toBe(newPath);
	});

	it("resolves organization codes before historical numeric identifiers", () => {
		expect(resolveUserOrganizationPath("456", [oldPath], organizations)).toBe("/院/数字部门编码");
		expect(resolveUserOrganizationPath("123", [], organizations)).toBe(oldPath);
	});

	it("uses a known group only when the department code is missing", () => {
		expect(resolveUserOrganizationPath(undefined, ["/应用分组", "院/旧部门"], organizations)).toBe(oldPath);
		expect(resolveUserOrganizationPath("D99", [oldPath], organizations)).toBeUndefined();
	});

	it("submits the approved department to repair an old membership, or a newly selected department", () => {
		expect(needsUserOrganizationUpdate({ status: "1" }, newPath, newPath, [oldPath])).toBe(true);
		expect(needsUserOrganizationUpdate({ status: "1" }, newPath, newPath, [])).toBe(true);
		expect(needsUserOrganizationUpdate({ status: "1" }, newPath, oldPath, [oldPath])).toBe(true);
	});

	it("does not resubmit an unchanged department when editing other user information", () => {
		expect(needsUserOrganizationUpdate({}, newPath, newPath, ["/应用分组", newPath])).toBe(false);
		expect(needsUserOrganizationUpdate({}, newPath, newPath, null)).toBe(false);
		expect(needsUserOrganizationUpdate({}, newPath, newPath, undefined)).toBe(false);
	});

	it("skips membership repair for a department without an expected Keycloak group", () => {
		expect(needsUserOrganizationUpdate({}, newPath, newPath, [], false)).toBe(false);
		expect(needsUserOrganizationUpdate({}, newPath, newPath, [oldPath], false)).toBe(false);
		expect(needsUserOrganizationUpdate({}, newPath, oldPath, [oldPath], false)).toBe(true);
	});

	it("only allows enabled non-root organizations as a person's department", () => {
		expect(isAssignableOrganization({ isRoot: true })).toBe(false);
		expect(isAssignableOrganization({ status: "0" })).toBe(false);
		expect(isAssignableOrganization({ status: "DISABLED" })).toBe(false);
		expect(isAssignableOrganization({})).toBe(true);
		expect(isAssignableOrganization({ status: " " })).toBe(true);
		expect(isAssignableOrganization({ status: "1" })).toBe(true);
		expect(isAssignableOrganization({ status: "active" })).toBe(true);
	});

	it.each([{ isRoot: true }, { status: "0" }, { status: "DISABLED" }])(
		"does not repair an unchanged legacy organization that cannot be assigned (%j)",
		(organization) => {
			expect(needsUserOrganizationUpdate(organization, oldPath, oldPath, [])).toBe(false);
			expect(needsUserOrganizationUpdate(organization, oldPath, oldPath, [newPath])).toBe(false);
		},
	);

	it("keeps the root and inactive parent visible while preserving the enabled child and current department", () => {
		const enabledChild = { id: 456, name: "新部门", deptCode: "D02", status: "1" };
		const inactiveParent = { id: 123, name: "旧部门", deptCode: "D01", status: "0", children: [enabledChild] };
		const root = { id: 1, name: "院", deptCode: "ROOT", isRoot: true, children: [inactiveParent] };
		const index: Record<string, UserOrganizationNode> = {};

		const options = buildOrgOptions([root], [], index);

		expect(options).toMatchObject([
			{
				value: "/院",
				selectable: false,
				children: [
					{
						value: oldPath,
						selectable: false,
						children: [{ value: `${oldPath}/新部门`, selectable: true }],
					},
				],
			},
		]);
		expect(resolveUserOrganizationPath("D01", [], index)).toBe(oldPath);
		expect(resolveUserOrganizationPath("ROOT", [], index)).toBe("/院");
	});
});
