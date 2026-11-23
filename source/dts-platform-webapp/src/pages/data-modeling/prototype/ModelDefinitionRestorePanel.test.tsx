// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelDefinitionRestorePanel } from "./ModelDefinitionRestorePanel";

const api = vi.hoisted(() => ({ current: vi.fn(), restore: vi.fn(), source: vi.fn() }));
vi.mock("@/api/modelSpecApi", () => ({ getModelSpec: api.current }));
vi.mock("@/api/modelDefinitionRestoreApi", () => ({
	restoreModelDefinition: api.restore,
	getModelDefinitionRestoreSource: api.source,
}));
const source = { revision: 1, checksum: "1".repeat(64), status: "DRAFT", savedAt: "2026-11-16T00:00:00Z" };
const current = (revision = 3, status = "DRAFT") =>
	({
		id: "model-a",
		revision,
		checksum: String(revision).repeat(64),
		status,
	}) as ModelSpecView;
const provenance = () => ({
	modelSpecId: "model-a",
	revision: 4,
	checksum: "4".repeat(64),
	sourceRevision: 1,
	sourceChecksum: "1".repeat(64),
	actorId: "author",
	comment: "核对后恢复",
	createdAt: "2026-11-16T00:00:00Z",
});
const failure = (status: number) => ({ response: { status, data: { code: "MODEL_DEFINITION_RESTORE_CONFLICT" } } });
const deferred = <T,>() => {
	let resolve!: (value: T) => void;
	const promise = new Promise<T>((done) => {
		resolve = done;
	});
	return { promise, resolve };
};
let host: HTMLDivElement, root: Root;
const onCreated = vi.fn(),
	onBack = vi.fn(),
	onOpenRevision = vi.fn(),
	onOpenCurrent = vi.fn();
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	vi.resetAllMocks();
	host = document.createElement("div");
	document.body.appendChild(host);
	root = createRoot(host);
	api.current.mockResolvedValue(current());
	api.restore.mockResolvedValue({ modelSpec: current(4), restoredFrom: provenance() });
	api.source.mockResolvedValue(provenance());
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});
const render = async (blockedReason?: string, id = "model-a") =>
	act(async () =>
		root.render(
			<ModelDefinitionRestorePanel
				key={id}
				modelId={id}
				source={source}
				blockedReason={blockedReason}
				onCreated={onCreated}
				onBack={onBack}
				onOpenRevision={onOpenRevision}
				onOpenCurrent={onOpenCurrent}
			/>,
		),
	);
const button = (name: string) => {
	const item = Array.from(host.querySelectorAll("button")).find((x) => x.textContent === name);
	if (!item) throw new Error(`Missing button: ${name}`);
	return item;
};
const click = async (name: string) => act(async () => button(name).click());
const comment = async (text: string) =>
	act(async () => {
		const input = host.querySelector("textarea");
		if (!input) throw new Error("Missing comment");
		Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set?.call(input, text);
		input.dispatchEvent(new Event("input", { bubbles: true }));
	});

