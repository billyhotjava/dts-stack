import { useEffect, useMemo, useState } from "react";
import { subscribeCatalogDomainsChanged } from "@/api/catalogDomainEvents";
import { getDomainTree } from "@/api/platformApi";

export type CatalogDomainNode = {
	key: string;
	name: string;
	children?: CatalogDomainNode[];
};

export type CatalogDomainOption = {
	key: string;
	name: string;
	label: string;
	pathNames: string[];
};

let cachedTree: CatalogDomainNode[] | null = null;
let inFlight: Promise<CatalogDomainNode[]> | null = null;

function normalizeNodeKey(value: any): string {
	if (!value || typeof value !== "object") return "";
	if (value.key != null) return String(value.key);
	if (value.id != null) return String(value.id);
	return "";
}

function isDomainNode(value: any): value is { key?: unknown; id?: unknown; name: unknown; children?: unknown } {
	if (!value || typeof value !== "object") return false;
	const k = normalizeNodeKey(value);
	return !!k && typeof (value as any).name === "string";
}

function normalizeTree(raw: any): CatalogDomainNode[] {
	const list = Array.isArray(raw) ? raw : [];
	return list
		.filter(isDomainNode)
		.map((node) => ({
			key: normalizeNodeKey(node),
			name: String((node as any).name),
			children: (node as any).children ? normalizeTree((node as any).children) : undefined,
		}));
}

function flattenTree(nodes: CatalogDomainNode[], pathNames: string[] = [], out: CatalogDomainOption[] = []): CatalogDomainOption[] {
	nodes.forEach((node) => {
		const nextPath = [...pathNames, node.name];
		out.push({
			key: node.key,
			name: node.name,
			label: nextPath.join(" / "),
			pathNames: nextPath,
		});
		if (node.children?.length) {
			flattenTree(node.children, nextPath, out);
		}
	});
	return out;
}

/** Bumped on every invalidation so a request started before a domain change never re-populates the cache. */
let generation = 0;
const treeListeners = new Set<(tree: CatalogDomainNode[]) => void>();

function publishTree(tree: CatalogDomainNode[]) {
	for (const listener of Array.from(treeListeners)) listener(tree);
}

async function loadDomainTree(force = false): Promise<CatalogDomainNode[]> {
	if (cachedTree && !force) return cachedTree;
	if (!inFlight) {
		const requestGeneration = generation;
		const request = (async () => {
			const raw = await getDomainTree();
			const tree = normalizeTree(raw);
			if (requestGeneration === generation) {
				cachedTree = tree;
				publishTree(tree);
			}
			return tree;
		})().finally(() => {
			if (inFlight === request) inFlight = null;
		});
		inFlight = request;
	}
	return inFlight;
}

/**
 * Drop the session cache after data domains change. Mounted consumers reload immediately; later mounts fetch
 * the fresh tree. Domain writes through platformApi call this automatically via catalogDomainEvents.
 */
export function invalidateCatalogDomainOptions(): void {
	generation += 1;
	cachedTree = null;
	inFlight = null;
	if (treeListeners.size > 0) void loadDomainTree(true).catch(() => undefined);
}

subscribeCatalogDomainsChanged(invalidateCatalogDomainOptions);

export function useCatalogDomainOptions() {
	const [tree, setTree] = useState<CatalogDomainNode[]>(cachedTree ?? []);
	const [loading, setLoading] = useState(!cachedTree);
	const [error, setError] = useState<any>(null);

	useEffect(() => {
		let alive = true;
		const listener = (next: CatalogDomainNode[]) => {
			if (!alive) return;
			setTree(next);
			setError(null);
			setLoading(false);
		};
		treeListeners.add(listener);
		// Stale-while-revalidate: show the session cache at once, but always confirm it against the server so a
		// domain created elsewhere (another tab, another user) appears on the next visit without a full reload.
		if (!cachedTree) setLoading(true);
		void loadDomainTree(true)
			.then((t) => {
				if (!alive) return;
				// A request superseded by an invalidation resolves with the old tree; prefer the fresh cache.
				setTree(cachedTree ?? t);
				setError(null);
			})
			.catch((e) => {
				if (!alive) return;
				setError(e);
			})
			.finally(() => {
				if (!alive) return;
				setLoading(false);
			});
		return () => {
			alive = false;
			treeListeners.delete(listener);
		};
	}, []);

	const options = useMemo(() => flattenTree(tree), [tree]);

	const nameByKey = useMemo(() => {
		const map: Record<string, string> = {};
		options.forEach((opt) => {
			map[opt.key] = opt.name;
		});
		return map;
	}, [options]);

	const labelByKey = useMemo(() => {
		const map: Record<string, string> = {};
		options.forEach((opt) => {
			map[opt.key] = opt.label;
		});
		return map;
	}, [options]);

	const keyByName = useMemo(() => {
		const map: Record<string, string> = {};
		options.forEach((opt) => {
			if (!map[opt.name]) map[opt.name] = opt.key;
		});
		return map;
	}, [options]);

	return { tree, options, nameByKey, labelByKey, keyByName, loading, error };
}
