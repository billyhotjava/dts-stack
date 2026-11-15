// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { CanonicalModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { describeBuildWaits, useStructureBuild } from "./useStructureBuild";

const mocks = vi.hoisted(() => ({
	start: vi.fn(),
	get: vi.fn(),
	compile: vi.fn(),
	waits: vi.fn(),
	cancel: vi.fn(),
	trialStarted: vi.fn(),
}));

vi.mock("@/api/modelReleaseProgressApi", () => ({ startReleaseProgressBuild: mocks.start }));
vi.mock("@/api/modelSpecApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelSpecApi")>()),
	startStructureBuild: vi.fn(() => {
		throw new Error("Legacy structure endpoint must not be called");
	}),
	getReleaseCandidate: mocks.get,
	listBuildWaits: mocks.waits,
	cancelBuildWaits: mocks.cancel,
}));
vi.mock("./services/compileSelectedModels", () => ({ compileSelectedModels: mocks.compile }));

const selection = [
	{ id: "dim", name: "dim_patent_type", planId: "plan-1" },
	{ id: "dwd", name: "dwd_patent", planId: "plan-1" },
] as unknown as CanonicalModelSpecView[];
let container: HTMLDivElement;
let root: Root;
let hook: ReturnType<typeof useStructureBuild>;

function Probe() {
	hook = useStructureBuild({
		planId: "plan-1",
		environment: "dev",
		selection,
		modelIds: ["ods", "dim", "dwd"],
		onTrialStarted: mocks.trialStarted,
	});
	return <output>{hook.message}</output>;
}

const wait = (modelSpecId: string, status: string, extra: Record<string, unknown> = {}) => ({
	modelSpecId,
	status,
	waitingFor: [],
	candidateId: null,
	outcomeCode: null,
	outcomeMessage: null,
	updatedAt: null,
	...extra,
});

async function mount() {
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	await act(async () => root.render(<Probe />));
	await act(async () => vi.advanceTimersByTimeAsync(0));
}

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	vi.useFakeTimers();
	for (const mock of Object.values(mocks)) mock.mockReset();
	mocks.compile.mockResolvedValue(undefined);
	mocks.waits.mockResolvedValue([]);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.useRealTimers();
});

const targets = [
	{ modelSpecId: "ods", modelName: "ods_patent", targetTable: "ods_patent", action: "PREPARE_ODS" },
	{ modelSpecId: "dwd", modelName: "dwd_patent", targetTable: "dwd_patent", action: "CREATE" },
	{ modelSpecId: "dim", modelName: "dim_patent_type", targetTable: "dim_patent_type", action: "KEEP" },
];

it("builds the tables, then shows which models started and which ODS table the others wait for", async () => {
	await mount();
	mocks.start.mockResolvedValue({
		started: true,
		structureBuild: { build: { id: "sb-1", status: "BUILDING" }, targets, replayed: false, waiting: 3 },
		progress: { summary: "正在建表并等待试算" },
	});
	mocks.get.mockResolvedValue({ id: "sb-1", status: "STRUCTURE_READY" });
	mocks.waits.mockResolvedValue([wait("ods", "WAITING"), wait("dim", "WAITING"), wait("dwd", "WAITING")]);

	await act(async () => hook.start());

	expect(mocks.compile).toHaveBeenCalledWith(selection);
	expect(mocks.start).toHaveBeenCalledWith("plan-1", expect.any(String), {
		environment: "dev",
		modelSpecIds: ["ods", "dim", "dwd"],
	});
	expect(container.textContent).toContain("建表中：2 张表，1 张已存在且字段一致，保留原有数据。数据运行需要单独发起。");
	expect(hook.label).toBe("建表中…");

	mocks.waits.mockResolvedValue([
		wait("ods", "STARTED", { candidateId: "c-1" }),
		wait("dim", "STARTED", { candidateId: "c-1" }),
		wait("dwd", "WAITING", { waitingFor: ["ods_patent"] }),
	]);
	await act(async () => vi.advanceTimersByTimeAsync(5000));
	await act(async () => vi.advanceTimersByTimeAsync(0));

	expect(container.textContent).toContain(
		"表已建好（2 张）。2 个模型已开始试算；1 个模型等待 ods_patent 接入数据，接入后需单独发起数据运行。",
	);
	expect(mocks.trialStarted).toHaveBeenCalledTimes(2);
	expect(hook.waiting).toBe(1);
});

