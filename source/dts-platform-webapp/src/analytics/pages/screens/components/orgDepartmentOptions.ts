import type { PlatformOrgNode } from '../../../api/analyticsApi';
import { sanitizeDisplayText } from '../../../utils/displayText';

export interface OrgDepartmentOption {
	code: string;
	name: string;
	label: string;
}

export function flattenPlatformOrgDepartments(nodes: PlatformOrgNode[] | undefined | null): OrgDepartmentOption[] {
	if (!Array.isArray(nodes) || nodes.length === 0) {
		return [];
	}
	const seen = new Set<string>();
	const result: OrgDepartmentOption[] = [];

	const visit = (list: PlatformOrgNode[]) => {
		for (const node of list) {
			if (!node || node.disabled) {
				continue;
			}
			const code = String(node.deptCode || '').trim();
			const rawName = sanitizeDisplayText(node.name) || String(node.name || '').trim();
			if (!node.isRoot && code && !seen.has(code)) {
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

export function buildDepartmentLabelMap(options: OrgDepartmentOption[]): Map<string, string> {
	const map = new Map<string, string>();
	for (const item of options) {
		map.set(item.code, item.name);
	}
	return map;
}
