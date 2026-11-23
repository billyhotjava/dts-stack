import { describe, expect, it } from "vitest";
import { evaluateTargetInspection } from "./accessTargetInspect";

describe("evaluateTargetInspection (F2/S14/T03)", () => {
	it("allows database full refresh to save when the inspection is skipped", () => {
		const verdict = evaluateTargetInspection(
			{ inspectionSkipped: true, items: [] },
			{ kind: "database", syncMode: "full_refresh" },
		);
		expect(verdict.decision).toBe("allow");
		if (verdict.decision === "allow") {
			expect(verdict.skipped).toBe(true);
		}
	});

	it("blocks file recreation when the inspection is unavailable or the original table is missing", () => {
		const context = { kind: "file", fileLandingMode: "recreate_existing", fileLoadMode: "replace" } as const;
		for (const response of [undefined, { inspectionSkipped: true, items: [] }, { items: [] }]) {
			expect(evaluateTargetInspection(response, context).decision).toBe("block");
		}
		expect(evaluateTargetInspection(undefined, { ...context, fileLandingMode: "create_new" }).decision).toBe("allow");
	});

	it("blocks MODEL_DERIVED and forbidden targets with a clear explanation", () => {
		const verdict = evaluateTargetInspection(
			{
				items: [
					{
						target: "public.dwd_orders",
						category: "MODEL_DERIVED",
						forbidden: true,
						forbiddenReason: "该表由模型构建产生，不能作为接入落地目标",
						exists: true,
					},
				],
			},
			{ kind: "file", fileLandingMode: "create_new", fileLoadMode: "replace" },
		);
		expect(verdict.decision).toBe("block");
		if (verdict.decision === "block") {
			expect(verdict.message).toContain("public.dwd_orders");
			expect(verdict.message).toContain("模型构建产生");
		}
	});

	it("blocks API target when an existing table lacks API raw columns", () => {
		const verdict = evaluateTargetInspection(
			{
				items: [
					{
						target: "public.plain_table",
						category: "INGESTION_ALLOWED",
						exists: true,
						hasApiRawColumns: false,
					},
				],
			},
			{ kind: "api", syncMode: "full_refresh" },
		);
		expect(verdict.decision).toBe("block");
		if (verdict.decision === "block") {
			expect(verdict.message).toContain("_dts_raw_record");
		}
	});

	it("shows non-blocking info notice for existing table with related tasks in append/incremental/file-replace mode", () => {
		const verdict = evaluateTargetInspection(
			{
				items: [
					{
						target: "public.ods_budget",
						category: "INGESTION_ALLOWED",
						exists: true,
						relatedTasks: [
							{
								taskId: 42,
								taskName: null,
								displayLabel: "其他部门任务 #42",
								status: "active",
								crossDepartment: true,
							},
						],
					},
				],
			},
			{ kind: "file", fileLandingMode: "create_new", fileLoadMode: "replace" },
		);
		expect(verdict.decision).toBe("info");
		if (verdict.decision === "info") {
			expect(verdict.notice).toContain("public.ods_budget");
			expect(verdict.notice).toContain("其他部门任务 #42");
		}
	});

	it("requires explicit confirmation modal for recreate_existing or database full_refresh on existing tables", () => {
		const response = {
			items: [
				{
					target: "public.ods_orders",
					category: "INGESTION_ALLOWED",
					exists: true,
					relatedTasks: [
						{
							taskId: 19,
							taskName: null,
							displayLabel: "其他部门任务 #19",
							status: "active",
							crossDepartment: true,
						},
					],
					downstreamModels: [{ modelName: "stg_orders", layer: "STG" }],
				},
			],
		};

		const fileRecreate = evaluateTargetInspection(response, {
			kind: "file",
			fileLandingMode: "recreate_existing",
			fileLoadMode: "replace",
		});
		expect(fileRecreate.decision).toBe("confirm");
		if (fileRecreate.decision === "confirm") {
			expect(fileRecreate.title).toContain("全量重建");
			expect(fileRecreate.summary).toContain("先将文件写入临时表并校验");
			expect(fileRecreate.summary).toContain("包括其他任务写入的记录");
			expect(fileRecreate.summary).toContain("原表、数据和视图都会保留");
			expect(fileRecreate.items[0].relatedTasks?.[0].displayLabel).toBe("其他部门任务 #19");
			expect(fileRecreate.items[0].downstreamModels?.[0].modelName).toBe("stg_orders");
		}

		const dbFullRefresh = evaluateTargetInspection(response, {
			kind: "database",
			syncMode: "full_refresh",
		});
		expect(dbFullRefresh.decision).toBe("confirm");

		const dbIncremental = evaluateTargetInspection(response, {
			kind: "database",
			syncMode: "incremental",
		});
		expect(dbIncremental.decision).toBe("info");
	});

	it("confirms a new file task's default replacement on an existing table even without listed owners", () => {
		const item = { target: "public.ods_patent_register", category: "EXTERNAL_UNREGISTERED", exists: true };
		const newFileTarget = { targetDataSourceId: "warehouse", targetTable: "ods_patent_register" };
		const context = { kind: "file", newFileTarget, fileLandingMode: "create_new" } as const;

		expect(evaluateTargetInspection({ items: [item] }, context)).toMatchObject({
			decision: "confirm",
			title: "确认新任务写入已有表",
			summary: expect.stringContaining("原任务详情点击「上传新文件」"),
			items: [item],
			independentFileTarget: newFileTarget,
		});
		expect(evaluateTargetInspection({ items: [{ ...item, exists: false }] }, context).decision).toBe("allow");
		expect(evaluateTargetInspection({ items: [item] }, { ...context, newFileTarget: undefined }).decision).toBe("info");
		expect(evaluateTargetInspection({ items: [item] }, { ...context, fileLoadMode: "append" }).decision).toBe("info");
	});
});
