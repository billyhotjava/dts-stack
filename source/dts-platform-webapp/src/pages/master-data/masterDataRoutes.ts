export const MASTER_DATA_BASE = "/governance/master-data";
export const MASTER_DATA_OBJECTS = `${MASTER_DATA_BASE}/objects`;

const withQuery = (path: string, query: Record<string, string | number | undefined>) => {
	const params = new URLSearchParams();
	for (const [name, value] of Object.entries(query)) {
		if (value !== undefined && value !== "") params.set(name, String(value));
	}
	const search = params.toString();
	return search ? `${path}?${search}` : path;
};

export const recordsPath = (query: { domain?: string; object?: string; record?: string; version?: number } = {}) =>
	withQuery(`${MASTER_DATA_BASE}/records`, query);

export const objectsPath = (domain?: string) => withQuery(MASTER_DATA_OBJECTS, { domain });

export const objectCreatePath = (domain?: string) => withQuery(`${MASTER_DATA_OBJECTS}/new`, { domain });

const objectBase = (domainId: string, objectCode: string) =>
	`${MASTER_DATA_OBJECTS}/${encodeURIComponent(domainId)}/${encodeURIComponent(objectCode)}`;

export const objectDetailPath = (domainId: string, objectCode: string, version?: number) =>
	withQuery(objectBase(domainId, objectCode), { version });

/** `version` edits that draft; `from` starts a new draft from that version; neither starts from the current version. */
export const objectEditPath = (domainId: string, objectCode: string, query: { version?: number; from?: number } = {}) =>
	withQuery(`${objectBase(domainId, objectCode)}/edit`, query);

export const approvalsPath = () => `${MASTER_DATA_BASE}/approvals`;

/** The dashboard resolves these pages by path pattern, so the object scope is read from the pathname. */
export function objectScopeFromPath(pathname: string) {
	const prefix = `${MASTER_DATA_OBJECTS}/`;
	if (!pathname.startsWith(prefix)) return undefined;
	const [domainId, objectCode] = pathname.slice(prefix.length).split("/");
	if (!domainId || !objectCode || domainId === "new") return undefined;
	return { domainId: decodeURIComponent(domainId), objectCode: decodeURIComponent(objectCode) };
}

export const positiveVersion = (value: string | null) => {
	const version = Number(value);
	return Number.isInteger(version) && version > 0 ? version : undefined;
};

/** Maps a link to the former single page (`?tab=`) onto the submenu that now hosts that tab. */
export function legacyMasterDataTarget(search: string) {
	const params = new URLSearchParams(search);
	const domain = params.get("domain") ?? undefined;
	const object = params.get("object") ?? undefined;
	switch (params.get("tab")) {
		case "objects":
			return domain && object ? objectDetailPath(domain, object) : objectsPath(domain);
		case "organizations":
			return `${MASTER_DATA_BASE}/directory`;
		case "people":
			return withQuery(`${MASTER_DATA_BASE}/directory`, { tab: "people", orgId: params.get("orgId") ?? undefined });
		case "domains":
			return `${MASTER_DATA_BASE}/sources`;
		case "erp":
			return `${MASTER_DATA_BASE}/sources?tab=erp`;
		default:
			return recordsPath({ domain, object });
	}
}
