// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const api = vi.hoisted(() => ({
	backfills: vi.fn(),
	jobs: vi.fn(),
	create: vi.fn(),
	validate: vi.fn(),
	reset: vi.fn(),
	set: vi.fn(),
}));
vi.mock("@/api/services/opsService", () => ({ default: { backfills: api.backfills, createBackfill: api.create } }));
vi.mock("@/api/platformApi", () => ({ listAirflowJobs: api.jobs }));
vi.mock("@/components/journey", () => ({ buildJourneyUrl: (url: string) => url, JourneyContextBar: () => null }));
vi.mock("@/components/page-header", () => ({
	PageHeader: ({ title, actions }: { title: string; actions: ReactNode }) => (
		<header>
			{title}
			{actions}
		</header>
	),
}));
vi.mock("sonner", () => ({ toast: { success: vi.fn() } }));
vi.mock("antd", async (importOriginal) => {
	const original = await importOriginal<typeof import("antd")>();
	const Form = Object.assign(({ children }: { children: ReactNode }) => <div>{children}</div>, {
		useForm: () => [{ validateFields: api.validate, resetFields: api.reset, setFieldsValue: api.set }],
		Item: ({ children }: { children: ReactNode }) => <div>{children}</div>,
	});
	return {
		...original,
		Form,
		Modal: ({ open, onOk }: { open: boolean; onOk: () => void }) =>
			open ? (
				<button
					type="button"
					onClick={() => {
						onOk();
						onOk();
					}}
				>
					模拟连续提交
				</button>
			) : null,
	};
});

import OpsBackfillPage from "./OpsBackfillPage";

let root: Root;
let container: HTMLDivElement;
beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: () => ({
			matches: false,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
		}),
	});
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	api.backfills.mockResolvedValue([]);
	api.jobs.mockResolvedValue([{ dagId: "ingestion_a" }, { dagId: "dts_plan_a" }]);
	api.create.mockResolvedValue({});
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.resetAllMocks();
});
async function mount(path = "/ops/backfills") {
	await act(async () =>
		root.render(
			<MemoryRouter initialEntries={[path]}>
				<OpsBackfillPage />
			</MemoryRouter>,
		),
	);
}
it("prevents controlled model DAGs from entering the generic backfill form", async () => {
	await mount("/ops/backfills?dagId=dts_release_build_a");
	const buttons = [...container.querySelectorAll("button")].filter((button) => button.textContent === "新建补数");
	expect(buttons).toHaveLength(2);
	expect(buttons.every((button) => button.disabled)).toBe(true);
	expect(container.textContent).toContain("前往调度计划");
	expect(api.create).not.toHaveBeenCalled();
});
it("reserves submission before asynchronous validation to reject a double click", async () => {
	let resolveValidation!: (value: unknown) => void;
	api.validate.mockReturnValue(
		new Promise((resolve) => {
			resolveValidation = resolve;
		}),
	);
	await mount("/ops/backfills?dagId=ingestion_a");
	await act(async () =>
		[...container.querySelectorAll("button")].find((button) => button.textContent === "新建补数")?.click(),
	);
	expect(api.set).toHaveBeenCalledWith({ dagId: "ingestion_a" });
	await act(async () =>
		[...container.querySelectorAll("button")].find((button) => button.textContent === "模拟连续提交")?.click(),
	);
	expect(api.validate).toHaveBeenCalledTimes(1);
	await act(async () => resolveValidation({ dagId: "ingestion_a", range: ["2026-10-01", "2026-10-02"] }));
	expect(api.create).toHaveBeenCalledTimes(1);
	expect(api.create).toHaveBeenCalledWith({
		dagId: "ingestion_a",
		dateFrom: "2026-10-01",
		dateTo: "2026-10-02",
		note: undefined,
	});
});
it("shows a recoverable read error instead of implying there are no backfills", async () => {
	api.backfills.mockRejectedValue(new Error("offline"));
	await mount();
	expect(container.textContent).toContain("补数记录读取失败");
	expect(container.textContent).toContain("重新读取");
});
