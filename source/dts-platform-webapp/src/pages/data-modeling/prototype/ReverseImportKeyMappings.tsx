import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import type { ImportBatchDefaults } from "./ReverseImportBatchSettings";
import type { ImportClassificationFloors } from "./ReverseImportFieldLevelPlan";
import { mergeImportFieldSecurity } from "./ReverseImportFieldSecurity";
import { atLeastPackageFloor, raiseToImportFloor } from "./ReverseImportPackageMetadata";
import { ReverseImportSection } from "./ReverseImportSection";
import type { ImportCustomFields } from "./ReverseImportValueSources";
import { applyModelSecurityLevel } from "./ReverseModelingInspectionSteps";

/**
 * S106 F2-T01 (Q2 = A): package-local grouping keys are mapped to target objects by explicit operator choice,
 * once per key when it differs from the explicitly selected batch default. No targets are inferred by
 * matching names/codes; confirmed mappings from the same project and public layer may be offered again.
 */
export type ImportKeyType = "DOMAIN" | "BUSINESS_PROCESS" | "DATA_MART" | "SUBJECT_DOMAIN" | "DIMENSION_DEFINITION";
export type ImportKeyMappings = Partial<Record<ImportKeyType, Record<string, string>>>;
export type RememberedKeyToken = `${ImportKeyType}\u0000${string}`;

export function rememberedKeyToken(type: ImportKeyType, key: string): RememberedKeyToken {
	return `${type}\u0000${key}`;
}

type BatchKeyField = "domainId" | "businessProcessId" | "dataMartId" | "subjectDomainId";
const BATCH_KEY_FIELDS: Array<{ type: ImportKeyType; field: BatchKeyField }> = [
	{ type: "DOMAIN", field: "domainId" },
	{ type: "BUSINESS_PROCESS", field: "businessProcessId" },
	{ type: "DATA_MART", field: "dataMartId" },
	{ type: "SUBJECT_DOMAIN", field: "subjectDomainId" },
];
export type PackageGroupKey = {
	type: ImportKeyType;
	key: string;
	models: number;
	portableDefinitionId?: string;
	portableDefinitionName?: string;
};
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
	DIMENSION_DEFINITION: "维度定义",
	BUSINESS_PROCESS: "业务过程",
	DATA_MART: "数据集市",
	SUBJECT_DOMAIN: "主题域",
};
const KEY_TYPES: ImportKeyType[] = ["DOMAIN", "BUSINESS_PROCESS", "DATA_MART", "SUBJECT_DOMAIN"];

type KeyedModel = DbtArchiveInspection["package"]["models"][number];

