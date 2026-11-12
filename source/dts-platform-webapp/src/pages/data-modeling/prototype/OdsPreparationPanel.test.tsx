// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { OdsPreparation } from "@/api/odsPreparationApi";
import { OdsPreparationPanel } from "./OdsPreparationPanel";
const mocks = vi.hoisted(() => ({ adopt: vi.fn(), confirm: vi.fn() }));
vi.mock("@/api/odsPreparationApi", () => ({ adoptOdsTarget: mocks.adopt, confirmOdsData: mocks.confirm }));
vi.mock("./services/planningProjectionService", () => ({
	normalizeModelingRequestFailure: (e: Error) => ({ message: e.message }),
}));
vi.mock("./PrototypePrimitives", () => ({
	Button: ({ primary, ...p }: any) => <button {...p} />,
	Modal: ({ title, children, footer }: any) => (
		<div role="dialog">
			<h2>{title}</h2>
			{children}
			{footer}
		</div>
	),
}));
let root: Root, host: HTMLDivElement;
const preparation = (index = 0): OdsPreparation => ({
	modelSpecId: "model-" + index,
	modelName: "原始台账" + index,
	dataSourceId: "source",
	executionTargetKey: "default",
	databaseName: "warehouse",
	schemaName: "public",
	tableName: "ods_test_" + index,
	objectId: 123,
	fingerprint: "fence-" + index,
	definitionChecksum: "checksum",
	managed: true,
	physicalVersion: "physical",
	dataState: "EXISTING_UNVERIFIED",
	action: "REUSE",
	inspectedAt: "2026-11-02T00:00:00Z",
	changes: [],
	blockers: [],
	declaredColumns: [{ name: "amount", dataType: "text", nullable: true, primaryKey: false, generation: "NONE" }],
	actualColumns: [
		{
			name: "amount",
			dataType: "varchar(500)",
			nullable: false,
			primaryKey: true,
			generation: "NONE",
			defaultValue: "excel",
		},
	],
});
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
	vi.resetAllMocks();
});
afterEach(() => {
	act(() => root.unmount());
	host.remove();
});
async function mount(items: OdsPreparation[], canMaintain = true, onChanged = vi.fn()) {
	await act(async () =>
		root.render(
			<MemoryRouter>
				<OdsPreparationPanel preparations={items} canMaintain={canMaintain} busy={false} onChanged={onChanged} />
			</MemoryRouter>,
		),
	);
}
async function click(text: string) {
	const b = [...host.querySelectorAll<HTMLButtonElement>("button")].find((b) => b.textContent === text)!;
	expect(b).toBeTruthy();
	await act(async () => b.click());
}
it("mounts field metadata only when opened and shows actual constraints independently", async () => {
	await mount([preparation()]);
	expect(host.querySelector("tbody")).toBeNull();
	const details = [...host.querySelectorAll("details")].find(item=>item.querySelector("summary")?.textContent?.includes("字段"))!;
	await act(async () => {
		details.open = true;
		details.dispatchEvent(new Event("toggle"));
	});
	expect(host.querySelector("tbody")?.textContent).toContain("varchar(500)");
	expect(host.querySelector("tbody")?.textContent).toContain("主键 / 非空");
	expect(host.querySelector("tbody")?.textContent).toContain("非主键 / 可空");
});
it("bounds rendered tables and fields, including actual extra fields", async () => {
	const p = preparation();
	p.declaredColumns = Array.from({ length: 80 }, (_, i) => ({ ...p.declaredColumns[0], name: "field_" + i }));
	await mount([p, ...Array.from({ length: 11 }, (_, i) => preparation(i + 1))]);
	expect(host.querySelectorAll("article")).toHaveLength(10);
	const details = [...host.querySelectorAll("details")].find(item=>item.querySelector("summary")?.textContent?.includes("字段"))!;
	await act(async () => {
		details.open = true;
		details.dispatchEvent(new Event("toggle"));
	});
	expect(host.querySelectorAll("tbody tr")).toHaveLength(50);
	await click("下一页字段");
	expect(host.querySelectorAll("tbody tr")).toHaveLength(31);
	await click("下一页表");
	expect(host.querySelectorAll("article")).toHaveLength(2);
});
it("requires explicit data attestation and preserves the dialog after stale rejection", async () => {
	const changed = vi.fn();
	mocks.confirm.mockRejectedValueOnce(new Error("结构已变化，请重新检查")).mockResolvedValueOnce({});
	await mount([preparation()], true, changed);
	await click("确认现有数据可用于分析");
	const submit = [...host.querySelectorAll<HTMLButtonElement>("button")].find(
		(b) => b.textContent === "确认并重新检查",
	)!;
	expect(submit.disabled).toBe(true);
	await act(async () => host.querySelector<HTMLInputElement>('input[type="checkbox"]')!.click());
	await click("确认并重新检查");
	expect(changed).not.toHaveBeenCalled();
	expect(host.querySelector('[role="alert"]')?.textContent).toContain("结构已变化");
	await click("确认并重新检查");
	expect(mocks.confirm).toHaveBeenCalledWith("model-0", "fence-0");
	expect(changed).toHaveBeenCalledOnce();
	expect(host.querySelector('[role="dialog"]')).toBeNull();
});
it("disables maintenance commands for read-only users", async () => {
	await mount([preparation()], false);
	expect(
		[...host.querySelectorAll<HTMLButtonElement>("button")].find((b) => b.textContent === "确认现有数据可用于分析")
			?.disabled,
	).toBe(true);
	expect(mocks.confirm).not.toHaveBeenCalled();
});
it("shows the backend's plain text for each blocker", async () => {
	await mount([
		{
			...preparation(),
			managed: false,
			action: "BLOCKED",
			blockers: ["ODS_TARGET_ALREADY_OWNED", "ODS_EXTRA_COLUMN:remark"],
			reasons: ["该表正被另一个模型使用。请改用新表名，或先删除那个模型"],
		},
	]);
	expect(host.textContent).toContain("该表正被另一个模型使用。请改用新表名，或先删除那个模型（ODS_TARGET_ALREADY_OWNED）");
	expect(host.textContent).toContain("字段结构不兼容，请核对下方声明与实际结构（ODS_EXTRA_COLUMN:remark）");
});
it("lists the views that are rebuilt around a widen", async () => {
	await mount([
		{
			...preparation(),
			action: "MIGRATE",
			changes: [
				{ kind: "WIDEN", field: "change_item", beforeType: "varchar(500)", afterType: "text" },
				{ kind: "REBUILD_VIEW", field: "pm.stg_pm__state_measure", beforeType: null, afterType: null },
			],
		},
	]);
	const items = [...host.querySelectorAll("li")].map((li) => li.textContent);
	expect(items).toContain("change_item：扩大类型容量 varchar(500) → text；历史数据保留");
	expect(items).toContain("视图 pm.stg_pm__state_measure：改字段时先删除，再按原定义、权限和注释重建");
});
