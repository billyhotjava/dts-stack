import { expect, it } from "vitest";
import { scopePlanningRows } from "./planningScope";

const topDomain = { id: "cat", cells: ["CAT", "财务域", "—"], source: { id: "cat", parentId: null } };
const childDomain = { id: "domain", cells: ["DOM", "预算域", "财务域"], source: { id: "domain", parentId: "cat" } };
const other = { id: "other", cells: ["OTH", "其他域", "—"], source: { id: "other", parentId: "other-cat" } };

it("keeps both top-level and child data domains in the unified table and filters by scope when provided", () => {
	expect(scopePlanningRows("business-domains", [topDomain, childDomain, other], "cat")).toEqual([topDomain, childDomain]);
	expect(scopePlanningRows("business-domains", [topDomain, childDomain, other], "missing")).toEqual([]);
});

it("filters processes by stable domain identity and subjects by mart identity", () => {
	const row = { id: "id:register", cells: ["register", "登记"], source: { domainId: "domain", martId: "mart" } };
	expect(scopePlanningRows("processes", [row], "domain")).toEqual([row]);
	expect(scopePlanningRows("processes", [row], "name")).toEqual([]);
	expect(scopePlanningRows("subjects", [row], "mart")).toEqual([row]);
	expect(scopePlanningRows("subjects", [row], "other-mart")).toEqual([]);
});

it("preserves legacy views and treats no scope as all rows within the current view", () => {
	expect(scopePlanningRows("business-domains", [topDomain, childDomain], "")).toEqual([topDomain, childDomain]);
	expect(scopePlanningRows("domains", [childDomain], "")).toEqual([childDomain]);
});