it("shows existing waits when the dialog opens without treating old trial builds as new", async () => {
	mocks.waits.mockResolvedValue([
		wait("dim", "STARTED", { candidateId: "old" }),
		wait("dwd", "WAITING", { waitingFor: ["ods_b", "ods_a"] }),
		wait("other", "WAITING", { waitingFor: ["ods_x"] }),
	]);
	await mount();

	expect(container.textContent).toBe(
		"1 个模型已开始试算；1 个模型等待 ods_a、ods_b 接入数据，接入后需单独发起数据运行。",
	);
	expect(mocks.trialStarted).not.toHaveBeenCalled();
});

it("cancels the waiting models only", async () => {
	mocks.waits.mockResolvedValue([wait("dim", "STARTED", { candidateId: "c" }), wait("dwd", "WAITING")]);
	mocks.cancel.mockResolvedValue({ cancelled: 1 });
	await mount();

	mocks.waits.mockResolvedValue([wait("dim", "STARTED", { candidateId: "c" }), wait("dwd", "CANCELLED")]);
	await act(async () => hook.cancelWaiting());
	await act(async () => vi.advanceTimersByTimeAsync(0));

	expect(mocks.cancel).toHaveBeenCalledWith("plan-1", { environment: "dev", modelSpecIds: ["dwd"] });
	expect(hook.waiting).toBe(0);
});

it("keeps the intent key for a retry after a failed request", async () => {
	await mount();
	mocks.start.mockRejectedValueOnce(new Error("network")).mockResolvedValue({
		started: true,
		structureBuild: { build: null, targets, replayed: true },
		progress: { summary: "等待试算" },
	});

	await act(async () => hook.start());
	expect(hook.failure).not.toBe("");
	await act(async () => hook.start());

	expect(mocks.start.mock.calls[0][1]).toBe(mocks.start.mock.calls[1][1]);
});

it("lists the models that could not start automatically with the reason", () => {
	const described = describeBuildWaits(
		[wait("dwd", "DROPPED", { outcomeMessage: "模型在等待期间被修改，请重新构建" }) as never],
		new Map([["dwd", "dwd_patent"]]),
	);
	expect(described.dropped).toEqual(["dwd_patent：模型在等待期间被修改，请重新构建"]);
	expect(described.summary).toBe("");
});

it("uses the coordinated build flow to replace an obsolete failed release before building tables", async () => {
	await mount();
	mocks.start.mockResolvedValue({
		started: true,
		structureBuild: { build: null, targets, replayed: false, waiting: 3 },
		progress: { summary: "等待 ods_patent 接入数据" },
	});

	await act(async () => hook.start());

	expect(mocks.start).toHaveBeenCalledOnce();
	expect(hook.failure).toBe("");
	expect(hook.state).toBe("kept");
	expect(mocks.trialStarted).toHaveBeenCalledOnce();
});

it("shows the server progress when a replay or an active trial leaves nothing new to build", async () => {
	await mount();
	mocks.start.mockResolvedValue({
		started: false,
		structureBuild: null,
		progress: { summary: "试算中 2 个。建表和试算完成后自动刷新" },
	});

	await act(async () => hook.start());

	expect(hook.failure).toBe("");
	expect(container.textContent).toContain("试算中 2 个");
	expect(container.textContent).not.toContain("表都已存在");
	expect(mocks.trialStarted).toHaveBeenCalledOnce();
});

it("keeps a scope conflict visible without cancelling releases from the browser", async () => {
	await mount();
	mocks.start.mockRejectedValue(new Error("发布单还包含未选中的模型：other。请一起选中"));

	await act(async () => hook.start());

	expect(hook.failure).toContain("未选中的模型：other");
	expect(hook.state).toBe("idle");
	expect(mocks.trialStarted).not.toHaveBeenCalled();
});

it.each([0, 1])("keeps actual wait states after cancelling %s of two waiting models", async (cancelled) => {
	mocks.waits.mockResolvedValue([wait("dim", "WAITING"), wait("dwd", "WAITING")]);
	mocks.cancel.mockResolvedValue({ cancelled });
	await mount();

	mocks.waits.mockResolvedValue([
		wait("dim", "STARTED", { candidateId: "started" }),
		wait("dwd", cancelled ? "CANCELLED" : "WAITING"),
	]);
	await act(async () => hook.cancelWaiting());

	// A successful request does not imply every local WAITING row was cancelled.
	expect(hook.waiting).toBe(2);
	expect(container.textContent).toContain("已取消 " + cancelled + " 个模型的等待");
	expect(container.textContent).toContain("其余模型状态已变化");
	await act(async () => vi.advanceTimersByTimeAsync(0));

	expect(hook.waiting).toBe(cancelled ? 0 : 1);
	expect(container.textContent).toContain("1 个模型已开始试算");
	expect(mocks.waits).toHaveBeenCalledTimes(2);
});