function modelKey(model: KeyedModel, type: ImportKeyType): string {
	const semantics = model.semantics;
	const value =
		type === "DIMENSION_DEFINITION"
			? semantics?.modelType === "DIMENSION"
				? semantics.dimensionDefinitionCode
				: undefined
			: type === "DOMAIN"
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
			const portable =
				type === "DIMENSION_DEFINITION" && model.semantics?.dimensionDefinition && /^dim_[0-9a-f]{32}$/.test(key)
					? {
							portableDefinitionId: key.slice(4).replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, "$1-$2-$3-$4-$5"),
							portableDefinitionName: model.semantics.dimensionDefinition.name || key,
						}
					: {};
			counts.set(id, { ...current, ...portable, type, key, models: (current?.models || 0) + 1 });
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
	batchDefaultDomainId = "",
): Record<string, string> {
	const result: Record<string, string> = { ...batchDomainMappings };
	for (const code of packageDomains) {
		const target = keyMappings.DOMAIN?.[code] || result[code] || batchDefaultDomainId;
		if (target) result[code] = target;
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
	context?: ModelingImportContext,
	upstream: ImportClassificationFloors = {},
): Record<string, ModelSpecImportSemanticOverride> {
	const result = { ...effective };
	for (const model of inspection?.package.models || []) {
		const id = model.dbtUniqueId;
		const current = result[id];
		if (!current) continue;
		if (!customFields && custom.includes(id)) {
			result[id] = raiseToImportFloor(current, model, upstream);
			continue;
		}
		const fields = customFields?.[id] || [];
		const type = current.modelType || model.semantics?.modelType;
		const process = keyMappings.BUSINESS_PROCESS?.[modelKey(model, "BUSINESS_PROCESS")];
		const mart = keyMappings.DATA_MART?.[modelKey(model, "DATA_MART")];
		const subject = keyMappings.SUBJECT_DOMAIN?.[modelKey(model, "SUBJECT_DOMAIN")];
		const keyed = {
			...current,
			domainId: fields.includes("domainId")
				? current.domainId
				: keyMappings.DOMAIN?.[modelKey(model, "DOMAIN")] || current.domainId,
			dimensionDefinitionId: fields.includes("dimensionDefinitionId")
				? current.dimensionDefinitionId
				: type === "DIMENSION"
					? keyMappings.DIMENSION_DEFINITION?.[modelKey(model, "DIMENSION_DEFINITION")] || current.dimensionDefinitionId
					: undefined,

			businessProcessId:
				type === "FACT" && !fields.includes("businessProcessId") && modelKey(model, "BUSINESS_PROCESS")
					? process || current.businessProcessId
					: current.businessProcessId,
			dataMartId:
				type === "APPLICATION" && !fields.includes("dataMartId") && modelKey(model, "DATA_MART")
					? mart || current.dataMartId
					: current.dataMartId,
			subjectDomainId:
				type === "APPLICATION" && !fields.includes("subjectDomainId") && modelKey(model, "SUBJECT_DOMAIN")
					? subject || current.subjectDomainId
					: current.subjectDomainId,
		};
		// The release gate takes the maximum of sealed upstream and explicit field levels, so a key level can
		// only raise a model's output classification; it never lowers what upstream evidence requires.
		// Without a selected key level the package default stays (it already respects the package floor).
		const keyLevel = domainLevels[modelKey(model, "DOMAIN")];
		const classified =
			keyLevel && !fields.includes("standardBindings")
				? applyModelSecurityLevel(
						keyed,
						(model.columns || []).map((column) => column.name),
						atLeastPackageFloor(model, keyLevel),
					)
				: keyed;
		if (
			context &&
			classified.businessProcessId &&
			context.businessProcesses.find((item) => item.id === classified.businessProcessId)?.domainId !==
				classified.domainId
		) {
			classified.businessProcessId = undefined;
		}
		if (
			context &&
			classified.subjectDomainId &&
			context.subjectDomains.find((item) => item.id === classified.subjectDomainId)?.martId !== classified.dataMartId
		) {
			classified.subjectDomainId = undefined;
		}
		// Last stage of the pipeline: whatever the entry point, no level stays below the compliance floor.
		result[id] = raiseToImportFloor(mergeImportFieldSecurity(classified, current, fields), model, upstream);
	}
	return result;
}

type KeyContext = Pick<
	ModelingImportContext,
	"domains" | "businessProcesses" | "dataMarts" | "subjectDomains" | "dimensionDefinitions"
>;

export function keyMappingOptions(type: ImportKeyType, context: KeyContext): Array<{ value: string; label: string }> {
	switch (type) {
		case "DIMENSION_DEFINITION":
			return (context.dimensionDefinitions || []).map((item) => ({
				value: item.id,
				label:
					item.name +
					" · " +
					(context.domains.find((domain) => domain.domainId === item.domainId)?.name ||
						context.domains.find((domain) => domain.domainId === item.domainId)?.code ||
						"数据域待确认"),
			}));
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

/**
 * Splits historical per-key mappings returned by the server into whole-package defaults (when every
 * relevant model/key in the package shares a single target) vs genuine per-group differences, while
 * recording which remaining entries originated from history so a whole-package edit supersedes them.
 */
export function splitRememberedKeyMappings(
	saved: ImportKeyMappings,
	inspection: DbtArchiveInspection | null,
	context: KeyContext,
	currentDefaults: ImportBatchDefaults,
	currentKeyMappings: ImportKeyMappings = {},
): {
	defaults: ImportBatchDefaults;
	keyMappings: ImportKeyMappings;
	rememberedKeys: Set<RememberedKeyToken>;
} {
	const available = retainAvailableKeyMappings(saved || {}, context);
	const models = inspection?.package.models || [];
	const groupKeys = packageGroupKeys(inspection);
	const defaults: ImportBatchDefaults = { ...currentDefaults };
	const keyMappings: ImportKeyMappings = { ...currentKeyMappings };
	const rememberedKeys = new Set<RememberedKeyToken>();

	for (const { type, field } of BATCH_KEY_FIELDS) {
		if (currentDefaults[field] || Object.keys(currentKeyMappings[type] || {}).length > 0) continue;
		const savedForType = available[type];
		if (!savedForType) continue;

		const packageKeys = groupKeys.filter((item) => item.type === type).map((item) => item.key);
		if (!packageKeys.length) continue;

		const matchedEntries = packageKeys
			.map((key) => [key, savedForType[key]] as const)
			.filter((entry): entry is readonly [string, string] => Boolean(entry[1]));
		if (!matchedEntries.length) continue;

		const uniqueTargets = new Set(matchedEntries.map(([, target]) => target));
		const coversAllApplicableModels =
			type === "DOMAIN"
				? models.length > 0 && models.every((model) => Boolean(modelKey(model, "DOMAIN")))
				: type === "BUSINESS_PROCESS"
					? models
							.filter((model) => model.semantics?.modelType === "FACT")
							.every((model) => Boolean(modelKey(model, "BUSINESS_PROCESS")))
					: models
							.filter((model) => model.semantics?.modelType === "APPLICATION")
							.every((model) => Boolean(modelKey(model, type)));

		const singleTarget =
			matchedEntries.length === packageKeys.length && uniqueTargets.size === 1 && coversAllApplicableModels
				? matchedEntries[0][1]
				: "";

		const canPromote =
			Boolean(singleTarget) &&
			(type === "DOMAIN" ||
				type === "DATA_MART" ||
				(type === "BUSINESS_PROCESS" &&
					Boolean(defaults.domainId) &&
					context.businessProcesses.some((item) => item.id === singleTarget && item.domainId === defaults.domainId)) ||
				(type === "SUBJECT_DOMAIN" &&
					Boolean(defaults.dataMartId) &&
					context.subjectDomains.some((item) => item.id === singleTarget && item.martId === defaults.dataMartId)));

		if (canPromote) {
			defaults[field] = singleTarget;
		} else {
			keyMappings[type] = Object.fromEntries(matchedEntries);
			for (const [key] of matchedEntries) {
				rememberedKeys.add(rememberedKeyToken(type, key));
			}
		}
	}

	return { defaults, keyMappings, rememberedKeys };
}

/**
 * When the operator explicitly changes a whole-package default, drops historical (non-manual)
 * per-key mappings of the affected type(s) while preserving explicit in-session group overrides.
 */
export function reconcileKeyMappingsWithBatchChange(
	current: ImportKeyMappings,
	rememberedKeys: ReadonlySet<RememberedKeyToken>,
	prevDefaults: ImportBatchDefaults,
	nextDefaults: ImportBatchDefaults,
): { keyMappings: ImportKeyMappings; rememberedKeys: Set<RememberedKeyToken> } {
	const affectedTypes = new Set<ImportKeyType>();
	if (nextDefaults.domainId !== prevDefaults.domainId) {
		affectedTypes.add("DOMAIN");
		affectedTypes.add("BUSINESS_PROCESS");
	}
	if (nextDefaults.businessProcessId !== prevDefaults.businessProcessId) {
		affectedTypes.add("BUSINESS_PROCESS");
	}
	if (nextDefaults.dataMartId !== prevDefaults.dataMartId) {
		affectedTypes.add("DATA_MART");
		affectedTypes.add("SUBJECT_DOMAIN");
	}
	if (nextDefaults.subjectDomainId !== prevDefaults.subjectDomainId) {
		affectedTypes.add("SUBJECT_DOMAIN");
	}
	if (!affectedTypes.size || !rememberedKeys.size) {
		return { keyMappings: current, rememberedKeys: new Set(rememberedKeys) };
	}

	const nextRemembered = new Set(rememberedKeys);
	const nextMappings: ImportKeyMappings = { ...current };
	let changed = false;
	for (const type of affectedTypes) {
		const entries = current[type];
		if (!entries) continue;
		const kept: Record<string, string> = {};
		for (const [key, target] of Object.entries(entries)) {
			const token = rememberedKeyToken(type, key);
			if (nextRemembered.has(token)) {
				nextRemembered.delete(token);
				changed = true;
			} else if (target) {
				kept[key] = target;
			}
		}
		if (Object.keys(kept).length) nextMappings[type] = kept;
		else delete nextMappings[type];
	}
	return { keyMappings: changed ? nextMappings : current, rememberedKeys: nextRemembered };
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
	defaults,
}: {
	keys: PackageGroupKey[];
	context: KeyContext;
	mappings: ImportKeyMappings;
	onChange: (type: ImportKeyType, key: string, target: string) => void;
	domainLevels?: DomainSecurityLevels;
	onDomainLevelChange?: (key: string, level: string) => void;
	defaults?: ImportBatchDefaults;
}) {
	if (!keys.length) return null;
	const definitions = keys.filter((item) => item.type === "DIMENSION_DEFINITION");
	const groups = keys.filter((item) => item.type !== "DIMENSION_DEFINITION");
	const inherited: Partial<Record<ImportKeyType, string>> = {
		DOMAIN: defaults?.domainId,
		BUSINESS_PROCESS: defaults?.businessProcessId,
		DATA_MART: defaults?.dataMartId,
		SUBJECT_DOMAIN: defaults?.subjectDomainId,
	};
	const differences = groups.filter((item) => Boolean(mappings[item.type]?.[item.key])).length;
	const inheritedLabel = (item: PackageGroupKey) => {
		const value = inherited[item.type];
		const name = keyMappingOptions(item.type, context).find((option) => option.value === value)?.label;
		return name ? "沿用整包设置：" + name : "沿用整包设置（尚未设置）";
	};
	const field = (item: PackageGroupKey) => (
		<label key={item.type + ":" + item.key}>
			<span>
				{item.type === "DIMENSION_DEFINITION"
					? item.portableDefinitionName || item.key
					: KEY_TYPE_LABELS[item.type] + " " + item.key}
				（{item.models} 个模型）
			</span>
			<select
				aria-label={KEY_TYPE_LABELS[item.type] + "键 " + item.key}
				value={mappings[item.type]?.[item.key] || ""}
				onChange={(event) => onChange(item.type, item.key, event.target.value)}
			>
				<option value="">
					{item.type === "DIMENSION_DEFINITION" ? "按数据域与包内定义自动处理；已有绑定保持" : inheritedLabel(item)}
				</option>
				{item.portableDefinitionId &&
				!(context.dimensionDefinitions || []).some((definition) => definition.id === item.portableDefinitionId) ? (
					<option value={item.portableDefinitionId}>使用包内定义新建：{item.portableDefinitionName}</option>
				) : null}
				{keyMappingOptions(item.type, context).map((option) => (
					<option key={option.value} value={option.value}>
						{option.label}
					</option>
				))}
			</select>
			{item.type === "DOMAIN" && onDomainLevelChange ? (
				<select
					aria-label={"数据域键 " + item.key + " 发布密级"}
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
	);
	return (
		<>
			{definitions.length ? (
				<section className="dmx-import-batch-settings" aria-label="维度定义引用">
					<h4>维度业务定义</h4>
					<div className="dmx-mapping-grid">{definitions.map(field)}</div>
				</section>
			) : null}
			{groups.length ? (
				<ReverseImportSection
					title="分组差异设置（可选）"
					nested
					defaultOpen={differences > 0}
					summary={differences ? "已单独设置 " + differences + " 组" : "全部沿用整包设置"}
				>
					<div className="dmx-mapping-grid">{groups.map(field)}</div>
				</ReverseImportSection>
			) : null}
		</>
	);
}
