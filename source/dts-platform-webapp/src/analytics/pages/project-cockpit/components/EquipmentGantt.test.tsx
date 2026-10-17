// @vitest-environment jsdom
import React from "react";
import { act } from "react-dom/test-utils";
import { createRoot } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, describe, expect, it } from "vitest";
import type { CardData } from "../../screens/types";
import { BoardHierarchicalGanttWithModal } from "./ProjectDetailGanttModal";

const names = ["device_no", "parent_device_no", "seq_no", "device_name", "display_order", "milestone_label", "stage_label", "plan_start_date", "plan_finish_date", "actual_finish_date", "is_completed", "resp_person"];
const row = (id: string, parent: string | null, seq: string, name: string, order: number, dates = true) =>
    [id, parent, seq, name, order, dates ? "合同签订" : null, dates ? "采购" : null, dates ? "2026-01-01" : null, dates ? "2026-12-31" : null, null, false, "设备负责人"];
const data = (rows: unknown[][]): CardData => ({ rows, cols: names.map(name => ({ name, base_type: "type/Text" })) } as CardData);
const rows = [
    row("EQP-01-01-004-02", "EQP-01-01-004", "4.2", "接收机", 6),
    row("EQP-01", null, "一", "测控系统设备", 1, false),
    row("EQP-01-01", "EQP-01", "（一）", "测量分系统", 2, false),
    row("EQP-01-01-004", "EQP-01-01", "4", "时统设备", 3),
    row("EQP-01-01-004-01", "EQP-01-01-004", "4.1", "GPS时统接收机", 4),
    row("EQP-01-01-004-01-01", "EQP-01-01-004-01", "4.1.1", "GPS授时天线单元", 5),
    row("EQP-02", null, "二", "测控系统设备", 7),
];
const tree = (source = data(rows)) => <BoardHierarchicalGanttWithModal cardData={source} hierarchyMode="equipment" />;
afterEach(() => { document.body.innerHTML = ""; });

describe("equipment hierarchy gantt", () => {
    it("keeps five equipment levels and source sequence order, with distinct IDs for duplicate names", () => {
        document.body.innerHTML = renderToStaticMarkup(tree());
        const nodes = [...document.querySelectorAll("[data-equipment-id]")];
        expect(nodes.map(n => n.getAttribute("data-equipment-id"))).toEqual([
            "EQP-01", "EQP-01-01", "EQP-01-01-004", "EQP-01-01-004-01", "EQP-01-01-004-01-01", "EQP-01-01-004-02", "EQP-02",
        ]);
        expect(nodes[4].getAttribute("aria-level")).toBe("5");
        expect(nodes[4].textContent).toContain("4.1.1");
        expect(document.body.textContent).not.toContain("重大项目");
        expect(document.body.textContent).not.toContain("子项目");
    });

    it("keeps the tree visible when equipment has no planned dates", () => {
        document.body.innerHTML = renderToStaticMarkup(tree(data([row("EQP-NO-DATE", null, "一", "待补节点设备", 1, false)])));
        expect(document.body.textContent).toContain("待补节点设备");
        expect(document.body.textContent).toContain("暂无节点计划");
        expect(document.body.textContent).not.toContain("缺少计划日期，无法渲染");
    });

    it("has an equipment empty state", () => {
        expect(renderToStaticMarkup(tree(data([])))).toContain("当前筛选范围暂无设备");
    });

    it("does not lose orphan or cyclic devices", () => {
        document.body.innerHTML = renderToStaticMarkup(tree(data([
            row("ORPHAN", "NOT-RETURNED", "1", "筛选后的设备", 1),
            row("A", "B", "2", "异常父子设备A", 2), row("B", "A", "3", "异常父子设备B", 3),
        ])));
        const ids = [...document.querySelectorAll("[data-equipment-id]")].map(n => n.getAttribute("data-equipment-id"));
        expect(ids.sort()).toEqual(["A", "B", "ORPHAN"]);
    });

    it("collapses a branch without opening details, and opens equipment node details on row click", async () => {
        const host = document.createElement("div"); document.body.append(host);
        const root = createRoot(host);
        try {
            await act(async () => { root.render(tree()); });
            const toggle = host.querySelector<HTMLButtonElement>('[data-equipment-id="EQP-01"] button[aria-expanded]');
            expect(toggle).not.toBeNull();
            await act(async () => { toggle!.click(); });
            expect(host.querySelector('[data-equipment-id="EQP-01-01"]')).toBeNull();
            expect(document.querySelector(".pgm-modal-window")).toBeNull();
            await act(async () => { toggle!.click(); });
            const leaf = host.querySelector<HTMLElement>('[data-equipment-id="EQP-01-01-004-01-01"]');
            expect(leaf).not.toBeNull();
            await act(async () => { leaf!.click(); });
            expect(document.querySelector(".pgm-modal-window")?.textContent).toContain("GPS授时天线单元");
            expect(document.querySelector(".pgm-modal-window")?.textContent).toContain("设备信息");
            expect(document.querySelector(".pgm-modal-window")?.textContent).not.toContain("项目信息");
        } finally { await act(async () => { root.unmount(); }); }
    });
});
