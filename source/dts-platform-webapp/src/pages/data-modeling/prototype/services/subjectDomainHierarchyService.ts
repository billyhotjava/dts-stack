import api from "@/api/apiClient";
import type {
	CreateSubjectDomainCommand,
	SubjectDomainStatus,
	SubjectDomainView,
	UpdateSubjectDomainCommand,
} from "@/features/modeling/contracts/subjectDomainContract";

export type SubjectDomainNodeType = "SUBJECT_DOMAIN" | "BUSINESS_OBJECT" | "ANALYSIS_SUBJECT";

export const SUBJECT_DOMAIN_NODE_TYPE_OPTIONS: ReadonlyArray<{
	value: SubjectDomainNodeType;
	label: string;
}> = [
	{ value: "SUBJECT_DOMAIN", label: "主题域" },
	{ value: "BUSINESS_OBJECT", label: "业务对象" },
	{ value: "ANALYSIS_SUBJECT", label: "分析主题" },
];

export const SUBJECT_DOMAIN_NODE_TYPE_LABEL: Record<SubjectDomainNodeType, string> = {
	SUBJECT_DOMAIN: "主题域",
	BUSINESS_OBJECT: "业务对象",
	ANALYSIS_SUBJECT: "分析主题",
};

export type HierarchicalSubjectDomainView = SubjectDomainView & {
	parentId?: string | null;
	nodeType?: SubjectDomainNodeType | null;
};

export type SubjectDomainTreeNode = HierarchicalSubjectDomainView & {
	depth: number;
	children: SubjectDomainTreeNode[];
};

export type OrderedSubjectDomainItem<T extends HierarchicalSubjectDomainView = HierarchicalSubjectDomainView> = {
	item: T;
	depth: number;
	parentName: string | null;
	nodeType: SubjectDomainNodeType;
};

export type CreateHierarchicalSubjectDomainCommand = CreateSubjectDomainCommand & {
	parentId?: string | null;
	nodeType?: SubjectDomainNodeType;
};

export type UpdateHierarchicalSubjectDomainCommand = UpdateSubjectDomainCommand & {
	parentId?: string | null;
	nodeType?: SubjectDomainNodeType;
};

const SUBJECT_DOMAIN_RESOURCE = "/modeling/subject-domains";

export function normalizeSubjectDomainNodeType(value: unknown): SubjectDomainNodeType {
	const key = String(value ?? "")
		.trim()
		.toUpperCase();
	if (key === "SUBJECT_DOMAIN" || key === "BUSINESS_OBJECT" || key === "ANALYSIS_SUBJECT") {
		return key;
	}
	return "ANALYSIS_SUBJECT";
}

export function subjectDomainNodeTypeLabel(value: unknown): string {
	return SUBJECT_DOMAIN_NODE_TYPE_LABEL[normalizeSubjectDomainNodeType(value)];
}

export async function listSubjectDomainTree(params?: {
	martId?: string;
	status?: SubjectDomainStatus;
}): Promise<SubjectDomainTreeNode[]> {
	if (!api || typeof api.get !== "function") return [];
	const result = await api.get<SubjectDomainTreeNode[]>({
		url: `${SUBJECT_DOMAIN_RESOURCE}/tree`,
		params,
		_skipErrorToast: true,
	} as any);
	return Array.isArray(result) ? result : [];
}

export function flattenSubjectDomainTree(nodes: SubjectDomainTreeNode[]): HierarchicalSubjectDomainView[] {
	if (!Array.isArray(nodes) || nodes.length === 0) return [];
	const flattened: HierarchicalSubjectDomainView[] = [];
	const visited = new Set<string>();
	const visit = (node: SubjectDomainTreeNode) => {
		if (!node || typeof node.id !== "string" || visited.has(node.id)) return;
		visited.add(node.id);
		flattened.push({
			id: node.id,
			code: node.code,
			name: node.name,
			purpose: node.purpose,
			martId: node.martId,
			parentId: node.parentId ?? null,
			nodeType: node.nodeType ?? null,
			status: node.status,
			revision: node.revision,
			checksum: node.checksum,
			createdAt: node.createdAt,
			updatedAt: node.updatedAt,
		});
		if (Array.isArray(node.children)) {
			for (const child of node.children) {
				visit(child);
			}
		}
	};
	for (const node of nodes) {
		visit(node);
	}
	return flattened;
}

