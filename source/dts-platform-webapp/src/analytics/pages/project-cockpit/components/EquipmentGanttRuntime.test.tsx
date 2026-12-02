// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import { analyticsApi } from "../../../api/analyticsApi";
import type { CardData } from "../../screens/types";
import { BoardHierarchicalGanttWithModal } from "./ProjectDetailGanttModal";

vi.mock("../../../api/analyticsApi", () => ({ analyticsApi: { runDatasetQuery: vi.fn() } }));
Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
afterEach(() => {
	vi.useRealTimers();
	vi.resetAllMocks();
	document.body.innerHTML = "";
});
const cardData = {
	databaseId: 2,
	queryContext: { screenId: 21 },
	cols: [
		"device_no",
		"device_name",
		"milestone_label",
		"plan_finish_date",
		"actual_finish_date",
		"delay_days",
		"risk_level",
	].map((name) => ({ name })),
	rows: [
		["A", "设备A", "合同签署", "2026-08-31", null, 999, "低"],
		["A", "设备A", "设备验收", "2026-09-30", null, 999, "低"],
		["A", "设备A", "发布公示", "2026-06-30", "2026-07-20", 999, "高"],
		["A", "设备A", "设备到货", "2026-10-31", null, 999, "低"],
	],
} as CardData;
const response = (day: string) => ({
	status: "completed",
	data: { cols: [{ name: "equipment_today" }], rows: [[day]] },
});
const delay = () =>
	[...document.querySelectorAll(".pgm-modal-window aside div")].find((node) => node.textContent === "逾期时间")
		?.nextElementSibling?.textContent;

it("keeps the table dates, sidebar delay, risks and today marker on the database day when the PC clock changes", async () => {
	vi.useFakeTimers();
	vi.setSystemTime(new Date(2026, 8, 30, 12));
	let databaseDay = "2026-10-27";
	vi.mocked(analyticsApi.runDatasetQuery).mockImplementation(async () => response(databaseDay));
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	try {
		await act(async () =>
			root.render(<BoardHierarchicalGanttWithModal cardData={cardData} hierarchyMode="equipment" />),
		);
		await act(async () => host.querySelector<HTMLElement>('[data-equipment-id="A"]')!.click());
		expect(delay()).toBe("57天");
		let modal = document.querySelector(".pgm-modal-window")!;
		expect(modal.textContent).toContain("逾期57天");
		expect(modal.textContent).toContain("逾期27天");
		expect(modal.textContent).toContain("(57天)");
		expect(modal.textContent).toContain("延期20天");
		const todayLeft = modal.querySelector<HTMLElement>('[data-equipment-date="today"]')!.style.left;
		vi.setSystemTime(new Date(2030, 0, 1, 12));
		await act(async () => {
			window.dispatchEvent(new Event("focus"));
		});
		expect(delay()).toBe("57天");
		expect(modal.querySelector<HTMLElement>('[data-equipment-date="today"]')!.style.left).toBe(todayLeft);
		databaseDay = "2026-10-28";
		await act(async () => {
			vi.advanceTimersByTime(30000);
		});
		expect(delay()).toBe("58天");
		modal = document.querySelector(".pgm-modal-window")!;
		expect(modal.textContent).toContain("逾期58天");
		expect(modal.textContent).toContain("逾期28天");
		expect(modal.textContent).toContain("(58天)");
		expect(modal.textContent).toContain("延期20天");
		expect(analyticsApi.runDatasetQuery).toHaveBeenCalledWith(
			expect.objectContaining({
				database: 2,
				native: { query: "SELECT CURRENT_DATE AS equipment_today" },
				cache: { skip: true },
				queryContext: { screenId: 21 },
			}),
		);
	} finally {
		await act(async () => root.unmount());
	}
	expect(vi.getTimerCount()).toBe(0);
});

it.each(["invalid date", "failed query"])("does not substitute the PC date after %s", async (failure) => {
	vi.useFakeTimers();
	vi.setSystemTime(new Date(2026, 8, 30, 12));
	if (failure === "invalid date") vi.mocked(analyticsApi.runDatasetQuery).mockResolvedValue(response("not-a-day"));
	else vi.mocked(analyticsApi.runDatasetQuery).mockRejectedValue(new Error("unavailable"));
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	try {
		await act(async () =>
			root.render(<BoardHierarchicalGanttWithModal cardData={cardData} hierarchyMode="equipment" />),
		);
		expect(host.querySelector('[role="alert"]')?.textContent).toContain("无法读取数据源当前日期");
		expect(host.querySelector("[data-equipment-id]")).toBeNull();
		vi.mocked(analyticsApi.runDatasetQuery).mockResolvedValue(response("2026-10-27"));
		await act(async () => {
			vi.advanceTimersByTime(30000);
		});
		expect(host.querySelector('[data-equipment-id="A"]')).not.toBeNull();
	} finally {
		await act(async () => root.unmount());
	}
	expect(vi.getTimerCount()).toBe(0);
});

it("leaves ordinary project charts free of equipment date queries", async () => {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	try {
		await act(async () => root.render(<BoardHierarchicalGanttWithModal cardData={{ rows: [], cols: [] }} />));
		expect(analyticsApi.runDatasetQuery).not.toHaveBeenCalled();
	} finally {
		await act(async () => root.unmount());
	}
});
