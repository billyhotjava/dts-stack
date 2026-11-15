// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type {
	DefinitionCommandResult,
	DefinitionPublicationFact,
	DefinitionPublicationPage,
	DefinitionPublicationVersion,
} from "@/api/modelDefinitionPublicationApi";
import { ModelDefinitionPublicationPanel } from "./ModelDefinitionPublicationPanel";

const api = vi.hoisted(() => ({
	fact: vi.fn(),
	history: vi.fn(),
	rules: vi.fn(),
	publish: vi.fn(),
	withdraw: vi.fn(),
	key: vi.fn(),
}));
vi.mock("@/api/modelDefinitionPublicationApi", () => ({
	getDefinitionPublication: api.fact,
	getDefinitionPublications: api.history,
	getDefinitionRules: api.rules,
	publishDefinition: api.publish,
	withdrawDefinition: api.withdraw,
}));
vi.mock("./modelingIdempotency", () => ({ newModelingIdempotencyKey: api.key }));
vi.mock("@/components/table", () => ({
	CompactTable: ({
		columns,
		dataSource,
	}: {
		columns: { key: string; render: (value: undefined, row: DefinitionPublicationVersion) => ReactNode }[];
		dataSource: DefinitionPublicationVersion[];
	}) => (
		<table>
			<tbody>
				{dataSource.map((row) => (
					<tr key={row.publication.id}>
						{columns.map((column) => (
							<td key={column.key}>{column.render(undefined, row)}</td>
						))}
					</tr>
				))}
			</tbody>
		</table>
	),
}));
const time = "2026-11-16T00:00:00Z";
const version = (revision: number, withdrawn = false): DefinitionPublicationVersion => ({
	publication: {
		id: `pub-${revision}`,
		model: { modelSpecId: "model-a", revision, checksum: String(revision).repeat(64) },
		actorId: "author",
		comment: `版本${revision}`,
		publishedAt: time,
	},
	withdrawn,
	withdrawnAt: withdrawn ? time : null,
	canWithdraw: !withdrawn,
});
const fact = (changes: Partial<DefinitionPublicationFact> = {}): DefinitionPublicationFact => ({
	schemaVersion: 1,
	owner: "MODELING_DEFINITION",
	modelSpecId: "model-a",
	state: "PUBLISHED",
	savedDefinition: { modelSpecId: "model-a", revision: 4, checksum: "4".repeat(64) },
	lastEventId: "event-3",
	currentPublication: version(3).publication,
	canPublish: true,
	canWithdraw: true,
	observedAt: time,
	...changes,
});
const page = (content = [version(3), version(2)], next: string | null = null): DefinitionPublicationPage => ({
	modelSpecId: "model-a",
	content,
	nextBeforePublicationId: next,
	observedAt: time,
});
const committed = (changes: Partial<DefinitionPublicationFact> = {}, replayed = false): DefinitionCommandResult => ({
	command: {
		id: "publish-4",
		action: "PUBLISH",
		publicationId: "pub-4",
		definition: { modelSpecId: "model-a", revision: 4, checksum: "4".repeat(64) },
		headAfterId: "pub-4",
		actorId: "author",
		comment: "",
		createdAt: time,
	},
	currentFact: fact({
		lastEventId: "publish-4",
		currentPublication: version(4).publication,
		canPublish: false,
		...changes,
	}),
	replayed,
});
const failure = (status: number, code = "MODEL_DEFINITION_EVENT_CONFLICT") => ({
	response: { status, data: { code, message: "请核对当前定义版本" } },
});
const deferred = <T,>() => {
	let resolve!: (value: T) => void;
	const promise = new Promise<T>((done) => {
		resolve = done;
	});
	return { promise, resolve };
};
let host: HTMLDivElement, root: Root;
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	vi.resetAllMocks();
	host = document.createElement("div");
	document.body.appendChild(host);
	root = createRoot(host);
	api.fact.mockResolvedValue(fact());
	api.history.mockResolvedValue(page());
	api.publish.mockResolvedValue(committed());
	api.key.mockReturnValueOnce("request-1").mockReturnValue("request-2");
	api.rules.mockResolvedValue({
		scope: "DEFINITION_RULES",
		rules: {
			modelSpecId: "model-a",
			revision: 4,
			checksum: "4".repeat(64),
			stage: "DESIGNED",
			status: "READY",
			blockers: [],
		},
	});
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});
const render = async (modelId = "model-a", readOnly = false, onOpenRevision = vi.fn()) =>
	act(async () =>
		root.render(
			<ModelDefinitionPublicationPanel modelId={modelId} readOnly={readOnly} onOpenRevision={onOpenRevision} />,
		),
	);
