// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { CanonicalModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { useStructureBuild } from "./useStructureBuild";

const mocks = vi.hoisted(() => ({ start: vi.fn(), get: vi.fn(), compile: vi.fn() }));

vi.mock("@/api/modelSpecApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelSpecApi")>()),
	startStructureBuild: mocks.start,
	getReleaseCandidate: mocks.get,
}));
vi.mock("./services/compileSelectedModels", () => ({ compileSelectedModels: mocks.compile }));

const selection = [{ id: "dwd", planId: "plan-1" }] as unknown as CanonicalModelSpecView[];
let container: HTMLDivElement;
let root: Root;
let hook: ReturnType<typeof useStructureBuild>;

function Probe() {
	hook = useStructureBuild({ planId: "plan-1", environment: "dev", selection, modelIds: ["ods", "dwd"] });
	return <output>{hook.message}</output>;
}

beforeEach(async () => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	vi.useFakeTimers();
	mocks.start.mockReset();
	mocks.get.mockReset();
	mocks.compile.mockReset().mockResolvedValue(undefined);
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	await act(async () => root.render(<Probe />));
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.useRealTimers();
});

const targets = [
	{ modelSpecId: "ods", modelName: "ods_patent", targetTable: "ods_patent", action: "PREPARE_ODS" },
	{ modelSpecId: "dwd", modelName: "dwd_patent", targetTable: "dwd_patent", action: "CREATE" },
	{ modelSpecId: "dws", modelName: "dws_patent", targetTable: "dws_patent", action: "KEEP" },
];

it("compiles, starts one structure build and follows it until the tables are ready", async () => {
	mocks.start.mockResolvedValue({ build: { id: "sb-1", status: "BUILDING" }, targets, replayed: false });
	mocks.get.mockResolvedValue({ id: "sb-1", status: "STRUCTURE_READY" });

	await act(async () => hook.start());

	expect(mocks.compile).toHaveBeenCalledWith(selection);
	expect(mocks.start).toHaveBeenCalledWith("plan-1", expect.any(String), {
		environment: "dev",
		modelSpecIds: ["ods", "dwd"],
	});
	expect(container.textContent).toContain("建表中：2 张表，1 张已存在且字段一致，保留原有数据");
	expect(hook.label).toBe("建表中…");

	await act(async () => vi.advanceTimersByTimeAsync(5000));

	expect(mocks.get).toHaveBeenCalledWith("plan-1", "sb-1");
	expect(container.textContent).toContain("表已建好（2 张）");
	expect(hook.busy).toBe(false);
});

it("reports that nothing needs building when every table already matches", async () => {
	mocks.start.mockResolvedValue({ build: null, targets: [targets[2]], replayed: false });

	await act(async () => hook.start());

	expect(container.textContent).toContain("无需建表");
	expect(mocks.get).not.toHaveBeenCalled();
});

it("keeps the intent key for a retry after a failed request", async () => {
	mocks.start.mockRejectedValueOnce(new Error("network")).mockResolvedValue({ build: null, targets, replayed: true });

	await act(async () => hook.start());
	expect(hook.failure).not.toBe("");
	await act(async () => hook.start());

	expect(mocks.start.mock.calls[0][1]).toBe(mocks.start.mock.calls[1][1]);
});