it("reads current pins without writing and clearly scopes the copied definition", async () => {
	await render();
	expect(api.current).toHaveBeenCalledWith("model-a");
	expect(api.restore).not.toHaveBeenCalled();
	expect(host.textContent).toContain("来源设计：V1");
	expect(host.textContent).toContain("当前设计：V3");
	expect(host.textContent).toContain("加工配置、来源映射和项目文件需另行确认");
});
it("creates a new draft from the exact selected source and observed current pins", async () => {
	await render();
	await comment("核对后恢复");
	await click("确认创建新草稿");
	expect(api.restore).toHaveBeenCalledWith("model-a", 1, {
		sourceChecksum: "1".repeat(64),
		expectedRevision: 3,
		expectedChecksum: "3".repeat(64),
		comment: "核对后恢复",
	});
	expect(onCreated).toHaveBeenCalledTimes(1);
	expect(host.textContent).toContain("已创建草稿 V4，来源 V1");
	expect(onOpenCurrent).not.toHaveBeenCalled();
	await click("打开当前设计");
	expect(onOpenCurrent).toHaveBeenCalledTimes(1);
	await click("查看新建版本 V4");
	expect(onOpenRevision).toHaveBeenCalledWith(4);
});
it("blocks a write while there are unsaved local changes", async () => {
	await render("请先保存或放弃工作台中尚未保存的修改。");
	expect(button("确认创建新草稿").disabled).toBe(true);
	expect(host.textContent).toContain("请先保存或放弃");
	expect(api.restore).not.toHaveBeenCalled();
});
it("does not offer unsupported definition states as restoreable current heads", async () => {
	api.current.mockResolvedValue(current(3, "UNSUPPORTED"));
	await render();
	expect(button("确认创建新草稿").disabled).toBe(true);
	expect(host.textContent).toContain("当前设计状态暂不支持");
});
it("preserves source and comment on conflict and requires another explicit action", async () => {
	await render();
	await comment("保留说明");
	api.restore.mockRejectedValueOnce(failure(409));
	api.current.mockResolvedValue(current(5));
	await click("确认创建新草稿");
	expect(api.restore).toHaveBeenCalledTimes(1);
	expect(host.querySelector("textarea")?.value).toBe("保留说明");
	expect(host.textContent).toContain("来源设计：V1");
	expect(host.textContent).toContain("当前设计：V5");
	await click("确认创建新草稿");
	expect(api.restore.mock.calls[1][2]).toMatchObject({
		expectedRevision: 5,
		expectedChecksum: "5".repeat(64),
		comment: "保留说明",
	});
});
it("keeps original expected pins after an uncertain POST and only reads to verify", async () => {
	api.restore.mockRejectedValue(new Error("network lost"));
	await render();
	await comment("保留说明");
	await click("确认创建新草稿");
	expect(host.textContent).toContain("创建结果待确认");
	expect(button("确认创建新草稿").disabled).toBe(true);
	expect(host.querySelector("textarea")?.disabled).toBe(true);
	api.current.mockResolvedValue(current(8));
	await click("核对创建结果");
	expect(api.source).toHaveBeenCalledWith("model-a", 4);
	expect(api.restore).toHaveBeenCalledTimes(1);
	expect(host.textContent).toContain("已读取到 V4 的恢复记录，来源 V1");
	expect(host.textContent).not.toContain("已创建草稿 V4");
	expect(onCreated).not.toHaveBeenCalled();
});
it("an absent or unreadable target after uncertainty is not a successful empty verification", async () => {
	api.restore.mockRejectedValue(failure(503));
	api.source.mockRejectedValue(failure(404));
	await render();
	await click("确认创建新草稿");
	await click("核对创建结果");
	expect(host.textContent).toContain("目标版本不存在或不可访问");
	expect(host.textContent).toContain("创建结果待确认");
	expect(onCreated).not.toHaveBeenCalled();
	expect(api.restore).toHaveBeenCalledTimes(1);
});
it("a readable ordinary revision does not prove that the restore request committed", async () => {
	api.restore.mockRejectedValue(new Error("lost"));
	api.source.mockResolvedValue(null);
	await render();
	await click("确认创建新草稿");
	await click("核对创建结果");
	expect(host.textContent).toContain("该版本没有独立的恢复来源记录");
	expect(host.textContent).toContain("创建结果待确认");
});
it("a different recorded source never confirms the original request", async () => {
	api.restore.mockRejectedValue(new Error("lost"));
	api.source.mockResolvedValue({ ...provenance(), sourceRevision: 2, sourceChecksum: "2".repeat(64) });
	await render();
	await click("确认创建新草稿");
	await click("核对创建结果");
	expect(host.textContent).toContain("记录的来源与本次选择不同");
	expect(host.textContent).not.toContain("已创建草稿");
});
it("a denied read removes the old current head and leaves writing unavailable", async () => {
	await render();
	api.current.mockRejectedValue(failure(403));
	await click("重新读取当前设计");
	expect(host.textContent).not.toContain("当前设计：V3");
	expect(button("确认创建新草稿").disabled).toBe(true);
	expect(host.textContent).toContain("当前账号无权访问");
});
it("ignores an old model's late POST receipt without changing the new model", async () => {
	const late = deferred<{ modelSpec: ModelSpecView; restoredFrom: ReturnType<typeof provenance> }>();
	api.restore.mockReturnValue(late.promise);
	await render();
	await click("确认创建新草稿");
	await render(undefined, "model-b");
	await act(async () => late.resolve({ modelSpec: current(4), restoredFrom: provenance() }));
	expect(host.textContent).not.toContain("已创建草稿 V4");
	expect(onCreated).not.toHaveBeenCalled();
});
it("prevents two synchronous clicks from dispatching two POST commands", async () => {
	const late = deferred<{ modelSpec: ModelSpecView; restoredFrom: ReturnType<typeof provenance> }>();
	api.restore.mockReturnValue(late.promise);
	await render();
	await act(async () => {
		button("确认创建新草稿").click();
		button("确认创建新草稿").click();
	});
	expect(api.restore).toHaveBeenCalledTimes(1);
	await act(async () => late.resolve({ modelSpec: current(4), restoredFrom: provenance() }));
});
