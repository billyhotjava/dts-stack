// @vitest-environment jsdom
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, useSearchParams } from "react-router";
import { normalizeModelWizardStep } from "@/api/modelDeliveryStatusApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelWizardFrame } from "./ModelWizardFrame";
vi.mock("./ModelPublishDialog", () => ({
	ModelPublishDialog: ({ canMaintain }: { canMaintain: boolean }) => <button disabled={!canMaintain}>构建操作</button>,
}));
vi.mock("./ModelCurrentProgressCard", () => ({ ModelCurrentProgressCard: () => <section data-current-progress /> }));
let root: Root;
let container: HTMLDivElement;
beforeEach(() => {
	(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

const model = { id: "model-1", revision: 3, name: "贴源订单" } as ModelSpecView;

function Wizard({ canMaintain, uncommittedDraft = false }: { canMaintain: boolean; uncommittedDraft?: boolean }) {
	const [params] = useSearchParams();
	return (
		<ModelWizardFrame
			model={model}
			enabled
			step={normalizeModelWizardStep(params.get("step")) ?? "definition"}
			refreshKey={0}
			onRefresh={vi.fn()}
			canMaintain={canMaintain}
			commandsBlocked={false}
			uncommittedDraft={uncommittedDraft}
		>
			<div>模型编辑内容</div>
		</ModelWizardFrame>
	);
}

function mount(step = "", canMaintain = false, uncommittedDraft = false) {
	act(() =>
		root.render(
			<MemoryRouter initialEntries={[`/?modelSpecId=model-1&step=${step}&environment=dev`]}>
				<Wizard canMaintain={canMaintain} uncommittedDraft={uncommittedDraft} />
			</MemoryRouter>,
		),
	);
}

it("opens design by default and offers exactly three steps", () => {
	mount();
	const tabs = [...container.querySelectorAll("nav button")];
	expect(tabs).toHaveLength(3);
	expect(tabs[0]?.getAttribute("aria-current")).toBe("step");
	expect(container.textContent).toContain("模型编辑内容");
	expect(container.querySelector("[data-current-progress]")).toBeNull();
	act(() => tabs[1]?.click());
	expect(container.querySelector("nav button[aria-current]")?.textContent).toContain("加工配置");
	act(() => tabs[2]?.click());
	expect(container.querySelector("[data-current-progress]")).not.toBeNull();
});

it.each(["verification", "delivery"])("opens the same build view for %s without granting build permission", (step) => {
	mount(step);
	expect(container.querySelector("nav button[aria-current]")?.textContent).toContain("结构与运行");
	expect(container.querySelector("[data-current-progress]")).not.toBeNull();
	const operation = [...container.querySelectorAll("button")].find((button) => button.textContent === "构建操作");
	expect(operation?.disabled).toBe(true);
});

it("exposes build commands to a maintainer on a legacy deep link", () => {
	mount("delivery", true);
	const operation = [...container.querySelectorAll("button")].find((button) => button.textContent === "构建操作");
	expect(operation?.disabled).toBe(false);
});

it("warns about uncommitted processing draft on verification step and navigates back to implementation", () => {
	mount("verification", true, true);
	expect(container.textContent).toContain("当前加工配置草稿尚未提交");
	const cta = [...container.querySelectorAll("button")].find((button) => button.textContent === "前往加工配置提交");
	expect(cta).toBeDefined();
	act(() => cta?.click());
	expect(container.querySelector("nav button[aria-current]")?.textContent).toContain("加工配置");
});
