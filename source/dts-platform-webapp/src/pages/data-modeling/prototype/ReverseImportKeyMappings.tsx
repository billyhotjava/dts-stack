import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import { mergeImportFieldSecurity } from "./ReverseImportFieldSecurity";
import type { ImportCustomFields } from "./ReverseImportValueSources";
import { applyModelSecurityLevel } from "./ReverseModelingInspectionSteps";

/**
 * S106 F2-T01 (Q2 = A): package-local grouping keys are mapped to target objects by explicit operator choice,
 * once per key. Nothing is pre-selected by matching codes or names; only mappings confirmed in an earlier
 * import of the same dbt project into the same plan are offered again.
 */
export type ImportKeyType = "DOMAIN" | "BUSINESS_PROCESS" | "DATA_MART" | "SUBJECT_DOMAIN";
export type ImportKeyMappings = Partial<Record<ImportKeyType, Record<string, string>>>;
export type PackageGroupKey = { type: ImportKeyType; key: string; models: number };
/** Release classification per package domain key (S106 F2-T05): confirmed once per key, not per field. */
export type DomainSecurityLevels = Record<string, string>;

export const SECURITY_LEVEL_OPTIONS: Array<[string, string]> = [
	["PUBLIC", "公开"],
	["INTERNAL", "内部"],
	["SECRET", "秘密"],
	["CONFIDENTIAL", "机密"],
];

export const KEY_TYPE_LABELS: Record<ImportKeyType, string> = {
	DOMAIN: "数据域",
	BUSINESS_PROCESS: "业务过程",
	DATA_MART: "数据集市",
	SUBJECT_DOMAIN: "主题域",
};
const KEY_TYPES: ImportKeyType[] = ["DOMAIN", "BUSINESS_PROCESS", "DATA_MART", "SUBJECT_DOMAIN"];

type KeyedModel = DbtArchiveInspection["package"]["models"][number];

function modelKey(model: KeyedModel, type: ImportKeyType): string {
	const semantics = model.semantics;
	const value =
		type === "DOMAIN"
			? semantics?.domainCode
			: type === "BUSINESS_PROCESS"
				? semantics?.groupKeys?.businessProcessKey
				: type === "DATA_MART"
					? semantics?.groupKeys?.dataMartKey
					: semantics?.groupKeys?.subjectDomainKey;
	return value?.trim() || "";
}

export function packageGroupKeys(inspection: DbtArchiveInspection | null): PackageGroupKey[] {
	const counts = new Map<string, PackageGroupKey>();
	for (const model of inspection?.package.models || []) {
		for (const type of KEY_TYPES) {
			const key = modelKey(model, type);
			if (!key) continue;
			const id = `${type}\u0000${key}`;
			const current = counts.get(id);
			counts.set(id, { type, key, models: (current?.models || 0) + 1 });
		}
	}
	return [...counts.values()].sort((a, b) =>
		a.type === b.type ? a.key.localeCompare(b.key) : KEY_TYPES.indexOf(a.type) - KEY_TYPES.indexOf(b.type),
	);
}

/** Domain mappings sent with the preview: a confirmed key mapping wins over the whole-package default. */
export function effectiveDomainMappings(
	packageDomains: string[],
	batchDomainMappings: Record<string, string>,
	keyMappings: ImportKeyMappings,
): Record<string, string> {
	const result: Record<string, string> = { ...batchDomainMappings };
	for (const code of packageDomains) {
		const confirmed = keyMappings.DOMAIN?.[code];
		if (confirmed) result[code] = confirmed;
	}
	return result;
}

/**
 * Business context per model: item override > key mapping > whole-package default. Models the operator
 * customised individually keep their own values; others take the confirmed key mapping when there is one.
 */
export function applyKeyMappings(
	inspection: DbtArchiveInspection | null,
	effective: Record<string, ModelSpecImportSemanticOverride>,
	keyMappings: ImportKeyMappings,
	custom: string[],
	domainLevels: DomainSecurityLevels = {},
	customFields?: ImportCustomFields,
): Record<string, ModelSpecImportSemanticOverride> {
	const result = { ...effective };
	for (const model of inspection?.package.models || []) {
		const id = model.dbtUniqueId;
		const current = result[id];
		if (!current || (!customFields && custom.includes(id))) continue;
		const fields = customFields?.[id] || [];
		const type = current.modelType || model.semantics?.modelType;
		const process = keyMappings.BUSINESS_PROCESS?.[modelKey(model, "BUSINESS_PROCESS")];
		const mart = keyMappings.DATA_MART?.[modelKey(model, "DATA_MART")];
		const subject = keyMappings.SUBJECT_DOMAIN?.[modelKey(model, "SUBJECT_DOMAIN")];
		const keyed = {
			...current,
			businessProcessId:
				type === "FACT" && process && !fields.includes("businessProcessId") ? process : current.businessProcessId,
			dataMartId: type === "APPLICATION" && mart && !fields.includes("dataMartId") ? mart : current.dataMartId,
			subjectDomainId:
				type === "APPLICATION" && subject && !fields.includes("subjectDomainId") ? subject : current.subjectDomainId,
		};
		// The release gate takes the maximum of sealed upstream and explicit field levels, so a key level can
		// only raise a model's output classification; it never lowers what upstream evidence requires.
		const level = domainLevels[modelKey(model, "DOMAIN")];
		const classified =
			level && !fields.includes("standardBindings")
				? applyModelSecurityLevel(
						keyed,
						(model.columns || []).map((column) => column.name),
						level,
					)
				: keyed;
		result[id] = mergeImportFieldSecurity(classified, current, fields);
	}
	return result;
}

