import type { PlatformOrgNode } from '../../../api/analyticsApi';
import { sanitizeDisplayText } from '../../../utils/displayText';

export interface OrgDepartmentOption {
	code: string;
	name: string;
	label: string;
}

export const ALL_DEPTS_GRANT_TOKEN = '__ALL_DEPTS__';

export function isAllDeptsGrantToken(raw?: string | null): boolean {
	if (!raw) return false;
	const trimmed = String(raw).trim();
	return trimmed === '*' || trimmed.toUpperCase() === ALL_DEPTS_GRANT_TOKEN;
}

export function flattenPlatformOrgDepartments(nodes: PlatformOrgNode[] | undefined | null): OrgDepartmentOption[] {
	if (!Array.isArray(nodes) || nodes.length === 0) {
		return [];
	}
	const seen = new Set<string>();
	const result: OrgDepartmentOption[] = [];

	const visit = (list: PlatformOrgNode[]) => {
		for (const node of list) {
			if (!node) {
				continue;
			}
			const rawCode = String(node.deptCode || '').trim();
			const fallbackId = node.id != null && String(node.id).trim() ? String(node.id).trim() : '';
			const code = rawCode || fallbackId;
			const rawName = sanitizeDisplayText(node.name) || String(node.name || '').trim();
			if (!node.disabled && !node.isRoot && code && !seen.has(code)) {
				seen.add(code);
				const name = rawName || code;
				result.push({
					code,
					name,
					label: name === code ? code : `${name}（${code}）`,
				});
			}
			if (Array.isArray(node.children) && node.children.length > 0) {
				visit(node.children);
			}
		}
	};

	visit(nodes);
	return result;
}

export function resolveSelectableDepartmentOptions(
	orgDepts: OrgDepartmentOption[],
	grantScopeMode?: string | null,
	allowedDeptCodes?: string[] | null,
): Array<{ value: string; label: string }> {
	const rawAllowed = Array.isArray(allowedDeptCodes)
		? allowedDeptCodes.map((c) => String(c || '').trim()).filter(Boolean)
		: [];
	const unrestricted = grantScopeMode === 'ALL_DEPTS' || rawAllowed.includes('*');
	const allowedSet = !unrestricted && rawAllowed.length > 0 ? new Set(rawAllowed) : null;
	const filtered = allowedSet ? orgDepts.filter((item) => allowedSet.has(item.code)) : orgDepts;
	return filtered.map((item) => ({
		value: item.code,
		label: item.label,
	}));
}

export function buildDepartmentLabelMap(options: OrgDepartmentOption[]): Map<string, string> {
	const map = new Map<string, string>();
	for (const item of options) {
		map.set(item.code, item.name);
	}
	return map;
}
