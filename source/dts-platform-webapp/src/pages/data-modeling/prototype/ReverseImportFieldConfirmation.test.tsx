// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { ReverseImportFieldConfirmation } from "./ReverseImportFieldConfirmation";
const inspection = { package: { models: [{
    dbtUniqueId: "model.p.one", name: "one", columns: [{ name: "id" }, { name: "amount" }],
}] } } as unknown as DbtArchiveInspection;
let host: HTMLDivElement, root: Root;
const apply = vi.fn();
function render(version: string) {
    root.render(<ReverseImportFieldConfirmation inspection={inspection} effective={{}} floors={{ "model.p.one": "SECRET" }}
        version={version} onApply={apply} disabled={false} />);
}
beforeEach(() => {
    Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
    host = document.body.appendChild(document.createElement("div"));
    root = createRoot(host);
    apply.mockReset();
    act(() => render("version-1"));
});
afterEach(() => { act(() => root.unmount()); host.remove(); });
function button(text: string) {
    const target = Array.from(host.querySelectorAll("button")).find(value => value.textContent === text);
    expect(target, text).toBeDefined();
    return target;
}
function prepare() {
    const select = host.querySelector<HTMLSelectElement>('select[aria-label="统一确认密级"]');
    expect(select).not.toBeNull();
    act(() => { if (select) { select.value = "SECRET"; select.dispatchEvent(new Event("change", { bubbles: true })); } });
    act(() => button("预览批量确认")?.click());
}
it("shows the affected counts before applying once and freezes all confirmed columns", () => {
    prepare();
    expect(apply).not.toHaveBeenCalled();
    expect(host.textContent).toContain("1 个模型");
    expect(host.textContent).toContain("2 个字段");
    act(() => button("确认应用字段密级")?.click());
    expect(apply).toHaveBeenCalledTimes(1);
    expect(apply.mock.calls[0][1]).toEqual(["standardBindings"]);
    expect(apply.mock.calls[0][0]["model.p.one"].standardBindings).toHaveLength(2);
    expect(host.textContent).not.toContain("确认应用字段密级");
});
it("invalidates staged confirmation when the scope or configuration version changes", () => {
    prepare();
    act(() => render("version-2"));
    expect(host.textContent).not.toContain("确认应用字段密级");
    expect(host.querySelector('[role="alert"]')?.textContent).toContain("重新预览");
    expect(apply).not.toHaveBeenCalled();
});
