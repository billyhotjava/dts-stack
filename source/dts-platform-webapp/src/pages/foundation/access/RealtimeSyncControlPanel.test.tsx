// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { RealtimeSyncControlPanel } from "./RealtimeSyncControlPanel";

const apiMocks = vi.hoisted(() => ({
	getRealtimeTaskStatus: vi.fn(),
	startRealtimeTask: vi.fn(),
	stopRealtimeTask: vi.fn(),
	triggerRealtimeTaskOnce: vi.fn(),
}));

vi.mock("./multiSourceIngestionApi", () => ({
	getRealtimeTaskStatus: apiMocks.getRealtimeTaskStatus,
	startRealtimeTask: apiMocks.startRealtimeTask,
	stopRealtimeTask: apiMocks.stopRealtimeTask,
	triggerRealtimeTaskOnce: apiMocks.triggerRealtimeTaskOnce,
}));

vi.mock("sonner", () => ({
	toast: {
		success: vi.fn(),
		error: vi.fn(),
	},
}));

let host: HTMLDivElement;
let root: Root;

const flush = async () => {
	await act(async () => {
		await Promise.resolve();
		await new Promise((resolve) => setTimeout(resolve, 0));
	});
};

const setInputValue = (input: HTMLInputElement | undefined, value: string) => {
	expect(input).toBeDefined();
	if (!input) return;
	const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
	setter?.call(input, value);
	input.dispatchEvent(new Event("input", { bubbles: true }));
	input.dispatchEvent(new Event("change", { bubbles: true }));
};

const findInputByPlaceholder = (placeholder: string) =>
	[...host.querySelectorAll<HTMLInputElement>("input")].find((el) => el.placeholder === placeholder);

const findButton = (label: string) =>
	[...host.querySelectorAll<HTMLButtonElement>("button")].find(
		(btn) => btn.textContent?.replace(/\s/g, "") === label,
	);

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	window.matchMedia ??= (media: string) => ({
		matches: false,
		media,
		onchange: null,
		addListener() {},
		removeListener() {},
		addEventListener() {},
		removeEventListener() {},
		dispatchEvent: () => false,
	});
	apiMocks.getRealtimeTaskStatus.mockReset();
	apiMocks.startRealtimeTask.mockReset();
	apiMocks.stopRealtimeTask.mockReset();
	apiMocks.triggerRealtimeTaskOnce.mockReset();
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
});

afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});

