import { describe, expect, it } from "vitest";
import type { ManagedFileColumn } from "@/api/ingestion";
import {
	alignFileColumnsToModelTarget,
	modelFieldLabels,
	modelTargetColumnIssues,
	modelTargetSchemaColumns,
} from "./modelTargetFileColumns";

// The patent workbook as the upload names it, and the ODS model table it must land in.
const uploaded: ManagedFileColumn[] = [
	["序号", "seq_no", "double"],
	["专利名称（中文）", "patent_title_cn", "string"],
	["专利类型", "patent_type", "string"],
	["专利号", "patent_no", "string"],
	["申请日", "application_date", "string"],
	["授权日", "grant_date", "string"],
	["首次公开日", "first_publication_date", "string"],
	["专利权人", "assignee_name", "string"],
	["发明人", "inventor_names", "string"],
	["部门", "dept_name", "string"],
	["代理公司", "agent_org_name", "string"],
	["状态", "state", "string"],
].map(([label, name, type]) => ({ label, name, type }));

const modelNames = [
	"seq_no",
	"patent_name",
	"patent_type",
	"patent_no",
	"application_date",
	"authorization_date",
	"first_publication_date",
	"patentee",
	"inventors",
	"department_name",
	"agency_name",
	"patent_status",
];
const target = {
	columns: [
		{ name: "id", dataType: "bigint", nullable: false, primaryKey: true },
		...modelNames.map((name) => ({ name, dataType: "varchar(500)", nullable: true, primaryKey: false })),
		{ name: "_dts_import_time", dataType: "timestamp without time zone", nullable: true, primaryKey: false },
		{ name: "_dts_row_number", dataType: "integer", nullable: true, primaryKey: false },
	],
};

describe("model target file columns", () => {
	it("reports the fields the runtime guard would reject", () => {
		const issues = modelTargetColumnIssues(uploaded, target);
		expect(issues).toContain("字段 seq_no 的类型 double 不能写入模型字段类型 varchar(500)");
		expect(issues).toContain("文件列“专利名称（中文）”还没有选择模型字段");
		expect(issues).toHaveLength(8);
	});

	it("aligns same-name patent fields and leaves unmatched names unchanged", () => {
		const aligned = alignFileColumnsToModelTarget(uploaded, target);
		expect(aligned.map((column) => column.name)).toEqual(uploaded.map((column) => column.name));
		expect(aligned.map((column) => column.label)).toEqual(uploaded.map((column) => column.label));
		expect(aligned[0]).toMatchObject({ name: "seq_no", type: "varchar(500)", length: 500, _odsMatched: true });
		expect(aligned[1]).toMatchObject({ name: "patent_title_cn", type: "string", _odsMatched: false });
		expect(modelTargetColumnIssues(aligned, target)).toContain("文件列“专利名称（中文）”还没有选择模型字段");
		expect(modelTargetColumnIssues(aligned, target).some((issue) => issue.includes("seq_no"))).toBe(false);
	});

	it("does not infer a reversed semantic mapping from equal column counts", () => {
		const columns: ManagedFileColumn[] = [
			{ name: "external_code", label: "编号", type: "string" },
			{ name: "display_title", label: "名称", type: "string" },
		];
		const sameSizeTarget = {
			columns: [
				{ name: "name", dataType: "varchar(500)", nullable: true, primaryKey: false },
				{ name: "code", dataType: "varchar(500)", nullable: true, primaryKey: false },
			],
		};

		const aligned = alignFileColumnsToModelTarget(columns, sameSizeTarget);

		expect(aligned.map((column) => column.name)).toEqual(["external_code", "display_title"]);
		expect(aligned.every((column) => column._odsMatched === false)).toBe(true);
		expect(modelTargetColumnIssues(aligned, sameSizeTarget)).toEqual([
			"文件列“编号”还没有选择模型字段",
			"文件列“名称”还没有选择模型字段",
		]);
	});

	it("matches Chinese file headers to the model fields' Chinese names", () => {
		const labels = modelFieldLabels([
			{ name: "patent_name", displayName: "专利名称（中文）" },
			{ name: "seq_no", displayName: "seq_no" },
			{ name: "inventors", displayName: null },
		]);
		expect(labels).toEqual({ patent_name: "专利名称（中文）" });
		const aligned = alignFileColumnsToModelTarget(uploaded, target, labels);
		expect(aligned[1]).toMatchObject({
			name: "patent_name",
			label: "专利名称（中文）",
			type: "varchar(500)",
			description: "专利名称（中文）",
			_odsMatched: true,
		});
		expect(modelTargetColumnIssues(aligned, target).some((issue) => issue.includes("专利名称（中文）"))).toBe(false);
	});

	it("offers only the model fields a file can fill, with their Chinese names", () => {
		const columns = modelTargetSchemaColumns(target, { patent_name: "专利名称（中文）" });
		expect(columns.map((column) => column.name)).toEqual(modelNames);
		expect(columns.find((column) => column.name === "patent_name")).toMatchObject({
			description: "专利名称（中文）",
			type: "varchar(500)",
			columnSize: 500,
		});
	});

	it("leaves unmatched fields for the user when the file shape differs from the model", () => {
		const aligned = alignFileColumnsToModelTarget(uploaded.slice(0, 11), target);
		expect(aligned[0]).toMatchObject({ name: "seq_no", type: "varchar(500)", _odsMatched: true });
		expect(aligned[1]).toMatchObject({ name: "patent_title_cn", _odsMatched: false });
		expect(modelTargetColumnIssues(aligned, target).length).toBeGreaterThan(0);
	});

	it("blocks required model fields that no file field fills and shorter string limits", () => {
		const strict = {
			columns: [
				{ name: "code", dataType: "character varying(20)", nullable: false, primaryKey: false },
				{ name: "amount", dataType: "numeric(18,2)", nullable: true, primaryKey: false },
			],
		};
		expect(modelTargetColumnIssues([{ name: "amount", type: "numeric", precision: 18, scale: 2 }], strict)).toEqual([
			"模型必填字段 code 没有对应的文件字段",
		]);
		expect(modelTargetColumnIssues([{ name: "code", type: "string" }], strict)).toEqual([
			"字段 code 的类型 string 不能写入模型字段类型 character varying(20)",
		]);
		expect(modelTargetColumnIssues([{ name: "code", type: "string", length: 20 }], strict)).toEqual([]);
	});
});
