import { renderToStaticMarkup } from "react-dom/server";
import { expect, it } from "vitest";
import { BusinessActionError, readBusinessProblem } from "./BusinessActionError";

const failure = (status: number, data?: { code?: string; detail?: string; field?: string }) =>
	Object.assign(new Error("Request failed"), { isAxiosError: true, response: { status, data } });

it.each([
	[403, "MDM_RECORD_PERMISSION_REQUIRED", "当前账号无权执行此操作。", false],
	[404, "MDM_RECORD_NOT_FOUND", "记录不存在或当前账号无权查看。", false],
	[409, "MDM_RECORD_VERSION_CONFLICT", "当前版本已发生变化，请刷新后重新操作。", true],
	[409, "MDM_RECORD_CODE_EXHAUSTED", "此对象的编码流水已用尽，请联系对象管理员。", false],
	[500, undefined, "主数据服务暂不可用，请稍后重试。", false],
])("provides the expected record action feedback for HTTP %s", (status, code, message, refresh) => {
	const html = renderToStaticMarkup(
		<BusinessActionError error={failure(status, { code })} operation="记录详情加载" onRefresh={() => {}} />,
	);
	expect(html).toContain(message);
	expect(html.replace(/\s+/g, "").includes(">刷新<")).toBe(refresh);
});

it("preserves the business validation message and the field supplied by the server", () => {
	const problem = { code: "MDM_RECORD_INVALID_VALUES", detail: "按条件填写核算费率", field: "accounting_rate" };
	const error = failure(400, problem);
	const html = renderToStaticMarkup(<BusinessActionError error={error} operation="保存草稿" />);
	expect(readBusinessProblem(error)).toEqual(problem);
	expect(html).toContain(problem.detail);
});

it("shows the configured uniqueness message without offering a version refresh", () => {
	const problem = { code: "MDM_RECORD_UNIQUE_CONFLICT", detail: "正式合同编号不可重复", field: "contract_no" };
	const html = renderToStaticMarkup(
		<BusinessActionError error={failure(409, problem)} operation="发布生效" onRefresh={() => {}} />,
	);
	expect(html).toContain(problem.detail);
	expect(html.replace(/\s+/g, "")).not.toContain("刷新");
});
