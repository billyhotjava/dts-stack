import { Tag } from "antd";

export const API_LABELS: Record<string, string> = {
	"mdm.depts": "部门主数据",
	"mdm.users": "人员主数据",
	"metadata.assets": "元数据资产列表",
	"metadata.columns": "元数据字段明细",
	"dict.codes": "数据字典码表列表",
	"dict.items": "数据字典码值明细",
};

/** Data API grants are {@code data.<code>}; their names come from the platform catalog (Sprint110 F6). */
export function apiLabel(code: string, catalog?: Record<string, string>): string {
	return catalog?.[code] ?? API_LABELS[code] ?? (code.startsWith("data.") ? code.slice("data.".length) : code);
}

/** Optional highest data level of an external application (Sprint110 F6 D1); empty = not restricted. */
export const DATA_LEVEL_OPTIONS = [
	{ value: "PUBLIC", label: "公开" },
	{ value: "INTERNAL", label: "内部" },
	{ value: "SECRET", label: "秘密" },
	{ value: "CONFIDENTIAL", label: "机密" },
];

const LEVEL_RANK: Record<string, number> = { PUBLIC: 0, INTERNAL: 1, SECRET: 2, CONFIDENTIAL: 3 };

export function levelLabel(level?: string | null): string {
	return DATA_LEVEL_OPTIONS.find((option) => option.value === level)?.label ?? "不限";
}

/** True when an API's level is above the application's highest level (an API without a level is never above). */
export function levelAbove(level?: string | null, max?: string | null): boolean {
	if (!level || !max || !(level in LEVEL_RANK) || !(max in LEVEL_RANK)) return false;
	return LEVEL_RANK[level] > LEVEL_RANK[max];
}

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
