// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import { emptyModelDraft, type ModelWorkbenchContext } from "./services/modelWorkbenchService";
import { ModelImplementationBindingFields } from "./ModelImplementationBindingFields";

vi.mock("./ModelSourceInventoryDialog", () => ({
    ModelSourceInventoryDialog: ({ planId }: { planId: string }) => <output data-inventory-plan={planId} />,
}));
vi.mock("./ModelUpstreamSelector", () => ({ ModelUpstreamSelector: () => null }));
vi.mock("./ModelVisualTransformationFields", () => ({ ModelVisualTransformationFields: () => null }));

it("registers sources in the edited model's plan instead of the default plan", async () => {
    Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
    const context = {
        planId: "default-plan", domains: [], models: [], dimensions: [], standards: [], dataMarts: [],
        subjectDomains: [], warehouseLayers: [], sources: [], implementationCapabilities: {
            inputModesByModelType: { FACT: ["PHYSICAL_ASSET"] }, loadStrategies: ["FULL"],
            materializationsByLoadStrategy: { FULL: ["table"] },
        },
    } as unknown as ModelWorkbenchContext;
    const draft = { ...emptyModelDraft("fact", context), planId: "model-plan", implementationInputMode: "PHYSICAL_ASSET" as const };
    const container = document.createElement("div"); document.body.append(container);
    const root = createRoot(container);
    try {
        await act(async () => root.render(<ModelImplementationBindingFields context={context} draft={draft}
            validationErrors={{}} onChange={() => {}} onSourcesChanged={() => {}} />));
        const button = Array.from(container.querySelectorAll("button")).find(item => item.textContent === "从资产目录登记源表");
        expect(button).toBeDefined();
        await act(async () => button!.click());
        expect(container.querySelector("output")?.dataset.inventoryPlan).toBe("model-plan");
    } finally { act(() => root.unmount()); container.remove(); }
});
