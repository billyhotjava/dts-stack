import { expect, it, vi } from "vitest";
import type { ScreenListItem } from "../../api/analyticsApi";
import { compareScreensByDisplayOrder, filterScreenList, UNASSIGNED_DOMAIN_KEY } from "./screenDomains";
import { portalScreenColumns } from "./screenListColumns";

vi.mock("@/api/platformApi", () => ({ getDomainTree: vi.fn() }));

const domains = {
	domainMap: new Map([
		["parent", "父域"],
		["child", "子域"],
	]),
	selectedDomainIds: ["parent", "child"],
};

it("applies the same default order before pagination and retains the published subsequence", () => {
	const rows: ScreenListItem[] = Array.from({ length: 15 }, (_, i) => ({
		id: i + 1,
		domainId: "child",
		updatedAt: new Date(2026, 0, i + 1).toISOString(),
		publishedVersionNo: 1,
	}));
	rows[0].displayOrder = 2;
	rows[1].displayOrder = 1;
	rows[10].displayOrder = 1;
	rows[1].publishedVersionNo = null;
	const filter = { ...domains, selectedDomain: "parent" };
	const manager = filterScreenList(rows, filter, "", "all");
	expect(manager.slice(0, 4).map((row) => row.id)).toEqual([2, 11, 1, 15]);
	expect(filterScreenList(rows, filter, "", "published")).toEqual(manager.filter((row) => row.publishedVersionNo));
	rows[0].displayOrder = null;
	expect(filterScreenList(rows, filter, "", "published").at(-1)?.id).toBe(1);
});

it("shows unassigned and obsolete domain IDs in the same bucket, and searches descriptions", () => {
	const rows = [
		{ id: 1, domainId: null },
		{ id: 2, domainId: "removed", description: "进度" },
		{ id: 3, domainId: "child" },
	];
	const filter = { ...domains, selectedDomain: UNASSIGNED_DOMAIN_KEY };
	expect(filterScreenList(rows, filter, "", "all").map((row) => row.id)).toEqual([1, 2]);
	expect(filterScreenList(rows, filter, "进度", "all").map((row) => row.id)).toEqual([2]);
});

it("exposes only name and effective classification columns for data portal and aligns display-order comparator", () => {
	const cols = portalScreenColumns((row) => row.name ?? "");
	expect(cols.map((col) => col.title)).toEqual(["名称", "有效密级"]);
	const sample: ScreenListItem[] = [
		{ id: 1, displayOrder: null, updatedAt: "2026-01-05T00:00:00Z" },
		{ id: 2, displayOrder: 2, updatedAt: "2026-01-01T00:00:00Z" },
		{ id: 3, displayOrder: 1, updatedAt: "2026-01-02T00:00:00Z" },
	];
	expect([...sample].sort(compareScreensByDisplayOrder).map((row) => row.id)).toEqual([3, 2, 1]);
});