type KeyContext = Pick<ModelingImportContext, "domains" | "businessProcesses" | "dataMarts" | "subjectDomains">;

export function keyMappingOptions(type: ImportKeyType, context: KeyContext): Array<{ value: string; label: string }> {
	switch (type) {
		case "DOMAIN":
			return context.domains.map((d) => ({ value: d.domainId, label: d.name || d.code || d.domainId }));
		case "BUSINESS_PROCESS":
			return context.businessProcesses.map((p) => ({ value: p.id, label: `${p.name} · ${p.processId}` }));
		case "DATA_MART":
			return context.dataMarts.map((m) => ({ value: m.id, label: `${m.name} · ${m.code}` }));
		case "SUBJECT_DOMAIN":
			return context.subjectDomains.map((s) => ({ value: s.id, label: `${s.name} · ${s.code}` }));
	}
}

/** Drops remembered mappings whose target no longer exists in the current plan context. */
export function retainAvailableKeyMappings(saved: ImportKeyMappings, context: KeyContext): ImportKeyMappings {
	const result: ImportKeyMappings = {};
	for (const type of KEY_TYPES) {
		const available = new Set(keyMappingOptions(type, context).map((option) => option.value));
		const kept = Object.entries(saved[type] || {}).filter(([, target]) => available.has(target));
		if (kept.length) result[type] = Object.fromEntries(kept);
	}
	return result;
}

/** Key mappings other than domains travel in context.keyMappings; domains keep using domainMappings. */
export function previewKeyMappings(keyMappings: ImportKeyMappings): Record<string, Record<string, string>> {
	const { DOMAIN: _domain, ...others } = keyMappings;
	return Object.fromEntries(Object.entries(others).filter(([, values]) => values && Object.keys(values).length));
}

export function ReverseImportKeyMappings({
	keys,
	context,
	mappings,
	onChange,
	domainLevels = {},
	onDomainLevelChange,
}: {
	keys: PackageGroupKey[];
	context: KeyContext;
	mappings: ImportKeyMappings;
	onChange: (type: ImportKeyType, key: string, target: string) => void;
	domainLevels?: DomainSecurityLevels;
	onDomainLevelChange?: (key: string, level: string) => void;
}) {
	if (!keys.length) return null;
	const unmapped = keys.filter((item) => !mappings[item.type]?.[item.key]).length;
	return (
		<section className="dmx-import-batch-settings" aria-label="包内分组键映射">
			<h4>包内分组键映射</h4>
			<p>
				包内分组键只在本包内有效。请逐个确认对应的目标对象；同名对象不会被自动选中。已确认的映射优先于整包统一设置，
				单个模型的自定义设置优先于映射。{unmapped ? `尚有 ${unmapped} 个键未确认。` : "全部键已确认。"}
			</p>
			<div className="dmx-mapping-grid">
				{keys.map((item) => (
					<label key={`${item.type}:${item.key}`}>
						<span>
							{KEY_TYPE_LABELS[item.type]} {item.key}（{item.models} 个模型）
						</span>
						<select
							aria-label={`${KEY_TYPE_LABELS[item.type]}键 ${item.key}`}
							value={mappings[item.type]?.[item.key] || ""}
							onChange={(event) => onChange(item.type, item.key, event.target.value)}
						>
							<option value="">请选择{KEY_TYPE_LABELS[item.type]}</option>
							{keyMappingOptions(item.type, context).map((option) => (
								<option key={option.value} value={option.value}>
									{option.label}
								</option>
							))}
						</select>
						{item.type === "DOMAIN" && onDomainLevelChange ? (
							<select
								aria-label={`数据域键 ${item.key} 发布密级`}
								value={domainLevels[item.key] || ""}
								onChange={(event) => onDomainLevelChange(item.key, event.target.value)}
							>
								<option value="">沿用整包发布密级</option>
								{SECURITY_LEVEL_OPTIONS.map(([value, label]) => (
									<option key={value} value={value}>
										{label}
									</option>
								))}
							</select>
						) : null}
					</label>
				))}
			</div>
		</section>
	);
}
