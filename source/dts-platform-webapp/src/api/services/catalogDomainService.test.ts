// @vitest-environment node
import { beforeEach, expect, it, vi } from "vitest";
import catalogDomainService from "./catalogDomainService";

const api = vi.hoisted(() => ({ getDomainTree: vi.fn(), listDomains: vi.fn() }));
vi.mock("@/api/platformApi", () => api);
beforeEach(() => {
	api.getDomainTree.mockReset();
	api.listDomains.mockReset();
});

const tree = [
	{
		id: "legacy-root",
		code: "OLD",
		name: "历史分类",
		lifecycleStatus: "ARCHIVED",
		children: [{ id: "active-child", code: "NEW", name: "当前子域", lifecycleStatus: "ACTIVE" }],
	},
	{ id: "current-root", code: "CURRENT", name: "当前分类", lifecycleStatus: "ACTIVE" },
	{ id: "unknown", code: "UNKNOWN", name: "未知来源" },
];
const flat = [
	{ id: "legacy-root", code: "OLD", name: "历史分类", lifecycleStatus: "ARCHIVED", parent: null },
	{ id: "active-child", code: "NEW", name: "当前子域", lifecycleStatus: "ACTIVE", parent: { id: "legacy-root" } },
	{ id: "unknown", code: "UNKNOWN", name: "未知来源" },
];

it("keeps an active child's real parent when archived ancestors are excluded from model candidates", async () => {
	api.getDomainTree.mockResolvedValue(tree);
	const candidates = await catalogDomainService.list({ activeOnly: true });
	expect(candidates).toEqual([
		{ id: "active-child", code: "NEW", name: "当前子域", parentCode: "OLD" },
		{ id: "current-root", code: "CURRENT", name: "当前分类", parentCode: null },
	]);
	expect(api.listDomains).not.toHaveBeenCalled();
});

it("keeps archived and unknown records in the default historical read", async () => {
	api.getDomainTree.mockResolvedValue(tree);
	expect((await catalogDomainService.list()).map((domain) => domain.id)).toEqual([
		"legacy-root",
		"active-child",
		"current-root",
		"unknown",
	]);
	expect(api.listDomains).not.toHaveBeenCalled();
});

it("filters the flat fallback and resolves the actual archived parent before excluding it", async () => {
	api.getDomainTree.mockRejectedValue(new Error("tree unavailable"));
	api.listDomains.mockResolvedValue({ content: flat });
	expect(await catalogDomainService.list({ activeOnly: true })).toEqual([
		{ id: "active-child", code: "NEW", name: "当前子域", parentCode: "OLD" },
	]);
	expect(api.listDomains).toHaveBeenCalledExactlyOnceWith(0, 500, "");
});

it("rejects unknown states in an empty-tree fallback while keeping explicit ACTIVE roots", async () => {
	api.getDomainTree.mockResolvedValue([]);
	api.listDomains.mockResolvedValue({
		data: {
			content: [
				{ id: "unknown", code: "UNKNOWN", name: "未知" },
				{ id: "draft", code: "DRAFT", name: "未确认", lifecycleStatus: "DRAFT" },
				{ id: "current", code: "CURRENT", name: "当前", lifecycleStatus: " active " },
			],
		},
	});
	expect(await catalogDomainService.list({ activeOnly: true })).toEqual([
		{ id: "current", code: "CURRENT", name: "当前", parentCode: null },
	]);
});

it.each(["empty tree", "failed tree"])(
	"fails explicitly when an active fallback child has an unresolved parent after %s",
	async (treeResult) => {
		if (treeResult === "empty tree") api.getDomainTree.mockResolvedValue([]);
		else api.getDomainTree.mockRejectedValue(new Error("tree unavailable"));
		api.listDomains.mockResolvedValue({
			content: [
				{ id: "child", code: "CHILD", name: "当前子域", lifecycleStatus: "ACTIVE", parent: { id: "missing-parent" } },
			],
		});
		await expect(catalogDomainService.list({ activeOnly: true })).rejects.toThrow(
			"数据域目录不完整，无法确认所属分类，请刷新后重试",
		);
		expect(api.listDomains).toHaveBeenCalledTimes(1);
	},
);

it("preserves the existing default flat read when its parent is outside the returned page", async () => {
	api.getDomainTree.mockResolvedValue([]);
	api.listDomains.mockResolvedValue({
		content: [{ id: "child", code: "CHILD", name: "历史数据域", parent: { id: "missing-parent" } }],
	});
	expect(await catalogDomainService.list()).toEqual([
		{ id: "child", code: "CHILD", name: "历史数据域", parentCode: null },
	]);
});

it("does not reintroduce archived-only records through the fallback", async () => {
	api.getDomainTree.mockResolvedValue([{ id: "old", code: "OLD", name: "历史", lifecycleStatus: "ARCHIVED" }]);
	api.listDomains.mockResolvedValue({
		content: [{ id: "old", code: "OLD", name: "历史", lifecycleStatus: "ARCHIVED" }],
	});
	expect(await catalogDomainService.list({ activeOnly: true })).toEqual([]);
});

it("preserves the original tree failure when both default historical reads fail", async () => {
	const treeFailure = new Error("original tree failure");
	api.getDomainTree.mockRejectedValue(treeFailure);
	api.listDomains.mockRejectedValue(new Error("flat read failure"));
	await expect(catalogDomainService.list()).rejects.toBe(treeFailure);
	expect(api.listDomains).toHaveBeenCalledTimes(1);
});
