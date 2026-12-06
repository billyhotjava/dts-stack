import type { PlatformOrgNode } from '../../../../api/analyticsApi';

export type OrgShortNameMap = ReadonlyMap<string, string>;

export const EMPTY_ORG_SHORT_NAME_MAP: OrgShortNameMap = new Map();

const CACHE_TTL_MS = 5 * 60 * 1000;

let cachedMap: OrgShortNameMap = EMPTY_ORG_SHORT_NAME_MAP;
let cacheExpiresAt = 0;
let inFlightPromise: Promise<OrgShortNameMap> | null = null;

/**
 * Flatten an organization tree into a exact-match Map<fullName, shortName>.
 * Active departments take priority over disabled ones when names collide.
 */
export function buildOrgShortNameMap(nodes: PlatformOrgNode[] | null | undefined): OrgShortNameMap {
	if (!Array.isArray(nodes) || nodes.length === 0) {
		return EMPTY_ORG_SHORT_NAME_MAP;
	}
	const active = new Map<string, string>();
	const disabled = new Map<string, string>();

	const visit = (list: PlatformOrgNode[] | undefined) => {
		if (!Array.isArray(list)) return;
		for (const node of list) {
			if (!node || typeof node !== 'object') continue;
			const fullName = typeof node.name === 'string' ? node.name.trim() : '';
			const shortName = typeof node.shortName === 'string' ? node.shortName.trim() : '';
			if (fullName && shortName && shortName !== fullName) {
				if (node.disabled) {
					if (!disabled.has(fullName)) {
						disabled.set(fullName, shortName);
					}
				} else if (!active.has(fullName)) {
					active.set(fullName, shortName);
				}
			}
			if (Array.isArray(node.children) && node.children.length > 0) {
				visit(node.children);
			}
		}
	};

	visit(nodes);
	if (active.size === 0 && disabled.size === 0) {
		return EMPTY_ORG_SHORT_NAME_MAP;
	}
	const merged = new Map<string, string>(disabled);
	for (const [k, v] of active.entries()) {
		merged.set(k, v);
	}
	return merged;
}

/**
 * Map a department full name to its configured short name; pass through unchanged when unmatched.
 */
export function formatOrgShortName(raw: unknown, map?: OrgShortNameMap | null): string {
	const text = String(raw ?? '');
	if (!map || map.size === 0) {
		return text;
	}
	const trimmed = text.trim();
	if (!trimmed) {
		return text;
	}
	return map.get(trimmed) ?? text;
}

/**
 * Return true if at least one candidate value hits the short-name dictionary.
 */
export function hasMatchingOrgShortName(values: Iterable<unknown>, map?: OrgShortNameMap | null): boolean {
	if (!map || map.size === 0) {
		return false;
	}
	for (const raw of values) {
		const trimmed = String(raw ?? '').trim();
		if (trimmed && map.has(trimmed)) {
			return true;
		}
	}
	return false;
}

export function getCachedOrgShortNameMap(): OrgShortNameMap {
	return Date.now() < cacheExpiresAt ? cachedMap : EMPTY_ORG_SHORT_NAME_MAP;
}

export function resetOrgShortNameCache(): void {
	cachedMap = EMPTY_ORG_SHORT_NAME_MAP;
	cacheExpiresAt = 0;
	inFlightPromise = null;
}

export async function loadOrgShortNameMap(
	loader?: () => Promise<PlatformOrgNode[]>,
): Promise<OrgShortNameMap> {
	if (!loader && Date.now() < cacheExpiresAt) {
		return cachedMap;
	}
	if (!loader && inFlightPromise) {
		return inFlightPromise;
	}

	const fetcher = loader
		?? (async () => {
			const mod = await import('../../../../api/analyticsApi');
			if (typeof mod?.analyticsApi?.listPlatformOrgs !== 'function') {
				return [];
			}
			return mod.analyticsApi.listPlatformOrgs({ availableOnly: false });
		});

	const task = Promise.resolve()
		.then(() => fetcher())
		.then((tree) => {
			const next = buildOrgShortNameMap(tree);
			if (!loader) {
				cachedMap = next;
				cacheExpiresAt = Date.now() + CACHE_TTL_MS;
			}
			return next;
		})
		.catch(() => EMPTY_ORG_SHORT_NAME_MAP)
		.finally(() => {
			if (!loader) {
				inFlightPromise = null;
			}
		});

	if (!loader) {
		inFlightPromise = task;
	}
	return task;
}