export async function listSubjectDomainParentCandidates(martId: string): Promise<HierarchicalSubjectDomainView[]> {
	if (!martId) return [];
	const tree = await listSubjectDomainTree({ martId });
	return flattenSubjectDomainTree(tree);
}

/**
 * Filters valid parent candidates inside the same mart, excluding retired entries,
 * the editing node itself, and all of its descendants to prevent cycles.
 */
export function filterValidParentCandidates<T extends HierarchicalSubjectDomainView>(
	items: T[],
	martId: string,
	editingId?: string | null,
): T[] {
	if (!martId) return [];
	const sameMart = items.filter((item) => item.martId === martId && item.status !== "RETIRED");
	if (!editingId) return sameMart;
	const excluded = new Set<string>([editingId]);
	let added = true;
	while (added) {
		added = false;
		for (const item of sameMart) {
			if (item.parentId && excluded.has(item.parentId) && !excluded.has(item.id)) {
				excluded.add(item.id);
				added = true;
			}
		}
	}
	return sameMart.filter((item) => !excluded.has(item.id));
}

/**
 * Orders a flat subject-domain list into depth-first hierarchy order with computed depth and parent name.
 * Handles missing parents (promoted to depth 0) and defensive cycles safely without dropping items.
 */
export function orderSubjectDomainsHierarchically<T extends HierarchicalSubjectDomainView>(
	items: T[],
): OrderedSubjectDomainItem<T>[] {
	if (!items.length) return [];
	const byId = new Map<string, T>(items.map((item) => [item.id, item]));
	const childrenByParent = new Map<string, T[]>();
	const roots: T[] = [];

	for (const item of items) {
		const parentId = item.parentId ?? null;
		if (parentId && parentId !== item.id && byId.has(parentId)) {
			const siblings = childrenByParent.get(parentId);
			if (siblings) siblings.push(item);
			else childrenByParent.set(parentId, [item]);
		} else {
			roots.push(item);
		}
	}

	const emitted = new Set<string>();
	const ordered: OrderedSubjectDomainItem<T>[] = [];

	const visit = (node: T, depth: number) => {
		if (emitted.has(node.id)) return;
		emitted.add(node.id);
		const parent = node.parentId ? byId.get(node.parentId) : undefined;
		ordered.push({
			item: node,
			depth,
			parentName: parent ? parent.name : null,
			nodeType: normalizeSubjectDomainNodeType(node.nodeType),
		});
		const children = childrenByParent.get(node.id) ?? [];
		for (const child of children) {
			visit(child, depth + 1);
		}
	};

	for (const root of roots) {
		visit(root, 0);
	}
	for (const item of items) {
		if (!emitted.has(item.id)) {
			visit(item, 0);
		}
	}
	return ordered;
}

export function toCreateSubjectDomainPayload(
	input: CreateHierarchicalSubjectDomainCommand,
): CreateSubjectDomainCommand {
	const payload: CreateHierarchicalSubjectDomainCommand = {
		code: input.code,
		name: input.name,
		purpose: input.purpose,
		martId: input.martId,
		idempotencyKey: input.idempotencyKey,
		parentId: input.parentId || null,
		nodeType: normalizeSubjectDomainNodeType(input.nodeType),
	};
	return payload as CreateSubjectDomainCommand;
}

export function toUpdateSubjectDomainPayload(
	editing: HierarchicalSubjectDomainView,
	input: UpdateHierarchicalSubjectDomainCommand,
): UpdateSubjectDomainCommand {
	const normalizedParentId = input.parentId || null;
	const normalizedNodeType = normalizeSubjectDomainNodeType(input.nodeType);
	const hadHierarchy = Boolean(editing.parentId) || Boolean(editing.nodeType);
	const hasHierarchy = Boolean(normalizedParentId) || normalizedNodeType !== "ANALYSIS_SUBJECT";
	if (!hadHierarchy && !hasHierarchy) {
		return {
			name: input.name,
			purpose: input.purpose,
			martId: input.martId,
		};
	}
	const payload: UpdateHierarchicalSubjectDomainCommand = {
		name: input.name,
		purpose: input.purpose,
		martId: input.martId,
		parentId: normalizedParentId,
		nodeType: normalizedNodeType,
	};
	return payload as UpdateSubjectDomainCommand;
}
