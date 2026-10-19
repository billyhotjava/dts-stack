import type { ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ImportCustomField } from "./ReverseImportValueSources";

const PREFIX = "fieldSecurity:";
export function columnSecurityField(name: string): ImportCustomField {
	return (PREFIX + name) as ImportCustomField;
}
export function columnFromSecurityField(field: ImportCustomField): string | null {
	return field.startsWith(PREFIX) ? field.slice(PREFIX.length) : null;
}
export function changedImportSecurityFields(
	before: ModelSpecImportSemanticOverride | undefined,
	after: ModelSpecImportSemanticOverride,
): ImportCustomField[] {
	const metadata = (value?: ModelSpecImportSemanticOverride) =>
		(value?.standardBindings || [])
			.map(({ securityLevel: _level, ...binding }) => binding)
			.filter((binding) => Object.keys(binding).length > 1)
			.sort((a, b) => a.fieldName.localeCompare(b.fieldName));
	if (JSON.stringify(metadata(before)) !== JSON.stringify(metadata(after))) return ["standardBindings"];
	const old = new Map((before?.standardBindings || []).map((binding) => [binding.fieldName, binding.securityLevel]));
	const next = new Map((after.standardBindings || []).map((binding) => [binding.fieldName, binding.securityLevel]));
	return [...new Set([...old.keys(), ...next.keys()])]
		.filter((name) => old.get(name) !== next.get(name))
		.map(columnSecurityField);
}
/** Overlay explicitly edited security cells without freezing the other columns' inherited levels. */
export function mergeImportFieldSecurity(
	inherited: ModelSpecImportSemanticOverride,
	individual: ModelSpecImportSemanticOverride,
	fields: ImportCustomField[],
): ModelSpecImportSemanticOverride {
	if (fields.includes("standardBindings")) return { ...inherited, standardBindings: individual.standardBindings };
	const names = fields.map(columnFromSecurityField).filter((name): name is string => name !== null);
	if (!names.length) return inherited;
	const bindings = new Map((inherited.standardBindings || []).map((binding) => [binding.fieldName, binding]));
	for (const name of names) {
		const level = individual.standardBindings?.find((binding) => binding.fieldName === name)?.securityLevel;
		if (level) bindings.set(name, { ...bindings.get(name), fieldName: name, securityLevel: level });
	}
	return { ...inherited, standardBindings: [...bindings.values()] };
}
