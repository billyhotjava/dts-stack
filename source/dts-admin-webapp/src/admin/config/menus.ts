import { type AdminRole, normalizeAdminRole } from "@/admin/types";

export interface AdminMenuItem {
	key: string;
	label: string;
	path: string;
	icon?: string;
	children?: AdminMenuItem[];
}

const sysadminMenus: AdminMenuItem[] = [
	{ key: "mine", label: "我的申请", path: "/admin/my-changes", icon: "local:ic-blank" },
	{
		key: "system",
		label: "系统管理",
		path: "/admin/system",
		icon: "solar:settings-bold-duotone",
		children: [
			{ key: "users", label: "用户管理", path: "/admin/users", icon: "local:ic-users" },
			{ key: "roles", label: "角色管理", path: "/admin/roles", icon: "local:ic-roles" },
			{ key: "portal-menus", label: "菜单管理", path: "/admin/portal-menus", icon: "local:ic-menu" },
			{ key: "orgs", label: "组织机构管理", path: "/admin/orgs", icon: "local:ic-orgs" },
			{ key: "data-lake", label: "数据湖配置", path: "/admin/data-lake", icon: "local:ic-management" },
			{ key: "compute-nodes", label: "计算节点管理", path: "/admin/compute-nodes", icon: "solar:server-square-bold-duotone" },
			{ key: "infra-settings", label: "集成设置", path: "/admin/infra-settings", icon: "solar:settings-bold-duotone" },
			{
				key: "model-governance-policy",
				label: "模型发布治理",
				path: "/admin/model-governance-policy",
				icon: "local:ic-setting",
			},
			{ key: "ops", label: "运维配置", path: "/admin/ops", icon: "solar:settings-bold-duotone" },
			{ key: "workflows", label: "工作流配置", path: "/admin/workflows", icon: "solar:shuffle-bold-duotone" },
		],
	},
];

const authadminMenus: AdminMenuItem[] = [
	{ key: "tasks", label: "任务审批", path: "/admin/approval", icon: "local:ic-approval" },
	{ key: "audit", label: "日志审计", path: "/admin/audit", icon: "local:ic-audit" },
];

const auditMenus: AdminMenuItem[] = [{ key: "audit", label: "日志记录", path: "/admin/audit", icon: "local:ic-audit" }];

export function getMenusByRole(role: AdminRole | string | null | undefined): AdminMenuItem[] {
	const normalized = normalizeAdminRole(role);
	switch (normalized) {
		case "SYSADMIN":
			return sysadminMenus;
		case "AUTHADMIN":
			return authadminMenus;
		case "AUDITADMIN":
			return auditMenus;
		default:
			return [];
	}
}
