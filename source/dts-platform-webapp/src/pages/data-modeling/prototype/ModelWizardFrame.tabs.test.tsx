// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, useSearchParams } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { normalizeModelWizardStep } from "@/api/modelDeliveryStatusApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelWizardFrame } from "./ModelWizardFrame";

vi.mock("./ModelPublishDialog", () => ({ ModelPublishDialog: () => null }));
vi.mock("./ModelCurrentProgressCard", () => ({ ModelCurrentProgressCard: () => <section data-current-progress /> }));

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

function FrameHarness({
	saved,
	onSectionChange,
}: {
	saved: ModelSpecView | null;
	onSectionChange: (section: "fields" | "business" | "upstream") => void;
}) {
	const [params] = useSearchParams();
	query = params.toString();
	return (
		<ModelWizardFrame
			compact
			enabled
			model={saved}
			step={normalizeModelWizardStep(params.get("step")) ?? "definition"}
			refreshKey={0}
			onRefresh={vi.fn()}
			canMaintain
			commandsBlocked={false}
			designSections={[{ key: "business" }, { key: "fields", count: 3 }]}
			activeSection="business"
			onSectionChange={onSectionChange}
		>
			<p>编辑内容</p>
		</ModelWizardFrame>
	);
}
const model = { id: "m1", revision: 1, checksum: "c", status: "DRAFT", planId: "p" } as ModelSpecView;
function render(entry: string, saved: ModelSpecView | null, onSectionChange = vi.fn()) {
	act(() =>
		root.render(
			<MemoryRouter initialEntries={[entry]}>
				<FrameHarness saved={saved} onSectionChange={onSectionChange} />
			</MemoryRouter>,
		),
	);
	return onSectionChange;
}
const tabs = () => Array.from(container.querySelectorAll<HTMLButtonElement>('nav[aria-label="模型内容"] button'));
const text = (b: HTMLButtonElement) => (b.textContent || "").replace(/\s/g, "");
const tab = (label: string) => tabs().find((b) => text(b).replace(/\d+$/, "") === label)!;

it("shows business definition first, then business fields, processing and structure/run in one tab row", () => {
	render("/?step=definition", model);
	expect(tabs().map(text)).toEqual(["业务定义", "业务字段3", "加工配置", "结构与运行"]);
	expect(container.querySelector('nav[aria-label="建模步骤"]')).toBeNull();
	expect(tab("业务定义").className).toContain("active");
	expect(container.textContent).toContain("编辑内容");
});

it("switches sections through the callback and steps through the URL", () => {
	const onSectionChange = render("/?step=definition", model);
	act(() => tab("业务字段").click());
	expect(onSectionChange).toHaveBeenCalledWith("fields");
	act(() => tab("加工配置").click());
	expect(new URLSearchParams(query).get("step")).toBe("implementation");
});

it("marks no design section active outside the design step and keeps unsaved models on design", () => {
	render("/?step=implementation", model);
	expect(tab("业务定义").className).not.toContain("active");
	expect(tab("加工配置").className).toContain("active");
	render("/?step=definition", null);
	expect(tab("加工配置").disabled).toBe(true);
	expect(tab("结构与运行").disabled).toBe(true);
	expect(tab("业务定义").disabled).toBe(false);
});
