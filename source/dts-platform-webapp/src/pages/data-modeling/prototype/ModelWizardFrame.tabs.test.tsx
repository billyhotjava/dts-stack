// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, useSearchParams } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelWizardFrame } from "./ModelWizardFrame";

let root: Root,
	container: HTMLDivElement,
	query = "";
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

function QueryProbe() {
	const [params] = useSearchParams();
	query = params.toString();
	return null;
}
const model = { id: "m1", revision: 1, checksum: "c", status: "DRAFT", planId: "p" } as ModelSpecView;
function render(entry: string, saved: ModelSpecView | null, onSectionChange = vi.fn()) {
	act(() =>
		root.render(
			<MemoryRouter initialEntries={[entry]}>
				<QueryProbe />
				<ModelWizardFrame
					compact
					enabled
					model={saved}
					delivery={null}
					loading={false}
					failure=""
					onRefresh={vi.fn()}
					canMaintain
					onBack={vi.fn()}
					dirty={false}
					commandsBlocked={false}
					onAssetGuardChange={vi.fn()}
					designSections={[{ key: "fields", count: 3 }, { key: "business" }, { key: "upstream", count: 0 }]}
					activeSection="fields"
					onSectionChange={onSectionChange}
				>
					<p>编辑内容</p>
				</ModelWizardFrame>
			</MemoryRouter>,
		),
	);
	return onSectionChange;
}
const tabs = () => Array.from(container.querySelectorAll<HTMLButtonElement>('nav[aria-label="模型内容"] button'));
const text = (b: HTMLButtonElement) => (b.textContent || "").replace(/\s/g, "");
const tab = (label: string) => tabs().find((b) => text(b).replace(/\d+$/, "") === label)!;

it("shows design sections, processing and build in one tab row", () => {
	render("/?step=definition", model);
	expect(tabs().map(text)).toEqual(["字段3", "业务定义", "上游模型0", "加工配置", "构建与检查"]);
	expect(container.querySelector('nav[aria-label="建模步骤"]')).toBeNull();
	expect(tab("字段").className).toContain("active");
	expect(container.textContent).toContain("编辑内容");
});

it("switches sections through the callback and steps through the URL", () => {
	const onSectionChange = render("/?step=definition", model);
	act(() => tab("业务定义").click());
	expect(onSectionChange).toHaveBeenCalledWith("business");
	act(() => tab("加工配置").click());
	expect(new URLSearchParams(query).get("step")).toBe("implementation");
});

it("marks no design section active outside the design step and keeps unsaved models on design", () => {
	render("/?step=implementation", model);
	expect(tab("字段").className).not.toContain("active");
	expect(tab("加工配置").className).toContain("active");
	render("/?step=definition", null);
	expect(tab("加工配置").disabled).toBe(true);
	expect(tab("构建与检查").disabled).toBe(true);
	expect(tab("字段").disabled).toBe(false);
});