describe("RealtimeSyncControlPanel", () => {
	it("backfills taskDefaults on IDLE and sends full DB_MICRO_BATCH config on start", async () => {
		apiMocks.getRealtimeTaskStatus.mockResolvedValue({
			taskId: 101,
			mode: "DB_MICRO_BATCH",
			status: "IDLE",
			intervalSeconds: 10,
			config: {},
		});
		apiMocks.startRealtimeTask.mockResolvedValue({
			taskId: 101,
			mode: "DB_MICRO_BATCH",
			status: "RUNNING",
			intervalSeconds: 10,
			config: {
				targetTable: "ods.orders_rt",
				watermarkColumn: "updated_at",
				primaryKeyColumn: "id",
				lookbackSeconds: 120,
				numericLookback: "5",
				keylessMaxBatchSize: 2000,
			},
		});

		await act(async () => {
			root.render(
				<RealtimeSyncControlPanel
					taskId={101}
					defaultMode="DB_MICRO_BATCH"
					taskDefaults={{
						mode: "DB_MICRO_BATCH",
						targetTable: "ods.orders_rt",
						watermarkColumn: "updated_at",
						primaryKeyColumn: "id",
						lookbackSeconds: 120,
						numericLookback: "5",
					}}
				/>,
			);
		});
		await flush();

		expect(findInputByPlaceholder("默认沿用任务目标表")?.value).toBe("ods.orders_rt");
		expect(findInputByPlaceholder("如 updated_at")?.value).toBe("updated_at");
		expect(findInputByPlaceholder("如 id")?.value).toBe("id");
		expect(findInputByPlaceholder("默认 5")?.value).toBe("120");
		expect(findInputByPlaceholder("仅数值水位")?.value).toBe("5");

		await act(async () => {
			const batchInput = findInputByPlaceholder("默认 10000");
			setInputValue(batchInput, "2000");
			const cpInput = findInputByPlaceholder("留空沿用当前断点");
			setInputValue(cpInput, "2026-10-01T00:00:00Z");
		});
		await flush();

		await act(async () => {
			findButton("启动")?.click();
		});
		await flush();

		expect(apiMocks.startRealtimeTask).toHaveBeenCalledWith(101, {
			mode: "DB_MICRO_BATCH",
			intervalSeconds: 10,
			initialCheckpoint: "2026-10-01T00:00:00Z",
			config: {
				targetTable: "ods.orders_rt",
				watermarkColumn: "updated_at",
				primaryKeyColumn: "id",
				lookbackSeconds: 120,
				numericLookback: "5",
				keylessMaxBatchSize: 2000,
			},
		});
	});

	it("backfills from res.config when STOPPED and validates SAFE_COLUMN on primaryKeyColumn", async () => {
		apiMocks.getRealtimeTaskStatus.mockResolvedValue({
			taskId: 102,
			mode: "DB_MICRO_BATCH",
			status: "STOPPED",
			intervalSeconds: 5,
			config: {
				targetTable: "ods.saved_tbl",
				watermarkColumn: "ts",
				primaryKeyColumn: "pk_id",
				primaryKeyColumnType: "BIGINT",
				lookbackSeconds: 30,
				keylessMaxBatchSize: 5000,
			},
		});

		await act(async () => {
			root.render(
				<RealtimeSyncControlPanel
					taskId={102}
					defaultMode="DB_MICRO_BATCH"
					taskDefaults={{
						targetTable: "ods.ignored_default",
						primaryKeyColumn: "ignored_pk",
					}}
				/>,
			);
		});
		await flush();

		expect(findInputByPlaceholder("默认沿用任务目标表")?.value).toBe("ods.saved_tbl");
		expect(findInputByPlaceholder("如 id")?.value).toBe("pk_id");
		expect(findInputByPlaceholder("默认 10000")?.value).toBe("5000");

		await act(async () => {
			setInputValue(findInputByPlaceholder("如 id"), "123-bad-col");
		});
		await flush();

		await act(async () => {
			findButton("启动")?.click();
		});
		await flush();

		expect(apiMocks.startRealtimeTask).not.toHaveBeenCalled();
		expect(host.textContent).toContain("主键列名仅支持字母、数字和下划线");
	});

	it("supports KAFKA_STREAM mode backfill and maxBatchSize payload", async () => {
		apiMocks.getRealtimeTaskStatus.mockResolvedValue({
			taskId: 103,
			mode: "KAFKA_STREAM",
			status: "IDLE",
			intervalSeconds: 2,
			config: {},
		});
		apiMocks.startRealtimeTask.mockResolvedValue({
			taskId: 103,
			mode: "KAFKA_STREAM",
			status: "RUNNING",
			intervalSeconds: 2,
			config: { topic: "orders.v1", primaryKeyColumn: "tenant_id,id", maxBatchSize: 800 },
		});

		await act(async () => {
			root.render(
				<RealtimeSyncControlPanel
					taskId={103}
					defaultMode="KAFKA_STREAM"
					taskDefaults={{
						mode: "KAFKA_STREAM",
						targetTable: "ods.kafka_orders",
						topic: "orders.v1",
						primaryKeyColumn: "tenant_id,id",
					}}
				/>,
			);
		});
		await flush();

		expect(findInputByPlaceholder("Kafka Topic")?.value).toBe("orders.v1");
		expect(findInputByPlaceholder("多列逗号分隔")?.value).toBe("tenant_id,id");

		await act(async () => {
			setInputValue(findInputByPlaceholder("默认 500"), "800");
		});
		await flush();

		await act(async () => {
			findButton("启动")?.click();
		});
		await flush();

		expect(apiMocks.startRealtimeTask).toHaveBeenCalledWith(103, {
			mode: "KAFKA_STREAM",
			intervalSeconds: 2,
			config: {
				targetTable: "ods.kafka_orders",
				topic: "orders.v1",
				primaryKeyColumn: "tenant_id,id",
				primaryKeyColumns: ["tenant_id", "id"],
				maxBatchSize: 800,
			},
		});
	});
});
