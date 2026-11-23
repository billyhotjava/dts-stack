// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";

const api = vi.hoisted(() => ({ read: vi.fn() }));
vi.mock("@/api/modelOdsConsumptionApi", () => ({ getModelOdsConsumption: api.read }));
vi.mock("react-router", () => ({ useNavigate: () => vi.fn() }));
vi.mock("./ModelOdsDraftEntry", () => ({ ModelOdsDraftEntry: () => <span>来源草稿入口</span> }));
vi.mock("@/components/table", () => ({
	CompactTable: ({ dataSource }: { dataSource: unknown[] }) => <div>{JSON.stringify(dataSource)}</div>,
}));
import { ModelOdsConsumptionPanel } from "./ModelOdsConsumptionPanel";

let root: Root;
let container: HTMLDivElement;
const model = (revision: number) =>
	({
		id: "ods-1",
		revision,
		checksum: String(revision).repeat(64),
		modelType: "SOURCE",
		layer: "ODS",
		status: "DRAFT",
		name: "付款来源",
	}) as ModelSpecView;
const page = (next: string | null, revision = 2) => ({
	sourceModelSpecId: "ods-1",
	sourceRevision: revision,
	sourceChecksum: String(revision).repeat(64),
	scope: "VISIBLE_CURRENT_MODELS",
	content: [
		{
			modelSpecId: "consumer-1",
			revision: 3,
			checksum: "b".repeat(64),
			name: "付款明细",
			layer: "DWD",
			logicalReference: true,
			implementationReference: false,
		},
	],
	inspectedVisibleModels: 100,
	nextAfterModelId: next,
	observedAt: "2026-11-17T00:00:00Z",
});
beforeEach(() => {
	vi.resetAllMocks();
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	api.read.mockResolvedValue(page("after-100"));
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});
const button = (text: string) =>
	[...container.querySelectorAll("button")].find((item) => item.textContent?.includes(text)) as HTMLButtonElement;
async function mount(revision = 2) {
	await act(async () => root.render(<ModelOdsConsumptionPanel model={model(revision)} />));
}

it("shows consumption only after a read and never presents a partial window as a global unused count", async () => {
	await mount();
	expect(api.read).not.toHaveBeenCalled();
	await act(async () => button("读取可见消费关系").click());
	expect(container.textContent).toContain("100 个当前可见模型");
	expect(container.textContent).toContain("仍有未检查范围");
	expect(container.textContent).toContain("引用记录不代表已部署或已运行");
	api.read.mockResolvedValueOnce({ ...page(null), content: [] });
	await act(async () => button("继续检查可见范围").click());
	expect(api.read.mock.calls[1][1].afterModelId).toBe("after-100");
	expect(container.textContent).toContain("200 个当前可见模型");
	expect(container.textContent).toContain("发现 1 个");
});
it("keeps the previous loaded window visible when continuing fails", async () => {
	await mount();
	await act(async () => button("读取可见消费关系").click());
	api.read.mockRejectedValueOnce(new Error("读取失败"));
	await act(async () => button("继续检查可见范围").click());
	expect(container.querySelector('[role="alert"]')).not.toBeNull();
	expect(container.textContent).toContain("100 个当前可见模型");
	expect(container.textContent).toContain("付款明细");
});
it("discards a response for an old source revision after the selected source changes", async () => {
	let resolve!: (value: ReturnType<typeof page>) => void;
	api.read.mockReturnValueOnce(
		new Promise((done) => {
			resolve = done;
		}),
	);
	await mount();
	await act(async () => button("读取可见消费关系").click());
	await mount(3);
	await act(async () => resolve(page(null, 2)));
	expect(container.textContent).toContain("V3");
	expect(container.textContent).not.toContain("付款明细");
});
