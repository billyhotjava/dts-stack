import { useMemo, useState } from "react";
import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import type { ImportClassificationFloors } from "./ReverseImportFieldLevelPlan";
import { mergeImportFieldSecurity } from "./ReverseImportFieldSecurity";
import type { DomainSecurityLevels, ImportKeyMappings } from "./ReverseImportKeyMappings";
import { atLeastPackageFloor } from "./ReverseImportPackageMetadata";
import {
	IMPORT_FIELDS,
	type ImportCustomFields,
	type ImportField,
	restoreImportInheritance,
	trackImportFieldChanges,
} from "./ReverseImportValueSources";
import { applyModelSecurityLevel } from "./ReverseModelingInspectionSteps";

export type ImportBatchDefaults = {
	domainId: string;
	businessProcessId: string;
	dataMartId: string;
	subjectDomainId: string;
	securityLevel: string;
};
export const EMPTY_IMPORT_DEFAULTS: ImportBatchDefaults = {
	domainId: "",
	businessProcessId: "",
	dataMartId: "",
	subjectDomainId: "",
	securityLevel: "",
};
export function initialImportOverrides(inspection: DbtArchiveInspection) {
	return Object.fromEntries(
		inspection.package.models.map((model) => [
			model.dbtUniqueId,
			{
				modelUniqueId: model.dbtUniqueId,
				modelType: model.semantics?.modelType || undefined,
				layer: model.semantics?.layer || undefined,
				businessName: model.semantics?.displayName || model.name,
				businessDefinition: model.description || undefined,
				grain: model.semantics?.grain?.statement
					? { statement: model.semantics.grain.statement || undefined, keys: model.semantics.grain.keys || [] }
					: undefined,
			},
		]),
	);
}
export function resolveImportDefaults(
	inspection: DbtArchiveInspection | null,
	overrides: Record<string, ModelSpecImportSemanticOverride>,
	defaults: ImportBatchDefaults,
	custom: string[],
	customFields?: ImportCustomFields,
): Record<string, ModelSpecImportSemanticOverride> {
	const baseline: Record<string, ModelSpecImportSemanticOverride> = inspection
		? initialImportOverrides(inspection)
		: {};
	const legacyCustom = new Set(custom);
	return Object.fromEntries(
		(inspection?.package.models || []).map((model) => {
			const id = model.dbtUniqueId;
			const current = overrides[id] || { modelUniqueId: id };
			if (!customFields && legacyCustom.has(id)) return [id, current];
			const inherited = customFields
				? {
						...baseline[id],
						grain: model.semantics?.grain
							? { statement: model.semantics.grain.statement || undefined, keys: model.semantics.grain.keys || [] }
							: undefined,
					}
				: current;
			const fields = customFields?.[id] || [];
			const type = fields.includes("modelType") ? current.modelType : inherited.modelType || model.semantics?.modelType;
			const next = applyModelSecurityLevel(
				{
					...inherited,
                    domainId: model.semantics?.domainCode?.trim() ? undefined : defaults.domainId || undefined,
					businessProcessId: type === "FACT" ? defaults.businessProcessId || undefined : undefined,
					dataMartId: type === "APPLICATION" ? defaults.dataMartId || undefined : undefined,
					subjectDomainId: type === "APPLICATION" ? defaults.subjectDomainId || undefined : undefined,
				},
				(model.columns || []).map((column) => column.name),
				atLeastPackageFloor(model, defaults.securityLevel),
			);
			for (const field of IMPORT_FIELDS.filter((field) => fields.includes(field))) {
				if (field === "grain") next.grain = { keys: next.grain?.keys || [], statement: current.grain?.statement };
				else if (field !== "businessKeys") Object.assign(next, { [field]: current[field] });
			}
			if (fields.includes("businessKeys")) {
				next.businessKeys = current.businessKeys ?? current.grain?.keys;
				next.grain = { ...next.grain, keys: next.businessKeys || [] };
			}
			if (next.modelType !== "FACT") next.businessProcessId = undefined;
			if (next.modelType !== "APPLICATION") {
				next.dataMartId = undefined;
				next.subjectDomainId = undefined;
			}
			return [id, mergeImportFieldSecurity(next, current, fields)];
		}),
	);
}
export function useImportBatchSettings(
	inspection: DbtArchiveInspection | null,
	overrides: Record<string, ModelSpecImportSemanticOverride>,
) {
	const [defaults, setDefaults] = useState<ImportBatchDefaults>(EMPTY_IMPORT_DEFAULTS);
	const [customFields, setCustomFields] = useState<ImportCustomFields>({});
	const custom = useMemo(() => Object.keys(customFields), [customFields]);
	const effective = useMemo(
		() => resolveImportDefaults(inspection, overrides, defaults, custom, customFields),
		[inspection, overrides, defaults, custom, customFields],
	);
	return {
		defaults,
		setDefaults,
		custom,
		customFields,
		effective,
		customize: (id: string) => setCustomFields((current) => ({ ...current, [id]: [...IMPORT_FIELDS] })),
		trackChanges: (
			before: Record<string, ModelSpecImportSemanticOverride>,
			changes: Record<string, ModelSpecImportSemanticOverride>,
			fields?: ImportField[],
		) => setCustomFields((current) => trackImportFieldChanges(current, before, changes, fields)),
		inherit: (id: string) => setCustomFields((current) => restoreImportInheritance(current, [id])),
		inheritMany: (ids: string[], fields?: ImportField[]) =>
			setCustomFields((current) => restoreImportInheritance(current, ids, fields)),
		reset: (keepModelSettings = false) => {
			setDefaults(EMPTY_IMPORT_DEFAULTS);
			setCustomFields((current) =>
				keepModelSettings
					? restoreImportInheritance(current, Object.keys(current), [
							"domainId",
                            "dimensionDefinitionId",
							"businessProcessId",
							"dataMartId",
							"subjectDomainId",
						])
					: {},
			);
		},
	};
}
export type ImportBatchControls = {
	defaults: ImportBatchDefaults;
	custom: string[];
	onChange: (next: ImportBatchDefaults) => void;
	onInherit: (id: string) => void;
	customFields?: ImportCustomFields;
	keyMappings?: ImportKeyMappings;
	domainLevels?: DomainSecurityLevels;
	/** Highest sealed upstream level per model; with the package floor it bounds every level entry point. */
	classificationFloors?: ImportClassificationFloors;
	onApplyChanges?: (changes: Record<string, ModelSpecImportSemanticOverride>, fields?: ImportField[]) => void;
	onInheritMany?: (ids: string[], fields?: ImportField[]) => void;
};
export function ImportSubjectDomainNotice({ dataMartId, hasSubjects }: { dataMartId?: string; hasSubjects: boolean }) {
	if (!dataMartId || hasSubjects) return null;
	return (
		<small className="dmx-capability-note">
			仅可选择当前数据集市下已确认发布的主题域。草稿主题域请在
			<a href="#/data-architecture?view=subjects" target="_blank" rel="noopener noreferrer">
				主题域管理
			</a>
			中点击“编辑→确认发布”，重新进入导入页面后更新选项。
		</small>
	);
}

