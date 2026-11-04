import { getDomainTree, listDomains } from "@/api/platformApi";

/**
 * Lightweight catalog-domain service used by the leader workbench filter bar
 * (sprint-15/F3). Wraps the existing `platformApi.getDomainTree` call and
 * normalizes the raw response into `{ code, name }` pairs.
 *
 * Tree API response (raw) follows `{ key | id, name, children? }` — see
 * `useCatalogDomainOptions.ts` for the reference normalization.
 */

export interface CatalogDomain {
	id: string;
	code: string;
	name: string;
	parentCode?: string | null;
}

function pickKey(raw: unknown): string {
	if (!raw || typeof raw !== "object") return "";
	const obj = raw as Record<string, unknown>;
	const candidate = obj.code ?? obj.key ?? obj.id;
	if (candidate == null) return "";
	const s = String(candidate).trim();
	return s;
}

function pickId(raw: unknown): string {
	if (!raw || typeof raw !== "object") return "";
	const obj = raw as Record<string, unknown>;
	const candidate = obj.id ?? obj.key ?? obj.code;
	if (candidate == null) return "";
	const s = String(candidate).trim();
	return s;
}

function pickName(raw: unknown): string {
	if (!raw || typeof raw !== "object") return "";
	const obj = raw as Record<string, unknown>;
	const candidate = obj.name ?? obj.nameZh ?? obj.label;
	if (typeof candidate === "string") return candidate.trim();
	return "";
}

function isActiveDomain(node: Record<string, unknown>): boolean {
	return typeof node.lifecycleStatus === "string" && node.lifecycleStatus.trim().toUpperCase() === "ACTIVE";
}

function flattenTree(nodes: unknown, parentCode: string | null, out: CatalogDomain[], activeOnly: boolean): void {
	if (!Array.isArray(nodes)) return;
	for (const node of nodes) {
		const code = pickKey(node);
		const name = pickName(node);
		if (!code || !name) continue;
		if (!activeOnly || isActiveDomain(node as Record<string, unknown>))
			out.push({ id: pickId(node), code, name, parentCode });
		const children = (node as Record<string, unknown>).children;
		if (Array.isArray(children) && children.length) {
			flattenTree(children, code, out, activeOnly);
		}
	}
}

function extractListPayload(raw: unknown): unknown {
	if (Array.isArray(raw)) return raw;
	if (raw && typeof raw === "object") {
		const obj = raw as Record<string, unknown>;
		if (Array.isArray(obj.data)) return obj.data;
		const inner = obj.data;
		if (inner && typeof inner === "object" && Array.isArray((inner as Record<string, unknown>).content)) {
			return (inner as Record<string, unknown>).content;
		}
		if (Array.isArray(obj.content)) return obj.content;
	}
	return [];
}

async function fetchFromTree(activeOnly: boolean): Promise<CatalogDomain[]> {
	const raw = await getDomainTree();
	const payload = extractListPayload(raw);
	const out: CatalogDomain[] = [];
	flattenTree(payload, null, out, activeOnly);
	return out;
}

async function fetchFromList(activeOnly: boolean): Promise<CatalogDomain[]> {
	const raw = await listDomains(0, 500, "");
	const payload = extractListPayload(raw);
	const out: CatalogDomain[] = [];
	if (Array.isArray(payload)) {
		const parentCodes = new Map<string, string>();
		if (activeOnly) {
			for (const node of payload) {
				const id = pickId(node);
				const code = pickKey(node);
				if (id && code) parentCodes.set(id, code);
			}
		}
		for (const node of payload) {
			const code = pickKey(node);
			const name = pickName(node);
			if (!code || !name) continue;
			if (activeOnly && !isActiveDomain(node as Record<string, unknown>)) continue;
			const parentId = activeOnly ? pickId((node as Record<string, unknown>).parent) : "";
			const parentCode = parentId ? parentCodes.get(parentId) || null : null;
			if (parentId && !parentCode) {
				throw new Error("数据域目录不完整，无法确认所属分类，请刷新后重试");
			}
			out.push({ id: pickId(node), code, name, parentCode });
		}
	}
	return out;
}

async function list({ activeOnly = false }: { activeOnly?: boolean } = {}): Promise<CatalogDomain[]> {
	let tree: CatalogDomain[];
	try {
		tree = await fetchFromTree(activeOnly);
	} catch (treeError) {
		// Retain the existing historical read fallback and its original error.
		try {
			return await fetchFromList(activeOnly);
		} catch (fallbackError) {
			if (activeOnly) throw fallbackError;
			throw treeError;
		}
	}
	if (tree.length > 0) return tree;
	return fetchFromList(activeOnly);
}

const catalogDomainService = {
	list,
};

export default catalogDomainService;
