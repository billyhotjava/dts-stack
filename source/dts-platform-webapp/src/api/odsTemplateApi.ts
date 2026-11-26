import api from "./apiClient";

export type OdsTemplateColumn = {
	name: string;
	label?: string | null;
	dataType: string;
	length?: number | null;
	precision?: number | null;
	scale?: number | null;
	nullable?: boolean;
	primaryKey?: boolean;
	identity?: boolean;
	defaultValue?: string | null;
	description?: string | null;
};

export type OdsTemplate = {
	id: string;
	code: string;
	packageKey?: string | null;
	schemaName?: string | null;
	tableName: string;
	displayName?: string | null;
	description?: string | null;
	domainId?: string | null;
	revision: number;
	columns: OdsTemplateColumn[];
	updatedAt?: string | null;
};

export type OdsTemplateRef = {
	templateId: string;
	templateCode: string;
	tableName: string;
	revision: number;
};

export const odsTemplateQualifiedTableName = (
	template: Pick<OdsTemplate, "schemaName" | "tableName">,
): string => {
	const table = String(template.tableName || "").trim();
	const schema = String(template.schemaName || "").trim();
	if (!table) return "";
	if (table.includes(".")) return table;
	return schema ? `${schema}.${table}` : table;
};

export const toOdsTemplateRef = (template: Pick<OdsTemplate, "id" | "code" | "schemaName" | "tableName" | "revision">): OdsTemplateRef => ({
	templateId: template.id,
	templateCode: template.code,
	tableName: odsTemplateQualifiedTableName(template) || template.tableName,
	revision: Number(template.revision) || 1,
});

const unwrapPayload = <T>(payload: unknown): T => {
	if (payload && typeof payload === "object" && "data" in (payload as Record<string, unknown>)) {
		return (payload as { data: T }).data;
	}
	return payload as T;
};

const normalizeColumn = (raw: unknown): OdsTemplateColumn | null => {
	if (!raw || typeof raw !== "object") return null;
	const row = raw as Record<string, unknown>;
	const name = typeof row.name === "string" ? row.name.trim() : "";
	if (!name) return null;
	return {
		name,
		label: typeof row.label === "string" ? row.label : null,
		dataType: typeof row.dataType === "string" && row.dataType.trim() ? row.dataType.trim() : "text",
		length: typeof row.length === "number" && Number.isFinite(row.length) ? row.length : null,
		precision: typeof row.precision === "number" && Number.isFinite(row.precision) ? row.precision : null,
		scale: typeof row.scale === "number" && Number.isFinite(row.scale) ? row.scale : null,
		nullable: typeof row.nullable === "boolean" ? row.nullable : true,
		primaryKey: row.primaryKey === true,
		identity: row.identity === true,
		defaultValue: typeof row.defaultValue === "string" ? row.defaultValue : null,
		description: typeof row.description === "string" ? row.description : null,
	};
};

const normalizeTemplate = (raw: unknown): OdsTemplate | null => {
	if (!raw || typeof raw !== "object") return null;
	const row = raw as Record<string, unknown>;
	const id = typeof row.id === "string" ? row.id.trim() : row.id != null ? String(row.id) : "";
	const code = typeof row.code === "string" ? row.code.trim() : "";
	const tableName = typeof row.tableName === "string" ? row.tableName.trim() : "";
	if (!id || !tableName) return null;
	const columns = Array.isArray(row.columns)
		? row.columns.map(normalizeColumn).filter((col): col is OdsTemplateColumn => col !== null)
		: [];
	return {
		id,
		code: code || tableName,
		packageKey: typeof row.packageKey === "string" ? row.packageKey : null,
		schemaName: typeof row.schemaName === "string" ? row.schemaName : null,
		tableName,
		displayName: typeof row.displayName === "string" ? row.displayName : null,
		description: typeof row.description === "string" ? row.description : null,
		domainId: typeof row.domainId === "string" ? row.domainId : null,
		revision: Number(row.revision) || 1,
		columns,
		updatedAt: typeof row.updatedAt === "string" ? row.updatedAt : null,
	};
};

export async function listOdsTemplates(params?: {
	keyword?: string;
	domainId?: string;
}): Promise<OdsTemplate[]> {
	const query: Record<string, string> = {};
	if (params?.keyword?.trim()) query.keyword = params.keyword.trim();
	if (params?.domainId?.trim()) query.domainId = params.domainId.trim();
	const payload = await api.get<unknown>({
		url: "/modeling/ods-templates",
		params: Object.keys(query).length ? query : undefined,
		_skipErrorToast: true,
	} as any);
	const unwrapped = unwrapPayload<unknown>(payload);
	const rows = Array.isArray(unwrapped)
		? unwrapped
		: unwrapped && typeof unwrapped === "object" && Array.isArray((unwrapped as Record<string, unknown>).items)
			? ((unwrapped as Record<string, unknown>).items as unknown[])
			: unwrapped && typeof unwrapped === "object" && Array.isArray((unwrapped as Record<string, unknown>).content)
				? ((unwrapped as Record<string, unknown>).content as unknown[])
				: [];
	return rows.map(normalizeTemplate).filter((item): item is OdsTemplate => item !== null);
}

export async function getOdsTemplate(id: string): Promise<OdsTemplate> {
	const payload = await api.get<unknown>({
		url: `/modeling/ods-templates/${encodeURIComponent(id)}`,
		_skipErrorToast: true,
	} as any);
	const normalized = normalizeTemplate(unwrapPayload<unknown>(payload));
	if (!normalized) throw new Error("ODS 模板数据无效");
	return normalized;
}

export async function getOdsTemplateRevision(ref: OdsTemplateRef): Promise<OdsTemplate | null> {
	const payload = await api.get<unknown>({
		url: `/modeling/ods-templates/${encodeURIComponent(ref.templateId)}/revisions`,
		_skipErrorToast: true,
	} as any);
	const rows = unwrapPayload<unknown>(payload);
	if (!Array.isArray(rows)) throw new Error("ODS 模板版本数据无效");
	const snapshot = rows.find((row: unknown): row is Record<string, unknown> => {
		if (!row || typeof row !== "object") return false;
		const candidate = row as Record<string, unknown>;
		return candidate.templateId === ref.templateId && candidate.revision === ref.revision;
	});
	if (!snapshot) return null;
	const normalized = normalizeTemplate({ ...snapshot, id: ref.templateId, code: ref.templateCode });
	if (!normalized) throw new Error("ODS 模板版本数据无效");
	return normalized;
}
