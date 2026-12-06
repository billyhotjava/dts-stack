import { afterEach, describe, expect, it, vi } from "vitest";
import {
	buildOrgShortNameMap,
	EMPTY_ORG_SHORT_NAME_MAP,
	formatOrgShortName,
	hasMatchingOrgShortName,
	loadOrgShortNameMap,
	resetOrgShortNameCache,
} from "./orgShortName";

afterEach(() => {
	resetOrgShortNameCache();
});

describe("orgShortName", () => {
	it("flattens nested org tree, prefers active nodes over disabled ones, and keeps historical disabled entries", () => {
		const map = buildOrgShortNameMap([
			{
				id: 1,
				name: "中国航天某研究院",
				shortName: "本所",
				children: [
					{ id: 2, name: "质量安全与综合管理部", shortName: "  质管部  " },
					{ id: 3, name: "重复名称部门", shortName: "停用简称", disabled: true },
					{ id: 4, name: "重复名称部门", shortName: "启用简称", disabled: false },
					{ id: 5, name: "历史已撤销科研管理部", shortName: "原科研部", disabled: true },
					{ id: 6, name: "同名简称部", shortName: "同名简称部" },
					{ id: 7, name: "无简称部门", shortName: "   " },
				],
			},
		]);

		expect(formatOrgShortName("质量安全与综合管理部", map)).toBe("质管部");
		expect(formatOrgShortName("  质量安全与综合管理部  ", map)).toBe("质管部");
		expect(formatOrgShortName("重复名称部门", map)).toBe("启用简称");
		expect(formatOrgShortName("历史已撤销科研管理部", map)).toBe("原科研部");
		expect(formatOrgShortName("同名简称部", map)).toBe("同名简称部");
		expect(formatOrgShortName("无简称部门", map)).toBe("无简称部门");
		expect(formatOrgShortName("未匹配业务文本", map)).toBe("未匹配业务文本");
		expect(hasMatchingOrgShortName(["A", "质量安全与综合管理部"], map)).toBe(true);
		expect(hasMatchingOrgShortName(["A", "B"], map)).toBe(false);
	});

	it("returns EMPTY_ORG_SHORT_NAME_MAP gracefully when loader fails", async () => {
		const failing = vi.fn().mockRejectedValue(new Error("network down"));
		const map = await loadOrgShortNameMap(failing);
		expect(map).toBe(EMPTY_ORG_SHORT_NAME_MAP);
		expect(map.size).toBe(0);
	});
});
