import api from "@/api/apiClient";

export type ModelReferenceCodeSnapshot = {
	codeTypeId: string;
	codeTypeCode: string;
	version: string;
	sourceSystem: string;
	checksum: string;
	values: { sourceCode: string; standardCode: string }[];
};
export type ModelReferenceCodeRule = {
	snapshot: ModelReferenceCodeSnapshot;
	unmatched: "FAIL" | "NULL";
	missing: "FAIL" | "NULL";
};
export type ReferenceCodeOption = {
	codeTypeId: string;
	codeTypeCode: string;
	codeTypeName: string;
	version: string | null;
	status: number | null;
};
export const listModelReferenceCodes = (keyword: string, page: number) =>
	api.get<{ content: ReferenceCodeOption[]; total: number; page: number }>({
		url: "/governance/reference-codes",
		params: { keyword, page, size: 10 },
		_skipErrorToast: true,
	} as Parameters<typeof api.get>[0]);
export const selectModelReferenceCodeSnapshot = (model: string, codeTypeId: string, sourceSystem: string) =>
	api.get<ModelReferenceCodeSnapshot>({
		url: `/modeling/model-specs/${encodeURIComponent(model)}/reference-code-snapshot`,
		params: { codeTypeId, sourceSystem },
		_skipErrorToast: true,
	} as Parameters<typeof api.get>[0]);

/** Drafts may be incomplete; the server rechecks the canonical hash and owner permissions before committing a new snapshot. */
export const readModelReferenceCodeRule = (value: string | undefined): ModelReferenceCodeRule | null => {
	if (!value || value.length > 262144) return null;
	let parsed: ModelReferenceCodeRule;
	try {
		parsed = JSON.parse(value) as ModelReferenceCodeRule;
	} catch {
		return null;
	}
	if (
		!parsed ||
		typeof parsed !== "object" ||
		!["FAIL", "NULL"].includes(parsed.unmatched) ||
		!["FAIL", "NULL"].includes(parsed.missing)
	)
		return null;
	const snapshot = parsed.snapshot;
	if (
		!snapshot ||
		typeof snapshot !== "object" ||
		typeof snapshot.codeTypeId !== "string" ||
		!snapshot.codeTypeId ||
		typeof snapshot.codeTypeCode !== "string" ||
		!snapshot.codeTypeCode ||
		typeof snapshot.sourceSystem !== "string" ||
		!snapshot.sourceSystem ||
		typeof snapshot.version !== "string" ||
		!snapshot.version ||
		typeof snapshot.checksum !== "string" ||
		!/^[a-f0-9]{64}$/.test(snapshot.checksum) ||
		!Array.isArray(snapshot.values) ||
		snapshot.values.length < 1 ||
		snapshot.values.length > 1000
	)
		return null;
	const seen = new Set<string>();
	for (const row of snapshot.values) {
		if (
			!row ||
			typeof row !== "object" ||
			typeof row.sourceCode !== "string" ||
			typeof row.standardCode !== "string" ||
			!/^[A-Za-z0-9_.:/+-]{1,64}$/.test(row.sourceCode) ||
			!/^[A-Za-z0-9_.:/+-]{1,64}$/.test(row.standardCode) ||
			seen.has(row.sourceCode)
		)
			return null;
		seen.add(row.sourceCode);
	}
	return parsed;
};
