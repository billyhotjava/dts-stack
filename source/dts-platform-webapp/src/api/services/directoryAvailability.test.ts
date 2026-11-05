import { beforeEach, describe, expect, it, vi } from "vitest";
import { listDepartments } from "./deptService";
import { searchUsers } from "./userDirectoryService";

const api = vi.hoisted(() => ({ get: vi.fn() }));
vi.mock("../apiClient", () => ({ default: api }));

describe("business directory candidates", () => {
	beforeEach(() => {
		api.get.mockReset();
	});

	it("requests available personnel independently of account login state", async () => {
		api.get.mockResolvedValue([{ id: "u1", username: "alice", displayName: "张三" }]);
		expect(await searchUsers(" 张三 ", { strict: true })).toHaveLength(1);
		expect(api.get).toHaveBeenCalledWith({ url: "/directory/users", params: { keyword: "张三", availableOnly: true } });
	});

	it("keeps a valid empty personnel candidate result empty", async () => {
		api.get.mockResolvedValue([]);
		expect(await searchUsers(undefined, { strict: true })).toEqual([]);
		expect(api.get).toHaveBeenCalledTimes(1);
	});

	it("supports complete personnel lookup only for saved display", async () => {
		api.get.mockResolvedValue([{ id: "old", username: "former", fullName: "原负责人" }]);
		expect(await searchUsers("former", { strict: true, availableOnly: false })).toEqual([
			expect.objectContaining({ username: "former", displayName: "原负责人" }),
		]);
		expect(api.get).toHaveBeenCalledWith({
			url: "/directory/users",
			params: { keyword: "former", availableOnly: false },
		});
	});

	it("omits an unavailable ancestor from flat options while retaining its available child and real parent", async () => {
		api.get.mockResolvedValue([
			{
				id: 1,
				name: "原部门",
				deptCode: "OLD",
				disabled: true,
				children: [{ id: 2, parentId: 1, name: "现部门", deptCode: "ACTIVE" }],
			},
		]);
		expect(await listDepartments(undefined, { strict: true })).toEqual([
			expect.objectContaining({ code: "ACTIVE", parentId: 1, nameZh: "现部门" }),
		]);
		expect(api.get).toHaveBeenCalledWith({ url: "/directory/orgs", params: { availableOnly: true } });
	});

	it("retains unavailable department names when explicitly resolving saved history", async () => {
		api.get.mockResolvedValue([{ id: 1, name: "原部门", deptCode: "OLD", disabled: true }]);
		expect(await listDepartments(undefined, { strict: true, availableOnly: false })).toEqual([
			expect.objectContaining({ code: "OLD", nameZh: "原部门" }),
		]);
		expect(api.get).toHaveBeenCalledWith({ url: "/directory/orgs", params: { availableOnly: false } });
	});

	it("keeps directory failures distinct from a successful empty candidate list", async () => {
		const failure = new Error("目录不可用");
		api.get.mockRejectedValue(failure);
		await expect(listDepartments(undefined, { strict: true })).rejects.toBe(failure);
		await expect(searchUsers(undefined, { strict: true })).rejects.toBe(failure);
	});
});
