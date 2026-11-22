// @vitest-environment jsdom
import { describe, expect, it, vi } from "vitest";
import { type IngestionTaskDTO, type ManagedFileUploadResult, normalizeManagedFileUploadResult } from "@/api/ingestion";
import { buildManagedFileSourceConfig, extractManagedFileFromTask, toAdmissionFile } from "./accessManagedFile";
import type { FileLandingSpec } from "./shared/fileTargetSchemaMapping";
import { uploadTransformFileWithAdmission } from "./shared/transformCreateFileFlow.helpers";

// S10DC-167: the worksheet chosen in the wizard travels with the managed file into the saved task.
const landing: FileLandingSpec = {
	version: 1,
	structureMode: "manual",
	landingMode: "create_new",
	targetTable: "public.ods_project_node_plan",
	recreateConfirmed: false,
	columns: [],
};

const excelFile: ManagedFileUploadResult = {
	fileId: "file-2",
	fileType: "excel",
	originalName: "项目1014.xlsx",
	columns: [{ name: "node_name", label: "节点名称", type: "string" }],
	sheetIndex: 2,
	sheetName: "项目节点计划-导入",
	sheets: [
		{ index: 0, name: "项目基本信息", rowCount: 0 },
		{ index: 2, name: "项目节点计划-导入", rowCount: 2 },
	],
};

describe("managed file worksheet selection", () => {
	it("keeps per-sheet data row counts from the upload response", () => {
		const normalized = normalizeManagedFileUploadResult({
			fileId: "file-2",
			fileType: "excel",
			originalName: "项目1014.xlsx",
			columns: [{ name: "node_name" }],
			sheetIndex: 2,
			sheetName: "项目节点计划-导入",
			rowCount: 2,
			sheets: [
				{ index: 0, name: "项目基本信息", rowCount: 0 },
				{ index: 1, name: "项目节点计划", rowCount: null },
				{ index: 2, name: "项目节点计划-导入", rowCount: 2 },
			],
		});
		expect(normalized.sheets).toEqual([
			{ index: 0, name: "项目基本信息", rowCount: 0 },
			{ index: 1, name: "项目节点计划" },
			{ index: 2, name: "项目节点计划-导入", rowCount: 2 },
		]);
		expect(normalized.sheetIndex).toBe(2);
		expect(normalized.rowCount).toBe(2);
	});

	it("records the chosen worksheet in the task source config", () => {
		const config = buildManagedFileSourceConfig(excelFile, false, landing);
		expect(config).toMatchObject({ _sheetName: "项目节点计划-导入", _sheetIndex: 2 });
	});

	it("leaves CSV source configs without worksheet keys", () => {
		const config = buildManagedFileSourceConfig(
			{ fileId: "file-3", fileType: "csv", originalName: "orders.csv", columns: [{ name: "id", type: "string" }] },
			false,
			landing,
		);
		expect(config).not.toHaveProperty("_sheetName");
		expect(config).not.toHaveProperty("_sheetIndex");
	});

	it("restores the saved worksheet when editing the task", () => {
		const task = {
			name: "节点计划",
			sourceType: "excel",
			syncMode: "full",
			sourceConfig: buildManagedFileSourceConfig(excelFile, false, landing),
		} as IngestionTaskDTO;
		const restored = extractManagedFileFromTask(task);
		expect(restored?.sheetName).toBe("项目节点计划-导入");
		expect(restored?.sheetIndex).toBe(2);
	});

	it("keeps target field types and duplicate header assignments on edit and re-upload", async () => {
		const savedColumns = [
			{
				name: "amount",
				type: "numeric",
				label: "字段",
				precision: 18,
				scale: 0,
				description: "财务金额",
				_odsMatched: true,
			},
			{ name: "code", type: "varchar", label: "字段", length: 20, description: "保留前导零" },
		];
		const savedFile = { ...excelFile, columns: savedColumns };
		const task = {
			name: "字段合同",
			sourceConfig: {
				...buildManagedFileSourceConfig(savedFile, false, { ...landing, columns: savedColumns }),
				_fileColumns: [
					{ ...savedColumns[0], precision: "18", scale: "0" },
					{ ...savedColumns[1], length: "20" },
				],
			},
		} as IngestionTaskDTO;
		const restored = extractManagedFileFromTask(task);
		expect(restored?.columns).toEqual(savedColumns);
		const parsed = {
			...toAdmissionFile(savedFile),
			fileId: "new-file",
			columns: [
				{ name: "field_1", label: "字段", type: "long" },
				{ name: "field_2", label: "字段", type: "long" },
			],
		};
		const upload = (columns: typeof parsed.columns) =>
			uploadTransformFileWithAdmission({
				file: new File(["字段,字段\n1,0020"], "fields.csv"),
				classification: "INTERNAL",
				previewLimit: 20,
				previousFile: restored && toAdmissionFile(restored),
				preserveSavedMapping: true,
				uploadAndParse: async () => ({ ...parsed, columns }),
			});
		expect((await upload(parsed.columns)).columns).toEqual(savedColumns);
		expect((await upload(parsed.columns.slice(0, 1))).columns).toEqual(parsed.columns.slice(0, 1));
	});

	it("re-parses with the explicit worksheet only when one is chosen", async () => {
		const uploadAndParse = vi.fn().mockResolvedValue({
			hostPath: "",
			containerPath: "",
			fileId: "file-2",
			fileType: "excel",
			originalName: "项目1014.xlsx",
			columns: [{ name: "node_name", type: "string" }],
		});
		const file = new File(["x"], "项目1014.xlsx");

		await uploadTransformFileWithAdmission({ file, classification: "INTERNAL", previewLimit: 20, uploadAndParse });
		await uploadTransformFileWithAdmission({
			file,
			classification: "INTERNAL",
			previewLimit: 20,
			sheetIndex: 2,
			uploadAndParse,
		});

		expect(uploadAndParse).toHaveBeenNthCalledWith(1, file, { classification: "INTERNAL", previewLimit: 20 });
		expect(uploadAndParse).toHaveBeenNthCalledWith(2, file, {
			classification: "INTERNAL",
			previewLimit: 20,
			sheetIndex: 2,
		});
	});
});
