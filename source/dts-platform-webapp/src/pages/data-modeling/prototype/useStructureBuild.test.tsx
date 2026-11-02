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

vi.mock("@/api/modelSpecApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelSpecApi")>()),
	startStructureBuild: mocks.start,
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
	mocks.start.mockResolvedValue({ build: { id: "sb-1", status: "BUILDING" }, targets, replayed: false, waiting: 3 });
	mocks.get.mockResolvedValue({ id: "sb-1", status: "STRUCTURE_READY" });
	mocks.waits.mockResolvedValue([wait("ods", "WAITING"), wait("dim", "WAITING"), wait("dwd", "WAITING")]);

	await act(async () => hook.start());

	expect(mocks.compile).toHaveBeenCalledWith(selection);
	expect(mocks.start).toHaveBeenCalledWith("plan-1", expect.any(String), {
		environment: "dev",
		modelSpecIds: ["ods", "dim", "dwd"],
	});
	expect(container.textContent).toContain("建表中：2 张表，1 张已存在且字段一致，保留原有数据。建好后自动试算。");
	expect(hook.label).toBe("建表中…");

	mocks.waits.mockResolvedValue([
		wait("ods", "STARTED", { candidateId: "c-1" }),
		wait("dim", "STARTED", { candidateId: "c-1" }),
		wait("dwd", "WAITING", { waitingFor: ["ods_patent"] }),
	]);
	await act(async () => vi.advanceTimersByTimeAsync(5000));
	await act(async () => vi.advanceTimersByTimeAsync(0));

	expect(container.textContent).toContain(
		"表已建好（2 张）。2 个模型已开始试算；1 个模型等待 ods_patent 接入数据，数据到了自动试算。",
	);
	expect(mocks.trialStarted).toHaveBeenCalledTimes(1);
	expect(hook.waiting).toBe(1);
});

it("shows existing waits when the dialog opens without treating old trial builds as new", async () => {
	mocks.waits.mockResolvedValue([
		wait("dim", "STARTED", { candidateId: "old" }),
		wait("dwd", "WAITING", { waitingFor: ["ods_b", "ods_a"] }),
		wait("other", "WAITING", { waitingFor: ["ods_x"] }),
	]);
	await mount();

	expect(container.textContent).toBe("1 个模型已开始试算；1 个模型等待 ods_a、ods_b 接入数据，数据到了自动试算。");
	expect(mocks.trialStarted).not.toHaveBeenCalled();
});

it("cancels the waiting models only", async () => {
	mocks.waits.mockResolvedValue([wait("dim", "STARTED", { candidateId: "c" }), wait("dwd", "WAITING")]);
	mocks.cancel.mockResolvedValue({ cancelled: 1 });
	await mount();

	await act(async () => hook.cancelWaiting());

	expect(mocks.cancel).toHaveBeenCalledWith("plan-1", { environment: "dev", modelSpecIds: ["dwd"] });
	expect(hook.waiting).toBe(0);
});

it("keeps the intent key for a retry after a failed request", async () => {
	await mount();
	mocks.start.mockRejectedValueOnce(new Error("network")).mockResolvedValue({ build: null, targets, replayed: true });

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
