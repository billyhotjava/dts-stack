// @vitest-environment jsdom
import { expect, it, vi } from "vitest";
import { collectCurrentWarehousePlanSources } from "@/api/services/modelingImportContextService";
import type { ModelWorkbenchContext } from "./services/modelWorkbenchService";
import { loadModelSourceContext } from "./useModelSourceContext";

vi.mock("@/api/services/modelingImportContextService", () => ({
	collectCurrentWarehousePlanSources: vi.fn(),
}));

it("does not query a source inventory for a model without a plan", async () => {
	const context = { planId: "default-plan" } as ModelWorkbenchContext;
	expect(await loadModelSourceContext(null, context)).toBeNull();
	expect(collectCurrentWarehousePlanSources).not.toHaveBeenCalled();
});
