import { readFileSync } from "node:fs";
import { expect, it } from "vitest";

const source = (name: string) => readFileSync(new URL(name, import.meta.url), "utf8");
it("keeps workflow navigation on the existing model implementation form and saves one settings payload", () => {
	const form = source("./ModelImplementationForm.tsx");
	expect(form).toContain("<ModelProcessingFlow draft={draft}");
	expect(form).toContain("<ModelImplementationBindingFields");
	expect(form).not.toContain("WorkflowCanvas");
	expect(form).not.toContain("算子补充");
	const view = source("./ModelProcessingFlow.tsx");
	expect(view).toContain("data-processing-step");
	expect(view).not.toContain("onChange");
	expect(view).not.toContain("fetch(");
	const service = source("./services/modelWorkbenchService.ts");
	expect(service).toContain("settings: modelTransformationSettings(");
	expect(service).toContain("deduplication: deduplicationFromSettings(");
});
