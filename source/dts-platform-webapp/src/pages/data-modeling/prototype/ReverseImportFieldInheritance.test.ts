import { describe, expect, it } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { initialImportOverrides, resolveImportDefaults } from "./ReverseImportBatchSettings";
import { applyKeyMappings } from "./ReverseImportKeyMappings";

const inspection = { package: { models: Array.from({ length: 1_000 }, (_, i) => ({
  dbtUniqueId: `model.pjm.${i}`, name: `model_${i}`, columns: [{ name: "id" }],
  semantics: { modelType: "FACT", layer: "DWD", domainCode: "PRJ", groupKeys: { businessProcessKey: "BUILD" } },
})) } } as unknown as DbtArchiveInspection;
const defaults = { domainId: "domain", businessProcessId: "new-process", dataMartId: "", subjectDomainId: "", securityLevel: "SECRET" };

describe("field-level import inheritance", () => {
  it("keeps a custom business name while inheriting a changed batch process and classification", () => {
    const overrides = initialImportOverrides(inspection);
    overrides["model.pjm.0"] = { ...overrides["model.pjm.0"], businessName: "自定义名称", businessProcessId: "old-process" };
    const result = resolveImportDefaults(inspection, overrides, defaults, ["model.pjm.0"], { "model.pjm.0": ["businessName"] });
    expect(result["model.pjm.0"].businessName).toBe("自定义名称");
    expect(result["model.pjm.0"].businessProcessId).toBe("new-process");
    expect(result["model.pjm.0"].standardBindings?.[0].securityLevel).toBe("SECRET");
    expect(Object.keys(result)).toHaveLength(1_000);
  });
  it("applies confirmed key mappings to fields that were not customized", () => {
    const effective = resolveImportDefaults(inspection, initialImportOverrides(inspection), defaults, []);
    effective["model.pjm.0"].businessName = "自定义名称";
    const result = applyKeyMappings(inspection, effective, { BUSINESS_PROCESS: { BUILD: "keyed-process" } },
      ["model.pjm.0"], { PRJ: "CONFIDENTIAL" }, { "model.pjm.0": ["businessName"] });
    expect(result["model.pjm.0"].businessProcessId).toBe("keyed-process");
    expect(result["model.pjm.0"].standardBindings?.[0].securityLevel).toBe("CONFIDENTIAL");
    expect(result["model.pjm.0"].businessName).toBe("自定义名称");
  });
  it("restores package values when an override field is removed from the custom mask", () => {
    const overrides = initialImportOverrides(inspection);
    overrides["model.pjm.0"].businessName = "旧的单独设置";
    overrides["model.pjm.0"].layer = "ADS";
    const result = resolveImportDefaults(inspection, overrides, defaults, [], {});
    expect(result["model.pjm.0"].businessName).toBe("model_0");
    expect(result["model.pjm.0"].layer).toBe("DWD");
    expect(result["model.pjm.0"].businessProcessId).toBe("new-process");
  });
});
