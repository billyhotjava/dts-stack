// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from "vitest";
import { compileModelLifecycle, getModelLifecycle, getModelSpec } from "@/api/modelSpecApi";
import type { CanonicalModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { compileSelectedModels } from "./compileSelectedModels";

vi.mock("@/api/modelSpecApi", () => ({
    compileModelLifecycle: vi.fn(), getModelLifecycle: vi.fn(), getModelSpec: vi.fn(), listModelSpecs: vi.fn(),
}));
const model = (id: string) => ({ id, name: `model_${id}`, compatibilityMode: "CANONICAL", contractVersion: 2 }) as CanonicalModelSpecView;

beforeEach(() => {
    vi.resetAllMocks();
    vi.mocked(getModelLifecycle).mockResolvedValue({ implementation: { id: "implementation" } } as any);
    vi.mocked(compileModelLifecycle).mockResolvedValue({} as any);
});

describe("batch model compilation", () => {
    it("names a failed upstream model and explains conflicts without exposing database details", async () => {
        vi.mocked(getModelSpec).mockResolvedValue(model("upstream"));
        vi.mocked(compileModelLifecycle).mockRejectedValue({ response: { status: 409, data: {
            detail: "deadlock detected on private_schema.secret_table", requestId: "req-batch-134",
        } } });
        await expect(compileSelectedModels([model("selected")], ["upstream"])).rejects.toThrow(/model_upstream.*并发冲突.*req-batch-134/);
    });

    it("waits for in-flight models before rejecting and does not start the next batch", async () => {
        let finish!: () => void;
        let settled = false;
        vi.mocked(compileModelLifecycle).mockImplementation(async m => {
            if (m.id === "0") throw new Error("缺少加工配置");
            if (m.id === "1") await new Promise<void>(resolve => { finish = resolve; });
            return {} as any;
        });
        const pending = compileSelectedModels(Array.from({ length: 6 }, (_, i) => model(String(i))));
        const outcome = pending.catch(error => { settled = true; return error; });
        await vi.waitFor(() => expect(finish).toBeTypeOf("function"));
        await new Promise(resolve => setTimeout(resolve, 10));
        const rejectedBeforeOtherRequestsFinished = settled;
        finish();
        const failure = await outcome;
        expect(rejectedBeforeOtherRequestsFinished).toBe(false);
        expect(failure.message).toContain("model_0");
        expect(compileModelLifecycle).toHaveBeenCalledTimes(5);
    });

    it("compiles the complete dependency scope in bounded batches", async () => {
        const models = Array.from({ length: 10 }, (_, i) => model(String(i)));
        await compileSelectedModels(models);
        expect(compileModelLifecycle).toHaveBeenCalledTimes(10);
    });

});
