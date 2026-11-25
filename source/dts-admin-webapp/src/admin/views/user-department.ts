import type { OrganizationNode } from "@/admin/types";

export type UserOrganizationNode = OrganizationNode & {
	deptCode?: string | null;
	children?: UserOrganizationNode[];
};

type OrgTreeOption = {
	value: string;
	title: string;
	key: string;
	selectable: boolean;
	children?: OrgTreeOption[];
};

const ASSIGNABLE_ORGANIZATION_STATUSES = new Set(["1", "ACTIVE", "ENABLED", "TRUE"]);

/** 与审批执行时的校验一致：根组织和非启用状态的组织不能作为人员所属部门。 */
export function isAssignableOrganization(node: Pick<UserOrganizationNode, "isRoot" | "status">): boolean {
	if (node.isRoot) return false;
	const status = node.status?.trim();
	return !status || ASSIGNABLE_ORGANIZATION_STATUSES.has(status.toUpperCase());
}

export function normalizeUserGroupPath(path: string): string {
	const normalized = path.trim().replace(/^\/+|\/+$/g, "");
	return normalized ? `/${normalized}` : "";
}

export function buildOrgOptions(
	nodes: UserOrganizationNode[],
	ancestors: string[],
	index: Record<string, UserOrganizationNode>,
): OrgTreeOption[] {
	return nodes.map((node) => {
		const segment = node.name ?? "";
		const nextPath = segment ? [...ancestors, segment] : ancestors;
		const groupPath = normalizeUserGroupPath(node.groupPath ?? `/${nextPath.join("/")}`);
		index[groupPath] = node;
		return {
			value: groupPath,
			title: segment || groupPath,
			key: groupPath,
			selectable: Boolean(groupPath) && isAssignableOrganization(node),
			children: node.children?.length ? buildOrgOptions(node.children, nextPath, index) : undefined,
		};
	});
}

export function findUserDepartment(deptCode: string, organizations: Readonly<Record<string, UserOrganizationNode>>) {
	const code = deptCode.trim().toLowerCase();
	if (!code) return undefined;
	const entries = Object.entries(organizations);
	return (
		entries.find(([, node]) => node.deptCode?.trim().toLowerCase() === code) ??
		entries.find(([, node]) => String(node.id) === code)
	);
}

export function resolveUserOrganizationPath(
	deptCode: string | undefined,
	groups: readonly string[] | null | undefined,
	organizations: Readonly<Record<string, UserOrganizationNode>>,
): string | undefined {
	if (deptCode?.trim()) return findUserDepartment(deptCode, organizations)?.[0];
	return groups?.map(normalizeUserGroupPath).find((path) => Boolean(organizations[path]));
}

export function needsUserOrganizationUpdate(
	organization: Pick<UserOrganizationNode, "isRoot" | "status">,
	path: string,
	originalPath: string | undefined,
	groups: readonly string[] | null | undefined,
	departmentGroupExpected?: boolean | null,
): boolean {
	return (
		path !== originalPath ||
		(isAssignableOrganization(organization) &&
			departmentGroupExpected !== false &&
			groups?.some((group) => normalizeUserGroupPath(group) === path) === false)
	);
}
