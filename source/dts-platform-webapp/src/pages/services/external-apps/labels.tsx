import { Tag } from "antd";

export const API_LABELS: Record<string, string> = {
	"mdm.depts": "部门主数据",
	"mdm.users": "人员主数据",
};

export function statusTag(status?: string) {
	return status === "ACTIVE" ? <Tag color="green">启用</Tag> : <Tag>停用</Tag>;
}

/** Sprint110: the 外部应用 tab is for OP_ADMIN only (same role as platform service tokens). */
export function hasOpAdminRole(roles: unknown[]): boolean {
	return (roles || []).some((role) => {
		const value = String(role || "")
			.trim()
			.toUpperCase();
		return value === "ROLE_OP_ADMIN" || value === "OPADMIN" || value === "OP_ADMIN";
	});
}
