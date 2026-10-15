import { describe, expect, it } from "vitest";
import { stripSpringStatusWrapper } from "./apiErrorMessage";

describe("stripSpringStatusWrapper", () => {
	it("keeps only the business reason of a Spring ResponseStatusException message (S10DC-172)", () => {
		expect(stripSpringStatusWrapper('409 CONFLICT "数据源连接已存在：数仓 (biadmin)"')).toBe(
			"数据源连接已存在：数仓 (biadmin)",
		);
		expect(stripSpringStatusWrapper('400 BAD_REQUEST "请填写 JDBC 连接信息"')).toBe("请填写 JDBC 连接信息");
		expect(stripSpringStatusWrapper('503 SERVICE_UNAVAILABLE "人员目录暂不可用，请稍后重试"')).toBe(
			"人员目录暂不可用，请稍后重试",
		);
	});

	it("drops a bare status so callers fall back to the generic status hint", () => {
		expect(stripSpringStatusWrapper("404 NOT_FOUND")).toBe("");
	});

	it("leaves ordinary messages untouched", () => {
		expect(stripSpringStatusWrapper("数据源不存在")).toBe("数据源不存在");
		expect(stripSpringStatusWrapper('字段 "name" 不能为空')).toBe('字段 "name" 不能为空');
		expect(stripSpringStatusWrapper("2024 年数据")).toBe("2024 年数据");
		expect(stripSpringStatusWrapper(undefined)).toBe("");
	});
});
