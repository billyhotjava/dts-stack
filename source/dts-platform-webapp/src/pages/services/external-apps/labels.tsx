import { Tag } from "antd";

export const API_LABELS: Record<string, string> = {
	"mdm.depts": "部门主数据",
	"mdm.users": "人员主数据",
};

export function statusTag(status?: string) {
	return status === "ACTIVE" ? <Tag color="green">启用</Tag> : <Tag>停用</Tag>;
}

/**
 * Sprint110: the 外部应用 tab is for institute-level administrators, the same set as platform
 * INSTITUTE_PRIVILEGED_ROLES and dataservice ManagementAuthFilter, not only the built-in opadmin account.
 */
const INSTITUTE_ADMIN_ROLES = new Set(["ADMIN", "OP_ADMIN", "OPADMIN", "INST_DATA_OWNER", "INST_LEADER"]);

export function hasInstituteAdminRole(roles: unknown[]): boolean {
	return (roles || []).some((role) => {
		const value = String(role || "")
			.trim()
			.toUpperCase()
			.replace(/^ROLE_/, "");
		return INSTITUTE_ADMIN_ROLES.has(value);
	});
}
