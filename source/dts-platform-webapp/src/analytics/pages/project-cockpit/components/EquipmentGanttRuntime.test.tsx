// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import { BoardHierarchicalGanttWithModal } from "./ProjectDetailGanttModal";

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
afterEach(() => {
	vi.useRealTimers();
	document.body.innerHTML = "";
});
it("updates an open equipment detail across midnight without another dbt build or query", async () => {
	vi.useFakeTimers();
	vi.setSystemTime(new Date(2026, 9, 26, 12));
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const cardData = {
		cols: [
			"device_no",
			"device_name",
			"milestone_label",
			"plan_finish_date",
			"actual_finish_date",
			"delay_days",
			"risk_level",
		].map((name) => ({ name })),
		rows: [["A", "设备A", "合同签署", "2026-10-20", null, 999, "低"]],
	} as never;
	const delay = () =>
		[...document.querySelectorAll(".pgm-modal-window aside div")].find((n) => n.textContent === "延期时间")
			?.nextElementSibling?.textContent;
	try {
		await act(async () =>
			root.render(<BoardHierarchicalGanttWithModal cardData={cardData} hierarchyMode="equipment" />),
		);
		expect(host.textContent).not.toContain("台设备");
		await act(async () => host.querySelector<HTMLElement>('[data-equipment-id="A"]')?.click());
		expect(delay()).toBe("6d");
		expect(document.querySelector(".pgm-modal-window")?.textContent).toContain("(6d)");
		vi.setSystemTime(new Date(2026, 9, 27, 12));
		await act(async () => {
			vi.advanceTimersByTime(30000);
		});
		expect(delay()).toBe("7d");
		expect(document.querySelector(".pgm-modal-window")?.textContent).toContain("(7d)");
	} finally {
		await act(async () => root.unmount());
	}
	expect(vi.getTimerCount()).toBe(0);
});
