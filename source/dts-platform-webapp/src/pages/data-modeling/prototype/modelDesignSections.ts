/**
 * Design sections of one model draft. The workbench shows them in the same tab row as processing and build,
 * so a section is addressed like a wizard step: `step=definition&section=<name>`.
 */
export type ModelDesignSection = "fields" | "business" | "upstream";

export const DESIGN_SECTION_LABELS: Record<ModelDesignSection, string> = {
	fields: "字段",
	business: "业务定义",
	upstream: "上游模型",
};

/** Fields first: they are what users open a model to change. */
export const DEFAULT_DESIGN_SECTION: ModelDesignSection = "fields";

export function normalizeDesignSection(value: string | null | undefined): ModelDesignSection {
	return value === "business" || value === "upstream" || value === "fields" ? value : DEFAULT_DESIGN_SECTION;
}

/** Source and dimension models are designed without upstream models. */
export function designSectionsFor(modelType: string | undefined): ModelDesignSection[] {
	return modelType === "SOURCE" || modelType === "DIMENSION"
		? ["fields", "business"]
		: ["fields", "business", "upstream"];
}