const button = (text: string) => {
	const found = Array.from(host.querySelectorAll("button")).find((item) => item.textContent === text);
	if (!found) throw new Error(`Missing button: ${text}`);
	return found;
};
const click = async (text: string) => act(async () => button(text).click());
const comment = async (text: string) =>
	act(async () => {
		const input = host.querySelector("textarea");
		if (!input) throw new Error("Missing comment");
		Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set?.call(input, text);
		input.dispatchEvent(new Event("input", { bubbles: true }));
	});

it("shows saved and published definitions independently without starting a command or rule check", async () => {
	await render();
	expect(host.textContent).toContain("已保存设计：r4");
	expect(host.textContent).toContain("当前选中定义：r3");
	expect(api.publish).not.toHaveBeenCalled();
	expect(api.withdraw).not.toHaveBeenCalled();
	expect(api.rules).not.toHaveBeenCalled();
});
it("submits the exact saved revision checksum event pin and user comment", async () => {
	await render();
	await comment("字段口径已核对");
	api.fact.mockResolvedValue(committed().currentFact);
	api.history.mockResolvedValue(page([version(4), version(3)]));
	await click("发布已保存设计 r4");
	expect(api.publish).toHaveBeenCalledWith("model-a", {
		revision: 4,
		checksum: "4".repeat(64),
		expectedEventId: "event-3",
		idempotencyKey: "request-1",
		comment: "字段口径已核对",
	});
	expect(host.textContent).toContain("已发布设计 r4。");
	expect(host.textContent).toContain("当前选中定义：r4");
});
it("retains the original request after an uncertain result even when newer facts arrive", async () => {
	api.publish
		.mockRejectedValueOnce(new Error("network lost"))
		.mockResolvedValueOnce({ ...committed(), replayed: true });
	await render();
	await comment("保留原说明");
	await click("发布已保存设计 r4");
	expect(host.textContent).toContain("定义操作结果待确认");
	expect(host.querySelector("textarea")?.disabled).toBe(true);
	const newer = fact({
		savedDefinition: { modelSpecId: "model-a", revision: 5, checksum: "5".repeat(64) },
		lastEventId: "event-5",
	});
	api.fact.mockResolvedValue(newer);
	await click("重新读取状态");
	expect(button("发布已保存设计 r5").disabled).toBe(true);
	await click("重试原定义请求");
	expect(api.publish.mock.calls[1]).toEqual(api.publish.mock.calls[0]);
	expect(api.key).toHaveBeenCalledTimes(1);
	expect(host.textContent).toContain("原发布请求已确认");
});
it("a replay receipt never claims that a withdrawn publication became active again", async () => {
	api.publish
		.mockRejectedValueOnce(new Error("network lost"))
		.mockResolvedValueOnce(committed({ state: "WITHDRAWN", currentPublication: null, canPublish: true }, true));
	await render();
	await click("发布已保存设计 r4");
	api.fact.mockResolvedValue(committed({ state: "WITHDRAWN", currentPublication: null, canPublish: true }).currentFact);
	await click("重试原定义请求");
	expect(host.textContent).toContain("原发布请求已确认");
	expect(host.textContent).toContain("选中版本已撤回");
	expect(host.textContent).not.toContain("已发布设计 r4。");
});
it("a refresh failure cannot turn a committed publication into a failed command", async () => {
	await render();
	api.fact.mockRejectedValue(failure(503));
	api.history.mockRejectedValue(failure(503));
	await click("发布已保存设计 r4");
	expect(host.textContent).toContain("已发布设计 r4。");
	expect(host.textContent).toContain("定义发布记录读取失败");
	expect(host.textContent).toContain("当前选中定义：r4");
	expect(host.textContent).not.toContain("定义操作未提交");
});
it("a conflict keeps the comment and requires a new explicit request using refreshed pins", async () => {
	await render();
	await comment("仍需保留的说明");
	api.publish.mockRejectedValueOnce(failure(409)).mockResolvedValueOnce(committed());
	api.fact.mockResolvedValue(
		fact({
			savedDefinition: { modelSpecId: "model-a", revision: 5, checksum: "5".repeat(64) },
			lastEventId: "new-head",
		}),
	);
	await click("发布已保存设计 r4");
	expect(api.publish).toHaveBeenCalledTimes(1);
	expect(host.querySelector("textarea")?.value).toBe("仍需保留的说明");
	await click("发布已保存设计 r5");
	expect(api.publish.mock.calls[1][1]).toMatchObject({
		revision: 5,
		expectedEventId: "new-head",
		idempotencyKey: "request-2",
		comment: "仍需保留的说明",
	});
});
it("withdraws an older selectable publication even when no head is currently selected", async () => {
	api.fact.mockResolvedValue(
		fact({ state: "WITHDRAWN", currentPublication: null, lastEventId: "withdraw-3", canWithdraw: false }),
	);
	api.history.mockResolvedValue(page([version(2)]));
	const result = committed({ state: "WITHDRAWN", currentPublication: null, lastEventId: "withdraw-2" });
	result.command = {
		...result.command,
		action: "WITHDRAW",
		publicationId: "pub-2",
		definition: version(2).publication.model,
	};
	api.withdraw.mockResolvedValue(result);
	await render();
	await comment("停用旧版本");
	await click("撤回 r2");
	expect(api.withdraw).toHaveBeenCalledWith("model-a", "pub-2", {
		expectedEventId: "withdraw-3",
		idempotencyKey: "request-1",
		comment: "停用旧版本",
	});
	expect(host.textContent).toContain("已撤回设计 r2 的发布记录");
});
it("server permissions and a historical read-only view both keep commands unavailable", async () => {
	api.fact.mockResolvedValue(fact({ canPublish: false, canWithdraw: false }));
	api.history.mockResolvedValue(page([{ ...version(3), canWithdraw: false }]));
	await render();
	expect(button("发布已保存设计 r4").disabled).toBe(true);
	expect(button("撤回 r3").disabled).toBe(true);
	api.fact.mockResolvedValue(fact());
	api.history.mockResolvedValue(page());
	await render("model-b", true);
	expect(button("发布已保存设计 r4").disabled).toBe(true);
	expect(button("撤回 r3").disabled).toBe(true);
	expect(host.textContent).toContain("当前为历史修订视图");
	expect(api.publish).not.toHaveBeenCalled();
	expect(api.withdraw).not.toHaveBeenCalled();
});
it("a denied fact read cannot be undone by a late successful history response", async () => {
	const late = deferred<DefinitionPublicationPage>();
	api.fact.mockRejectedValue(failure(403));
	api.history.mockReturnValue(late.promise);
	await render();
	await act(async () => late.resolve(page([version(99)])));
	expect(host.textContent).toContain("定义发布状态读取失败");
	expect(host.textContent).not.toContain("r99 · 查看设计");
	expect(host.textContent).not.toContain("尚无独立定义发布记录");
});
it("ignores stale model responses after switching to another model", async () => {
	const late = deferred<DefinitionPublicationFact>();
	api.fact.mockImplementation((id: string) =>
		id === "model-a"
			? late.promise
			: Promise.resolve(
					fact({
						modelSpecId: "model-b",
						savedDefinition: { modelSpecId: "model-b", revision: 9, checksum: "9".repeat(64) },
					}),
				),
	);
	await render();
	await render("model-b");
	await act(async () =>
		late.resolve(fact({ savedDefinition: { modelSpecId: "model-a", revision: 99, checksum: "9".repeat(64) } })),
	);
	expect(host.textContent).toContain("已保存设计：r9");
	expect(host.textContent).not.toContain("已保存设计：r99");
});
it("checks only definition rules on demand and never treats an old revision check as current", async () => {
	await render();
	await click("检查定义规则");
	expect(api.rules).toHaveBeenCalledWith("model-a");
	expect(host.textContent).toContain("定义规则检查通过");
	api.fact.mockResolvedValue(
		fact({ savedDefinition: { modelSpecId: "model-a", revision: 5, checksum: "5".repeat(64) } }),
	);
	await click("重新读取状态");
	expect(host.textContent).not.toContain("定义规则检查通过");
	expect(host.textContent).toContain("规则结果对应其他已保存修订");
	expect(api.publish).not.toHaveBeenCalled();
});
it("a history query failure does not prevent a valid definition command", async () => {
	api.history.mockRejectedValue(failure(503));
	await render();
	expect(host.textContent).toContain("定义发布记录读取失败");
	expect(button("发布已保存设计 r4").disabled).toBe(false);
	await click("发布已保存设计 r4");
	expect(api.publish).toHaveBeenCalledTimes(1);
});
it("keeps an opaque cursor available when historical permissions leave an empty batch", async () => {
	api.history.mockResolvedValueOnce(page([], "hidden-page")).mockResolvedValueOnce(page([version(2)]));
	await render();
	expect(host.textContent).toContain("本批暂无可查看");
	await click("查看更早发布记录");
	expect(api.history).toHaveBeenLastCalledWith("model-a", "hidden-page");
});
it("recovers the readable facts after a command permission rejection", async () => {
	await render();
	api.publish.mockRejectedValue(failure(403));
	api.fact.mockResolvedValue(fact({ canPublish: false }));
	await click("发布已保存设计 r4");
	expect(host.textContent).toContain("定义操作未提交");
	expect(host.textContent).toContain("当前选中定义：r3");
	expect(button("发布已保存设计 r4").disabled).toBe(true);
	expect(button("重新读取状态").disabled).toBe(false);
});
it("uses one logical request while a double click is still in flight", async () => {
	const late = deferred<DefinitionCommandResult>();
	api.publish.mockReturnValue(late.promise);
	await render();
	await act(async () => {
		button("发布已保存设计 r4").click();
		button("发布已保存设计 r4").click();
	});
	expect(api.publish).toHaveBeenCalledTimes(1);
	expect(api.key).toHaveBeenCalledTimes(1);
	await act(async () => late.resolve(committed()));
});
it("a rule permission failure leaves the independent publication facts readable", async () => {
	api.rules.mockRejectedValue(failure(403));
	await render();
	await click("检查定义规则");
	expect(host.textContent).toContain("定义规则检查失败");
	expect(host.textContent).toContain("当前选中定义：r3");
});
it("opens an explicitly pinned published design and does not turn a missing fact into an empty success", async () => {
	const open = vi.fn();
	await render("model-a", false, open);
	await click("r2 · 查看设计");
	expect(open).toHaveBeenCalledWith(2);
	api.fact.mockRejectedValue(failure(404));
	await click("重新读取状态");
	expect(host.textContent).toContain("定义发布状态读取失败");
	expect(host.textContent).not.toContain("尚无独立定义发布记录");
	expect(button("重新读取状态").disabled).toBe(false);
});
