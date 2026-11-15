// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelWorkbenchDialog } from "./ModelWorkbenchDialog";

const api = vi.hoisted(() => ({
	fact: vi.fn(),
	history: vi.fn(),
	publish: vi.fn(),
	withdraw: vi.fn(),
	lifecycle: vi.fn(),
	designs: vi.fn(),
}));
vi.mock("@/api/modelDefinitionPublicationApi", () => ({
	getDefinitionPublication: api.fact,
	getDefinitionPublications: api.history,
	getDefinitionRules: vi.fn(),
	publishDefinition: api.publish,
	withdrawDefinition: api.withdraw,
}));
vi.mock("@/api/modelRevisionHistoryApi", () => ({ getModelRevisionHistory: api.designs }));
vi.mock("@/api/modelSpecApi", () => ({
	getModelLifecycle: api.lifecycle,
	getModelSpecDependencies: vi.fn(),
	getModelSpecStageGates: vi.fn(),
}));
vi.mock("./ModelPublishDialog", () => ({ ModelPublishDialog: () => null }));
vi.mock("@/components/table", () => ({ CompactTable: () => <div>保留原表格区域</div> }));
const model = { id: "model-a", name: "dwd_payment", revision: 4 } as ModelSpecView;
let host: HTMLDivElement, root: Root;
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	vi.resetAllMocks();
	host = document.createElement("div");
	document.body.appendChild(host);
	root = createRoot(host);
	api.fact.mockResolvedValue({
		schemaVersion: 1,
		owner: "MODELING_DEFINITION",
		modelSpecId: model.id,
		state: "UNPUBLISHED",
		savedDefinition: { modelSpecId: model.id, revision: 4, checksum: "4".repeat(64) },
		lastEventId: null,
		currentPublication: null,
		canPublish: true,
		canWithdraw: false,
		observedAt: "2026-11-16T00:00:00Z",
	});
	api.history.mockResolvedValue({
		modelSpecId: model.id,
		content: [],
		nextBeforePublicationId: null,
		observedAt: "2026-11-16T00:00:00Z",
	});
	api.designs.mockResolvedValue({ currentRevision: 4, content: [], nextBeforeRevision: null });
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});
const render = async (dialog: "versions" | "definition-publication", readOnly = false) =>
	act(async () =>
		root.render(
			<ModelWorkbenchDialog
				dialog={dialog}
				definitionReadOnly={readOnly}
				model={model}
				canMaintain={true}
				onClose={vi.fn()}
			/>,
		),
	);

it("opens definition publication without reading lifecycle gates or saved-history dependencies", async () => {
	await render("definition-publication");
	expect(document.body.textContent).toContain("发布已保存设计 r4");
	expect(api.lifecycle).not.toHaveBeenCalled();
	expect(api.designs).not.toHaveBeenCalled();
});
it("keeps new definition and saved-history regions available when legacy delivery fails", async () => {
	api.lifecycle.mockRejectedValue(new Error("原交付记录暂时无法读取"));
	await render("versions");
	expect(document.body.textContent).toContain("发布已保存设计 r4");
	expect(document.body.textContent).toContain("已保存的设计版本");
	expect(document.body.textContent).toContain("原交付记录暂时无法读取");
	expect(api.publish).not.toHaveBeenCalled();
});
it("propagates historical read-only intent even when the server actor can publish the current head", async () => {
	await render("definition-publication", true);
	const publish = Array.from(document.body.querySelectorAll("button")).find(
		(button) => button.textContent === "发布已保存设计 r4",
	);
	expect(publish?.disabled).toBe(true);
	expect(document.body.textContent).toContain("当前为历史修订视图");
	await act(async () => publish?.click());
	expect(api.publish).not.toHaveBeenCalled();
});