export function ReverseImportBatchSettings({
	controls,
	context,
}: {
	controls: ImportBatchControls;
	context: Pick<ModelingImportContext, "domains" | "businessProcesses" | "dataMarts" | "subjectDomains">;
}) {
	const { defaults, onChange } = controls;
	const subjects = context.subjectDomains.filter((subject) => subject.martId === defaults.dataMartId);
	const patch = (value: Partial<ImportBatchDefaults>) => onChange({ ...defaults, ...value });
	return (
		<section className="dmx-import-batch-settings">
			<h4>整包统一设置</h4>
			<div className="dmx-mapping-grid">
				<label>
					<span>数据域</span>
					<select
						aria-label="整包数据域"
						value={defaults.domainId}
						onChange={(e) => patch({ domainId: e.target.value, businessProcessId: "" })}
					>
						<option value="">请选择数据域</option>
						{context.domains.map((d) => (
							<option key={d.domainId} value={d.domainId}>
								{d.name || d.code}
							</option>
						))}
					</select>
				</label>
				<label>
					<span>业务过程（明细表）</span>
					<select
						aria-label="整包业务过程"
						value={defaults.businessProcessId}
						onChange={(e) => patch({ businessProcessId: e.target.value })}
					>
						<option value="">请选择业务过程</option>
						{context.businessProcesses
							.filter((p) => p.domainId === defaults.domainId)
							.map((p) => (
								<option key={p.id} value={p.id}>
									{p.name} · {p.processId}
								</option>
							))}
					</select>
				</label>
				<label>
					<span>数据集市（应用表）</span>
					<select
						aria-label="整包数据集市"
						value={defaults.dataMartId}
						onChange={(e) => patch({ dataMartId: e.target.value, subjectDomainId: "" })}
					>
						<option value="">请选择数据集市</option>
						{context.dataMarts.map((m) => (
							<option key={m.id} value={m.id}>
								{m.name} · {m.code}
							</option>
						))}
					</select>
				</label>
				<label>
					<span>主题域（应用表）</span>
					<select
						aria-label="整包主题域"
						disabled={!defaults.dataMartId}
						value={defaults.subjectDomainId}
						onChange={(e) => patch({ subjectDomainId: e.target.value })}
					>
						<option value="">
							{!defaults.dataMartId
								? "请先选择数据集市"
								: subjects.length
									? "请选择主题域"
									: "该数据集市无已确认主题域"}
						</option>
						{subjects.map((s) => (
							<option key={s.id} value={s.id}>
								{s.name} · {s.code}
							</option>
						))}
					</select>
					<ImportSubjectDomainNotice dataMartId={defaults.dataMartId} hasSubjects={subjects.length > 0} />
				</label>
				<label>
					<span>发布密级</span>
					<select
						aria-label="整包发布密级"
						value={defaults.securityLevel}
						onChange={(e) => patch({ securityLevel: e.target.value })}
					>
						<option value="">请明确确认发布密级</option>
						{[
							["PUBLIC", "公开"],
							["INTERNAL", "内部"],
							["SECRET", "秘密"],
							["CONFIDENTIAL", "机密"],
						].map(([value, label]) => (
							<option key={value} value={value}>
								{label}
							</option>
						))}
					</select>
				</label>
			</div>
		</section>
	);
}
