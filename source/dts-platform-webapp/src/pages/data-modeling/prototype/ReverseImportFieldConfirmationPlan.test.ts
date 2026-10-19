import { expect, it } from "vitest";
import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import { planFieldLevelConfirmation } from "./ReverseImportFieldLevelPlan";
import { classificationGroups, classificationScope } from "./ReverseImportClassificationScope";

const inspection = {
    package: { models: Array.from({ length: 1000 }, (_, index) => ({
        dbtUniqueId: "model.p." + index, name: "m" + index, columns: [{ name: "id" }, { name: "amount" }],
        semantics: { layer: "DWD", domainCode: index < 100 ? "FIN" : "PM",
            dimensionDefinitionCode: "DIM", groupKeys: { businessProcessKey: index < 100 ? "BUDGET" : "PROJECT",
                dataMartKey: "MART", subjectDomainKey: "COST" } },
    })) },
} as unknown as DbtArchiveInspection;
it("groups by every declared package key and only confirms selected models across the whole group", () => {
    const groups = classificationGroups(inspection, {});
    for (const prefix of ["layer:", "domain:", "businessProcess:", "dataMart:", "subjectDomain:", "dimensionDefinition:"]) {
        expect(groups.some(group => group.value.startsWith(prefix))).toBe(true);
    }
    const selected = inspection.package.models.slice(50, 300).map(model => model.dbtUniqueId);
    const scoped = classificationScope(inspection, {}, selected, "businessProcess:BUDGET");
    expect(scoped.package.models).toHaveLength(50);
    const planned = planFieldLevelConfirmation(scoped, {}, {}, "SECRET");
    expect(planned.ok).toBe(true);
    if (!planned.ok) return;
    expect(planned.confirmedFields).toBe(100);
    expect(Object.keys(planned.changes)).toHaveLength(50);
    expect(planned.changes["model.p.50"].standardBindings).toHaveLength(2);
    expect(planned.changes).not.toHaveProperty("model.p.0");
});
it("preserves references and explicitly confirms fields even if their current value is already the chosen level", () => {
    const scoped = classificationScope(inspection, {}, ["model.p.0"], "");
    const effective: Record<string, ModelSpecImportSemanticOverride> = {
        "model.p.0": { modelUniqueId: "model.p.0", standardBindings: [
            { fieldName: "id", securityLevel: "SECRET", standardElementId: "standard", standardElementVersion: 3 },
            { fieldName: "amount", securityLevel: "SECRET" },
        ] },
    };
    const original = JSON.stringify(effective);
    const result = planFieldLevelConfirmation(scoped, effective, { "model.p.0": "SECRET" }, "SECRET");
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    expect(result.confirmedFields).toBe(2);
    expect(result.changedFields).toBe(0);
    expect(result.changes["model.p.0"].standardBindings?.[0]).toMatchObject({
        standardElementId: "standard", standardElementVersion: 3, securityLevel: "SECRET",
    });
    expect(JSON.stringify(effective)).toBe(original);
});
it("rejects the complete batch if one field is above the requested level", () => {
    const scoped = classificationScope(inspection, {}, ["model.p.0", "model.p.1"], "");
    const result = planFieldLevelConfirmation(scoped, {
        "model.p.1": { modelUniqueId: "model.p.1", standardBindings: [{ fieldName: "id", securityLevel: "CONFIDENTIAL" }] },
    }, { "model.p.0": "SECRET" }, "SECRET");
    expect(result.ok).toBe(false);
    expect(result).not.toHaveProperty("changes");
});
it("does not turn missing upstream facts into PUBLIC and refuses an incomplete field contract", () => {
    const scoped = classificationScope(inspection, {}, ["model.p.0"], "");
    const result = planFieldLevelConfirmation(scoped, {}, {}, "INTERNAL");
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.changes["model.p.0"].standardBindings?.every(binding => binding.securityLevel === "INTERNAL")).toBe(true);
    const missing = { ...scoped, package: { ...scoped.package,
        models: [{ ...scoped.package.models[0], columns: [] }] } };
    expect(planFieldLevelConfirmation(missing, {}, {}, "PUBLIC").ok).toBe(false);
});
