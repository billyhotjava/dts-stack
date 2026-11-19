/**
 * Design sections of one model draft. The workbench shows them in the same tab row as processing and build,
 * so a section is addressed like a wizard step: `step=definition&section=<name>`.
 */
export type ModelDesignSection = "business" | "fields" | "upstream";

export const DESIGN_SECTION_LABELS: Record<ModelDesignSection, string> = {
	business: "业务定义",
	fields: "业务字段",
	upstream: "上游模型",
};

/** Business definition first: define model identity, domain/mart ownership and grain before columns and processing. */
export const DEFAULT_DESIGN_SECTION: ModelDesignSection = "business";

export function normalizeDesignSection(value: string | null | undefined): ModelDesignSection {
	return value === "fields" ? "fields" : DEFAULT_DESIGN_SECTION;
}

/** Upstream dependencies are driven directly from processing configuration (visual selector or SQL ref()). */
export function designSectionsFor(_modelType?: string): ModelDesignSection[] {
	return ["business", "fields"];
}
