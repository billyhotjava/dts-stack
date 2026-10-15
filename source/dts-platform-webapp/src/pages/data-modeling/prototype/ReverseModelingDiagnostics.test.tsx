import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import type { DbtInspectionReport } from "@/api/modelSpecImportApi";
import { ReverseModelingDiagnostics } from "./ReverseModelingDiagnostics";

const diagnostic = (extra: Partial<DbtInspectionReport["diagnostics"][number]> = {}) => ({
	code: "MISSING_SOURCE",
	severity: "ERROR" as const,
	axis: "IMPORT_PROJECTION" as const,
	blocksImport: true,
	affectedUniqueIds: [],
	message: "来源表待补充",
	retryable: false,
	recoveryAction: "REUPLOAD",
	...extra,
});

describe("reverse modeling diagnostic objects", () => {
	it("identifies every affected object and deduplicates the primary model", () => {
		const html = renderToStaticMarkup(
			<ReverseModelingDiagnostics
				groups={[
					{
						title: "导入前需处理",
						blocking: true,
						items: [
							diagnostic({
								modelUniqueId: "model.pm.ads",
								affectedUniqueIds: ["model.pm.ads", "model.pm.ods", "source.pm.raw"],
							}),
						],
					},
				]}
				modelNames={{ "model.pm.ads": "项目跟踪", "model.pm.ods": "原始项目表" }}
			/>,
		);
		expect(html).toContain("项目跟踪（model.pm.ads）");
		expect(html).toContain("原始项目表（model.pm.ods）");
		expect(html).toContain("source.pm.raw");
		expect(html.match(/项目跟踪（model.pm.ads）/g)).toHaveLength(1);
		expect(html).toContain("处理建议：修正受影响模型后重新上传");
	});

	it("does not invent object ownership when diagnostics have no model identity", () => {
		const html = renderToStaticMarkup(
			<ReverseModelingDiagnostics
				groups={[{ title: "导入前需处理", blocking: true, items: [diagnostic()] }]}
				modelNames={{ "model.pm.ads": "项目跟踪" }}
			/>,
		);
		expect(html).toContain("检查结果未标明具体对象");
		expect(html).not.toContain("项目跟踪");
	});

	it("keeps nonblocking notices separate and omits empty groups", () => {
		const html = renderToStaticMarkup(
			<ReverseModelingDiagnostics
				groups={[
					{ title: "导入前需处理", blocking: true, items: [] },
					{ title: "后续构建注意事项", blocking: false, items: [diagnostic({ blocksImport: false })] },
				]}
				modelNames={{}}
			/>,
		);
		expect(html).not.toContain("导入前需处理");
		expect(html).toContain("后续构建注意事项");
		expect(html).toContain("如需消除此提示，可调整包内容后重新上传");
	});
});
