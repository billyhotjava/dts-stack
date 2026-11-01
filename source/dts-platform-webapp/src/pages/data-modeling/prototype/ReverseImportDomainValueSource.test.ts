import { expect, it } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { EMPTY_IMPORT_DEFAULTS } from "./ReverseImportBatchSettings";
import { effectiveValueSource } from "./ReverseImportValueSources";

const model = { dbtUniqueId: "patent", name: "专利", semantics: { modelType: "FACT", domainCode: "PATENT" } } as DbtArchiveInspection["package"]["models"][number];
it("labels an explicitly inherited batch domain as a batch setting even for a package domain key", () => {
  expect(effectiveValueSource(model, "domainId", { defaults: { ...EMPTY_IMPORT_DEFAULTS, domainId: "project" } }))
    .toBe("BATCH_DEFAULT");
});
it("keeps an explicit group above the batch setting in the source indicator", () => {
  expect(effectiveValueSource(model, "domainId", { defaults: { ...EMPTY_IMPORT_DEFAULTS, domainId: "project" }, keyMappings: { DOMAIN: { PATENT: "finance" } } }))
    .toBe("KEY_MAPPING");
});
it("keeps an individual domain above group and batch settings in the source indicator", () => {
  expect(effectiveValueSource(model, "domainId", { defaults: { ...EMPTY_IMPORT_DEFAULTS, domainId: "project" }, keyMappings: { DOMAIN: { PATENT: "finance" } }, customFields: { patent: ["domainId"] } }))
    .toBe("ITEM_OVERRIDE");
});
it("does not invent a domain when neither batch nor group nor model selected one", () => {
  expect(effectiveValueSource(model, "domainId", { defaults: EMPTY_IMPORT_DEFAULTS })).toBe("UNSET");
});
