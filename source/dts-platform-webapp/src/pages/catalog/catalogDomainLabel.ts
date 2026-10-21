type CatalogDomainReference = {
	domainId?: string | null;
	domainName?: string | null;
	domain?: string | null;
};

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Resolve an asset's business domain without displaying an opaque identity as its name. */
export function catalogDomainLabel(reference: CatalogDomainReference, labels: Record<string, string>): string {
	const id = String(reference.domainId ?? "").trim();
	const legacy = String(reference.domain ?? "").trim();
	const resolved = labels[id] || labels[legacy];
	if (typeof resolved === "string" && resolved.trim() && !uuid.test(resolved.trim())) return resolved.trim();
	const name = String(reference.domainName || legacy).trim();
	if (name && !uuid.test(name)) return name;
	return id || name ? "待确认数据域" : "";
}
