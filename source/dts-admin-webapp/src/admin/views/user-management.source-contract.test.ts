import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";

const source = fs.readFileSync(path.join(import.meta.dirname, "user-management.tsx"), "utf8");

describe("user management list contract", () => {
	it("does not expose email as a top-level table column", () => {
		expect(source).not.toMatch(/title:\s*"邮箱"[\s\S]{0,160}dataIndex:\s*"email"/);
	});

	it("shows the original person code as the user name and keeps the keycloak login visible", () => {
		expect(source).toMatch(/const code = record\.personCode\?\.trim\(\)/);
		expect(source).toContain("Keycloak 账号名：");
		expect(source).toMatch(/record\.personCode \|\| record\.username/);
	});

	it("offers account-status, MDM-status, fullName, department, security-level and role filters wired into the list query", () => {
		expect(source).toContain('aria-label="按所属部门过滤"');
		expect(source).toContain('aria-label="按人员密级过滤"');
		expect(source).toContain('aria-label="按角色过滤"');
		expect(source).toContain('aria-label="按姓名过滤"');
		expect(source).toContain('aria-label="按账号状态过滤"');
		expect(source).toContain('aria-label="按院级状态过滤"');
		expect(source).toMatch(/fullName:\s*fullName\.trim\(\)\s*\?\s*fullName\.trim\(\)\s*:\s*undefined/);
		expect(source).toMatch(/deptCode:\s*department !== "all"\s*\?\s*department\s*:\s*undefined/);
		expect(source).toMatch(/personSecurityLevel:\s*personSecurityLevel !== "all"\s*\?\s*personSecurityLevel\s*:\s*undefined/);
		expect(source).toMatch(/role:\s*roleFilter !== "all"\s*\?\s*roleFilter\s*:\s*undefined/);
		expect(source).toMatch(/enabled:\s*toAccountEnabledParam\(accountStatus\)/);
		expect(source).toMatch(/status:\s*toMdmStatusParam\(mdmStatus\)/);
		expect(source).toMatch(/usersQueryKey = \[[\s\S]*fullName[\s\S]*department[\s\S]*personSecurityLevel[\s\S]*roleFilter[\s\S]*accountStatus[\s\S]*mdmStatus[\s\S]*\]/);
	});

	it("returns to the first page whenever a status or attribute filter changes", () => {
		for (const setter of ["setDepartment", "setPersonSecurityLevel", "setRoleFilter", "setAccountStatus", "setMdmStatus"]) {
			const pattern = new RegExp(`${setter}\\(value\\);\\s*setPagination\\(\\(prev\\) => \\(\\{ \\.\\.\\.prev, current: 1 \\}\\)\\)`);
			expect(source).toMatch(pattern);
		}
	});
});
