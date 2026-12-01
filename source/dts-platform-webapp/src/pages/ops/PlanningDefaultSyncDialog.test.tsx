// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { PlanningDefaultPreview } from "@/api/planExecutionDefaultApi";
import { PlanningDefaultSyncDialog } from "./PlanningDefaultSyncDialog";

const api = vi.hoisted(() => ({ preview: vi.fn(), sync: vi.fn() }));
vi.mock("@/api/planExecutionDefaultApi", () => ({
	getPlanningDefaultPreview: api.preview,
	syncPlanningDefault: api.sync,
}));
const target = { environment: "dev", executionTargetKey: "postgres-primary" };
const preview: PlanningDefaultPreview = {
	...target,
	bindingId: null,
	bindingVersion: null,
	scopeChecksum: null,
	models: [
		{
			modelSpecId: "model-1",
			name: "预算明细",
			modelRevision: 2,
			implementationRevision: 3,
			targetIdentifier: "budget",
			inCurrentScope: false,
		},
	],
	eligibleExistingBindings: [
		{ bindingId: "existing", bindingVersion: 4, jobRevision: 2, modelCount: 3, defaultBinding: false },
	],
	previewChecksum: "preview-id",
	canSync: true,
};

let root: Root;
let container: HTMLDivElement;
let onSynced: ReturnType<typeof vi.fn>;
beforeAll(() => {
	vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
	vi.stubGlobal("matchMedia", (query: string) => ({
		matches: false,
		media: query,
		addListener: () => {},
		removeListener: () => {},
		addEventListener: () => {},
		removeEventListener: () => {},
	}));
});
beforeEach(() => {
	vi.resetAllMocks();
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	onSynced = vi.fn();
	api.preview.mockResolvedValue(preview);
	api.sync.mockResolvedValue({ bindingId: "existing", jobRevision: 2 });
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

async function mount(requiredModels?: { id: string; name: string }[]) {
	await act(async () =>
		root.render(
			<PlanningDefaultSyncDialog
				planId="plan"
				planName="财务规划"
				target={target}
				requiredModels={requiredModels}
				onClose={() => {}}
				onSynced={onSynced}
			/>,
		),
	);
}
const button = (name: string) =>
	Array.from(document.body.querySelectorAll("button")).find((item) => item.textContent?.replace(/\s/g, "") === name)!;

it("blocks confirmation when rereading a 13-model selection loses both views", async () => {
	const tables = Array.from({ length: 11 }, (_, i) => ({ ...preview.models[0], modelSpecId: `table-${i}` }));
	const views = ["biz_dwd_quality_goal_period", "biz_ads_quality_goal_exception"].map(name => ({
		...preview.models[0], modelSpecId: name, name, view: true,
	}));
	const models = [...tables, ...views];
	api.preview.mockResolvedValueOnce({ ...preview, models }).mockResolvedValueOnce({ ...preview, models: tables });
	await mount(models.map(({ modelSpecId, name }) => ({ id: modelSpecId, name })));
	expect(button("确认同步").disabled).toBe(false);
	await act(async () => button("重新读取范围").click());
	expect(document.body.textContent).toContain("当前同步范围缺少所选模型");
	expect(document.body.textContent).toContain("biz_dwd_quality_goal_period、biz_ads_quality_goal_exception");
	expect(button("确认同步").disabled).toBe(true);
	await act(async () => button("确认同步").click());
	expect(api.sync).not.toHaveBeenCalled();
});

it("previews the exact target and explicitly adopts an existing task at its observed version", async () => {
	await mount();
	expect(api.preview).toHaveBeenCalledExactlyOnceWith("plan", target);
	expect(api.sync).not.toHaveBeenCalled();
	expect(document.body.textContent).toContain("预算明细");
	expect(document.body.textContent).toContain("V2 / V3");
	const select = document.body.querySelector("select")!;
	await act(async () => {
		select.value = "existing";
		select.dispatchEvent(new Event("change", { bubbles: true }));
	});
	expect(document.body.textContent).toContain("重新确认定时运行配置");
	await act(async () => button("确认同步").click());
	expect(api.sync).toHaveBeenCalledExactlyOnceWith("plan", {
		...target,
		previewChecksum: "preview-id",
		bindingId: "existing",
		expectedBindingVersion: 4,
		deploymentId: expect.any(String),
	});
	expect(onSynced).toHaveBeenCalledWith({ bindingId: "existing", jobRevision: 2 });
});

it("keeps one sync identity after an ambiguous failure while targeting the current default", async () => {
	api.preview.mockResolvedValue({ ...preview, bindingId: "current", bindingVersion: 7 });
	api.sync.mockRejectedValueOnce(new Error("失去响应"));
	await mount();
	expect(document.body.querySelector("select")).toBeNull();
	await act(async () => button("确认同步").click());
	expect(document.body.textContent).toContain("失去响应");
	expect(onSynced).not.toHaveBeenCalled();
	await act(async () => button("确认同步").click());
	expect(api.sync.mock.calls[1]).toEqual(api.sync.mock.calls[0]);
	expect(api.sync.mock.calls[1][1]).toMatchObject({ bindingId: "current", expectedBindingVersion: 7 });
});

it("requires explicit confirmation when syncing removes models or renames physical targets", async () => {
	api.preview.mockResolvedValue({
		...preview,
		bindingId: "current",
		bindingVersion: 7,
		models: [{ ...preview.models[0], inCurrentScope: true, targetIdentifier: "budget_v2", previousTargetIdentifier: "budget" }],
		removedModels: [{ modelSpecId: "removed-1", name: "已移除模型", targetIdentifier: "old_tbl" }],
	});
	await mount();
	expect(document.body.textContent).toContain("已移除模型");
	expect(document.body.textContent).toContain("budget → budget_v2");
	expect(button("确认同步").disabled).toBe(true);
	await act(async () => document.body.querySelector<HTMLInputElement>('input[type="checkbox"]')!.click());
	expect(button("确认同步").disabled).toBe(false);
	await act(async () => button("确认同步").click());
	expect(api.sync).toHaveBeenCalledTimes(1);
});

it("asks for confirmation when an existing write target becomes a task view", async () => {
	const member = { ...preview.models[0], view: true };
	api.preview.mockResolvedValue({
		...preview, bindingId: "current", bindingVersion: 7, models: [member],
		removedModels: [{ modelSpecId: member.modelSpecId, name: member.name, targetIdentifier: member.targetIdentifier }],
	});
	await mount();
	expect(document.body.textContent).toContain("写入表 → 业务视图");
	expect(button("确认同步").disabled).toBe(true);
	await act(async () => document.body.querySelector<HTMLInputElement>('input[type="checkbox"]')!.click());
	expect(button("确认同步").disabled).toBe(false);
});

it("shows server blockerReason when default task cannot be synced", async () => {
	api.preview.mockResolvedValue({
		...preview,
		canSync: false,
		blockerReason: "当前默认加工任务正在部署更新或待修复，请稍后刷新后再同步",
	});
	await mount();
	expect(document.body.textContent).toContain("当前默认加工任务正在部署更新或待修复");
	expect(button("确认同步").disabled).toBe(true);
});

it("lists the two business views alongside the eleven tables on the second page", async () => {
	const names = [...Array.from({ length: 11 }, (_, i) => `output_${i}`), "biz_dwd_quality_goal_period", "biz_ads_quality_goal_exception"];
	api.preview.mockResolvedValue({ ...preview, models: names.map((name, i) => ({
		...preview.models[0], name, modelSpecId: name, targetIdentifier: name, view: i >= 11,
	})) });
	await mount();
	expect(document.body.textContent).toMatch(/共\s*13\s*条/);
	const next = document.body.querySelector<HTMLElement>(".ant-pagination-item-2")!;
	await act(async () => next.click());
	for (const name of names.slice(11)) {
		const row = Array.from(document.body.querySelectorAll("tr")).find(item => item.textContent?.includes(name));
		expect(row?.textContent).toContain("视图");
	}
});
