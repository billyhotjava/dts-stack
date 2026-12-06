import { describe, expect, it } from "vitest";
import type { IngestionTaskDTO, ManagedFileUploadResult } from "@/api/ingestion";
import type { AccessPlanFormValues, AccessPlanPayloadContext } from "./accessPlan.types";
import {
	buildAccessPlanCreateRequest,
	buildAccessPlanUpdateDTO,
	buildManagedApiConnectionTestRequest,
	extractRealtimeTaskDefaults,
	inferAccessKind,
	normalizeAccessKind,
	requireSafeApiResourcePath,
	toAccessPlanFormValues,
} from "./accessPlanPayload";

const baseValues = (overrides: Partial<AccessPlanFormValues> = {}): AccessPlanFormValues => ({
	name: "客户主数据入湖",
	description: "每日同步",
	sourceDataSourceId: "11111111-1111-1111-1111-111111111111",
	targetDataSourceId: "22222222-2222-2222-2222-222222222222",
	readerType: "mysqlreader",
	tableSelectionMode: "manual",
	selectedTables: ["crm.customer"],
	readerSchema: "crm",
	readerTablePattern: "customer%",
	syncMode: "full_refresh",
	scheduleType: "manual",
	syncPrefix: "ods_crm_",
	airflowEnabled: true,
	runNow: false,
	apiMethod: "GET",
	fileClassification: "INTERNAL",
	fileAutoId: true,
	...overrides,
});

const context = (
	kind: AccessPlanPayloadContext["kind"],
	values: AccessPlanFormValues,
	overrides: Partial<AccessPlanPayloadContext> = {},
): AccessPlanPayloadContext => ({
	kind,
	values,
	defaultDestination: {
		available: true,
		writerTypeReady: true,
		writerConfigReady: true,
		writerType: "postgresqlwriter",
		destinationName: "默认数据湖",
	},
	...overrides,
});

describe("normalizeAccessKind", () => {
	it("locks the wizard to the supported entry kinds including kafka", () => {
		expect(normalizeAccessKind("database")).toBe("database");
		expect(normalizeAccessKind("api")).toBe("api");
		expect(normalizeAccessKind("file")).toBe("file");
		expect(normalizeAccessKind("kafka")).toBe("kafka");
		expect(normalizeAccessKind("KAFKA_STREAM")).toBe("kafka");
		expect(normalizeAccessKind("unknown")).toBe("database");
	});
});

describe("buildAccessPlanCreateRequest", () => {
	it.each([
		{ incrementalType: "timestamptz", replayLookbackSeconds: 7200 },
		{ incrementalType: "number", replayNumericLookback: "100" },
	] as const)("preserves the $incrementalType replay policy when editing a database plan", (range) => {
		const ctx = context(
			"database",
			baseValues({
				syncMode: "incremental",
				incrementalColumn: "updated_at",
				sourceTimeZone: "UTC",
				incrementalStrategy: "bounded_replay",
				incrementalKeyColumns: "id, tenant_id",
				incrementalSourceContractConfirmed: true,
				initialWatermark: "2026-09-30T23:59:59Z",
				...range,
			}),
		);
		const created = buildAccessPlanCreateRequest(ctx);
		const edited = buildAccessPlanUpdateDTO({ id: 61 } as IngestionTaskDTO, ctx);

		expect(edited.syncConfig).toMatchObject({
			incrementalColumn: created.sync.incrementalColumn,
			incrementalType: created.sync.incrementalType,
			initialWatermark: created.sync.initialWatermark,
			sourceTimeZone: "UTC",
			incrementalPolicy: created.sync.incrementalPolicy,
		});
		expect(toAccessPlanFormValues(edited)).toMatchObject({
			sourceTimeZone: "UTC",
			incrementalStrategy: "bounded_replay",
			incrementalKeyColumns: "id,tenant_id",
			incrementalSourceContractConfirmed: false,
			...range,
		});
	});

	it("preserves the confirmed append-only contract and clears it when returning to full collection", () => {
		const values = baseValues({
			syncMode: "incremental",
			incrementalColumn: "id",
			incrementalType: "number",
			incrementalStrategy: "append_only",
			incrementalSourceContractConfirmed: true,
		});
		const incremental = buildAccessPlanUpdateDTO({ id: 61 } as IngestionTaskDTO, context("database", values));
		expect(incremental.syncConfig?.incrementalPolicy).toEqual({
			strategy: "append_only",
			sourceContractConfirmed: true,
		});
		const full = buildAccessPlanUpdateDTO(incremental, context("database", { ...values, syncMode: "full_refresh" }));
		expect(full.syncConfig).toBeUndefined();
	});

	it("always saves a database request as a non-running draft", () => {
		const request = buildAccessPlanCreateRequest(context("database", baseValues({ runNow: true })));

		expect(request).toMatchObject({
			name: "客户主数据入湖",
			source: {
				dataSourceId: "11111111-1111-1111-1111-111111111111",
				type: "mysqlreader",
				config: { readerType: "mysqlreader", table: ["crm.customer"] },
			},
			destination: {
				usePlatformDefault: true,
				type: "postgresqlwriter",
				config: { targetDataSourceId: "22222222-2222-2222-2222-222222222222" },
			},
			streams: { selection: "manual", include: ["crm.customer"] },
			runNow: false,
			draft: true,
		});
	});

	it("turns typed API paging fields into a non-running draft", () => {
		const request = buildAccessPlanCreateRequest(
			context(
				"api",
				baseValues({
					name: "CRM 订单 API",
					sourceSystem: "CRM",
					apiResourceId: "orders",
					apiResourcePath: "/v1/orders",
					apiRecordPath: "data.items",
					apiPageParam: "page",
					apiSizeParam: "pageSize",
					apiPageSize: 100,
					syncMode: "incremental",
					apiCursorField: "updatedAt",
					apiCursorParam: "updatedAfter",
					runNow: true,
				}),
			),
		);

		expect(request.source.type).toBe("httpreader");
		expect(request.source.config.resource).toMatchObject({
			resourceId: "orders",
			path: "/v1/orders",
			recordPath: "data.items",
			targetTable: "ods_api_crm_orders",
			pagination: { type: "page", pageParam: "page", sizeParam: "pageSize", pageSize: 100 },
			cursor: { type: "field", field: "updatedAt", injectInto: "query", parameterName: "updatedAfter" },
		});
		expect(request.streams).toEqual({ selection: "manual", include: ["orders"] });
		expect(request).toMatchObject({ draft: true, runNow: false });
	});

	it("saves and reopens a signed API request and its snapshot validation settings", () => {
		const values = baseValues({
			apiMethod: "POST",
			apiResourcePath: "/nccloud/api/pim/bi/queryData",
			apiRecordPath: "data.datas",
			apiBodyTemplateJson: "{}",
			apiLandingWriteMode: "replace_snapshot",
			apiPageSize: 100,
			apiResponsePolicy: {
				successPath: "success",
				successValue: "true",
				codePath: "code",
				successCode: "0",
				totalPath: "data.total",
			},
		});
		const request = buildAccessPlanCreateRequest(context("api", values));
		const task = buildAccessPlanUpdateDTO({ id: 65 } as IngestionTaskDTO, context("api", values));
		expect(request.source.config.resource).toMatchObject({
			method: "POST",
			bodyTemplate: "{}",
			recordPath: "data.datas",
			responsePolicy: { ...values.apiResponsePolicy, successValue: true },
			landing: { writeMode: "replace_snapshot", allowEmptySnapshot: false },
		});
		expect(task.sourceConfig?.resource).toEqual(request.source.config.resource);
		expect(request.source.config.resource).not.toHaveProperty("pagination");
		expect(toAccessPlanFormValues(task)).toMatchObject({
			apiBodyTemplateJson: "{}",
			apiResponsePolicy: values.apiResponsePolicy,
			apiLandingWriteMode: "replace_snapshot",
		});

		const resource = request.source.config.resource as Record<string, unknown>;
		const emptySnapshotTask = {
			...task,
			sourceConfig: {
				resource: { ...resource, landing: { writeMode: "replace_snapshot", allowEmptySnapshot: true } },
			},
		};
		const reopened = toAccessPlanFormValues(emptySnapshotTask);
		const updated = buildAccessPlanUpdateDTO(emptySnapshotTask, context("api", baseValues(reopened)));
		expect(updated.sourceConfig?.resource).toMatchObject({ landing: { allowEmptySnapshot: true } });
	});

	it("retains exact request text when reopening a saved API plan", () => {
		const signedBody = '{\n  "tenant": "ERP"\n}\n';
		const values = baseValues({ apiMethod: "POST", apiResourcePath: "/v1/orders", apiBodyTemplateJson: signedBody });
		const created = buildAccessPlanUpdateDTO({ id: 65 } as IngestionTaskDTO, context("api", values));
		expect(created.sourceConfig?.resource).toMatchObject({ bodyTemplate: signedBody });
		expect(toAccessPlanFormValues(created).apiBodyTemplateJson).toBe(signedBody);

		const resource = created.sourceConfig?.resource as Record<string, unknown>;
		const legacy = { ...created, sourceConfig: { resource: { ...resource, bodyTemplate: "existing raw body" } } };
		const reopened = baseValues(toAccessPlanFormValues(legacy));
		const updated = buildAccessPlanUpdateDTO(legacy, context("api", { ...reopened, apiMethod: "GET" }));
		expect(updated.sourceConfig?.resource).toMatchObject({ method: "GET", bodyTemplate: "existing raw body" });
	});

	it("binds each OPM signature to the exact saved body and managed connection", () => {
		const body = '{ "组织": "A" }\n';
		const signature = "a".repeat(64);
		const values = baseValues({
			apiMethod: "POST",
			apiResourcePath: "/nccloud/api/pim/bi/queryData",
			apiBodyTemplateJson: body,
			apiOpmSignedBody: body,
			apiOpmSignedSourceId: baseValues().sourceDataSourceId,
			apiOpmBodySignature: signature,
		});
		const unsigned = { ...values, apiOpmBodySignature: undefined };
		expect(() => buildManagedApiConnectionTestRequest(unsigned)).toThrow("生成业务签名");
		expect(() => buildAccessPlanCreateRequest(context("api", unsigned))).toThrow("生成业务签名");
		const saved = buildAccessPlanUpdateDTO({ id: 65 } as IngestionTaskDTO, context("api", values));
		expect(saved.sourceConfig?.resource).toMatchObject({ bodyTemplate: body, opmBodySignature: signature });
		const reopened = baseValues(toAccessPlanFormValues(saved));
		expect(buildAccessPlanUpdateDTO(saved, context("api", reopened)).sourceConfig?.resource).toMatchObject({
			bodyTemplate: body,
			opmBodySignature: signature,
		});
		for (const changed of [{ apiBodyTemplateJson: body.trim() }, { sourceDataSourceId: "other-source" }]) {
			expect(() => buildAccessPlanUpdateDTO(saved, context("api", { ...reopened, ...changed }))).toThrow("重新生成");
		}
	});

	it("rejects invalid request JSON, incomplete validation, and incremental snapshot replacement", () => {
		const values = baseValues({ apiMethod: "POST", apiResourcePath: "/v1/orders" });
		expect(() => buildAccessPlanCreateRequest(context("api", { ...values, apiBodyTemplateJson: "{" }))).toThrow(
			"API Body 模板",
		);
		expect(() =>
			buildAccessPlanCreateRequest(context("api", { ...values, apiResponsePolicy: { successPath: "success" } })),
		).toThrow("请同时填写响应字段路径和对应的成功值");
		expect(() =>
			buildAccessPlanCreateRequest(
				context("api", {
					...values,
					syncMode: "incremental",
					apiCursorField: "updatedAt",
					apiLandingWriteMode: "replace_snapshot",
				}),
			),
		).toThrow("快照替换仅支持全量采集");
		const pagedSnapshot = buildAccessPlanCreateRequest(
			context("api", {
				...values,
				syncMode: "full_refresh",
				apiRecordPath: "data.items",
				apiPageParam: "page",
				apiSizeParam: "pageSize",
				apiPageSize: 50,
				apiLandingWriteMode: "replace_snapshot",
				apiResponsePolicy: {
					successPath: "success",
					successValue: "true",
					codePath: "code",
					successCode: "0",
					totalPath: "data.total",
				},
			}),
		);
		expect(pagedSnapshot.source.config.resource).toMatchObject({
			pagination: { type: "page", pageParam: "page", sizeParam: "pageSize", pageSize: 50 },
			landing: { writeMode: "replace_snapshot", allowEmptySnapshot: false },
			responsePolicy: { totalPath: "data.total" },
		});
		expect(() =>
			buildAccessPlanCreateRequest(context("api", {
				...values,
				apiLandingWriteMode: "replace_snapshot",
				apiRecordPath: "data.items",
				apiPageParam: "page",
				apiSizeParam: "pageSize",
			})),
		).toThrow("快照替换需要填写业务成功条件、记录路径和记录总数路径");
	});

	it("always saves a classified file as a non-running draft", () => {
		const file: ManagedFileUploadResult = {
			fileType: "excel",
			originalName: "source.xlsx",
			fileId: "file-1",
			fileHash: "file-checksum",
			keyVersion: "v1",
			encrypted: true,
			columns: [{ name: "customer_id", type: "string" }],
			classification: "CONFIDENTIAL",
			classificationSeal: {
				sealId: "seal-1",
				subjectType: "FILE",
				subjectKey: "ingestion-upload:file-1",
				effectiveLevel: "CONFIDENTIAL",
				snapshotVersion: 1,
				checksum: "checksum",
				sealedAt: "2026-07-31T00:00:00Z",
			},
			fieldClassifications: { customer_id: "CONFIDENTIAL" },
		};
		const request = buildAccessPlanCreateRequest(
			context(
				"file",
				baseValues({
					fileTargetTable: "public.ods_customer",
					fileStructureMode: "reference_existing",
					fileLandingMode: "create_new",
					fileReferenceTable: "public.customer_template",
				}),
				{ fileUploadResult: file },
			),
		);

		expect(request).toMatchObject({
			draft: true,
			runNow: false,
			source: {
				type: "txtfilereader",
				config: {
					_fileId: "file-1",
					_fileHash: "file-checksum",
					_keyVersion: "v1",
					_encrypted: true,
					_fileLanding: {
						version: 1,
						structureMode: "reference_existing",
						landingMode: "create_new",
						referenceTable: "public.customer_template",
						targetTable: "public.ods_customer",
						recreateConfirmed: false,
					},
				},
			},
			streams: { selection: "manual", include: ["public.ods_customer"] },
			classificationSeal: { sealId: "seal-1", fileFloor: "CONFIDENTIAL" },
			fieldClassifications: { customer_id: "CONFIDENTIAL" },
		});
		expect(request.source.config).not.toHaveProperty("_filePath");
		expect(request.source.config).not.toHaveProperty("_containerPath");
	});

	it("requires explicit confirmation and the selected full name for destructive recreation", () => {
		const file: ManagedFileUploadResult = {
			fileType: "csv",
			originalName: "orders.csv",
			fileId: "file-2",
			columns: [{ name: "order_id", label: "order_id", type: "varchar", description: "订单编号" }],
			classification: "INTERNAL",
		};
		const recreateValues = baseValues({
			fileTargetTable: "public.orders",
			fileStructureMode: "reference_existing",
			fileLandingMode: "recreate_existing",
			fileReferenceTable: "public.orders",
			fileRecreateConfirmed: false,
		});

		expect(() => buildAccessPlanCreateRequest(context("file", recreateValues, { fileUploadResult: file }))).toThrow(
			"请确认全量重建原表",
		);

		const request = buildAccessPlanCreateRequest(
			context("file", { ...recreateValues, fileRecreateConfirmed: true }, { fileUploadResult: file }),
		);
		expect(request.source.config._fileLanding).toMatchObject({
			landingMode: "recreate_existing",
			referenceTable: "public.orders",
			targetTable: "public.orders",
			recreateConfirmed: true,
			columns: [{ name: "order_id", description: "订单编号" }],
		});
	});

	const ordersFile: ManagedFileUploadResult = {
		fileType: "csv",
		originalName: "orders.csv",
		fileId: "file-3",
		columns: [{ name: "order_id", label: "order_id", type: "varchar" }],
		classification: "INTERNAL",
	};

	it("saves the file write mode, replacing by default", () => {
		const replaced = buildAccessPlanCreateRequest(
			context("file", baseValues({ fileTargetTable: "public.orders" }), { fileUploadResult: ordersFile }),
		);
		expect(replaced.source.config._fileLanding).toMatchObject({ landingMode: "create_new", loadMode: "replace" });

		const appended = buildAccessPlanCreateRequest(
			context("file", baseValues({ fileTargetTable: "public.orders", fileLoadMode: "append" }), {
				fileUploadResult: ordersFile,
			}),
		);
		expect(appended.source.config._fileLanding).toMatchObject({ landingMode: "create_new", loadMode: "append" });
	});

	it("saves independent source confirmation only for the reviewed target and retains it on same-target edits", () => {
		const values = baseValues({ fileTargetTable: "public.orders" });
		const initial = context("file", values, { fileUploadResult: ordersFile });
		const confirmed = {
			...initial,
			confirmedIndependentFileTarget: { targetDataSourceId: values.targetDataSourceId, targetTable: "public.orders" },
		};
		const request = buildAccessPlanCreateRequest(confirmed);
		expect(request.source.config._fileLanding).toHaveProperty("independentSourceConfirmed", true);
		expect(buildAccessPlanCreateRequest(initial).source.config._fileLanding).not.toHaveProperty(
			"independentSourceConfirmed",
		);
		const saved: IngestionTaskDTO = {
			id: 61,
			name: request.name,
			sourceType: request.source.type,
			syncMode: "full_refresh",
			sourceConfig: request.source.config,
			destinationConfig: request.destination.config,
		};
		expect(buildAccessPlanUpdateDTO(saved, initial).sourceConfig?._fileLanding).toHaveProperty(
			"independentSourceConfirmed",
			true,
		);
		for (const change of [
			{ fileTargetTable: "public.orders_v2" },
			{ targetDataSourceId: "33333333-3333-3333-3333-333333333333" },
			{ fileLoadMode: "append" as const },
		]) {
			const changedValues = { ...values, ...change };
			expect(
				buildAccessPlanCreateRequest({ ...confirmed, values: changedValues }).source.config._fileLanding,
			).not.toHaveProperty("independentSourceConfirmed");
			expect(
				buildAccessPlanUpdateDTO(saved, { ...initial, values: changedValues }).sourceConfig?._fileLanding,
			).not.toHaveProperty("independentSourceConfirmed");
		}
	});

	it("refuses to append while recreating the original table", () => {
		const values = baseValues({
			fileTargetTable: "public.orders",
			fileStructureMode: "reference_existing",
			fileLandingMode: "recreate_existing",
			fileReferenceTable: "public.orders",
			fileRecreateConfirmed: true,
			fileLoadMode: "append",
		});

		expect(() => buildAccessPlanCreateRequest(context("file", values, { fileUploadResult: ordersFile }))).toThrow(
			"追加写入会保留已有数据，不能与“全量重建原表”同时使用",
		);
	});
});

describe("requireSafeApiResourcePath", () => {
	it("keeps a relative resource path and non-sensitive query parameters", () => {
		expect(requireSafeApiResourcePath("/v1/orders?status=active&page=1")).toBe("/v1/orders?status=active&page=1");
	});

	it.each(["https://evil.example/orders", "//evil.example/orders", "/v1/orders#token"])(
		"rejects non-relative or fragment-bearing paths: %s",
		(path) => {
			expect(() => requireSafeApiResourcePath(path)).toThrow("API 资源路径必须是站内相对路径");
		},
	);

	it.each(["/v1/orders?api_key=value", "/v1/orders?access_token=value", "/v1/orders?password=value"])(
		"rejects credentials embedded in query parameters: %s",
		(path) => {
			expect(() => requireSafeApiResourcePath(path)).toThrow("API 资源路径不能包含凭据参数");
		},
	);
});

describe("toAccessPlanFormValues", () => {
	it("restores the persisted file landing contract and requires fresh recreation confirmation", () => {
		const values = toAccessPlanFormValues({
			id: 88,
			name: "订单文件",
			sourceType: "txtfilereader",
			sourceConfig: {
				_fileId: "file-88",
				_fileType: "csv",
				_originalName: "orders.csv",
				_fileColumns: [
					{
						name: "order_id",
						label: "订单编号",
						type: "varchar",
						description: "订单唯一编号",
						_odsMatched: true,
					},
				],
				_fileLanding: {
					version: 1,
					structureMode: "reference_existing",
					landingMode: "recreate_existing",
					referenceTable: "public.orders",
					targetTable: "public.orders",
					recreateConfirmed: true,
				},
			},
			destinationConfig: { targetDataSourceId: "target-1" },
			syncMode: "full_refresh",
		});

		expect(values).toMatchObject({
			fileStructureMode: "reference_existing",
			fileLandingMode: "recreate_existing",
			fileLoadMode: "replace",
			fileReferenceTable: "public.orders",
			fileTargetTable: "public.orders",
			fileRecreateConfirmed: false,
		});
	});

	it("restores an appending file plan", () => {
		const values = toAccessPlanFormValues({
			id: 89,
			name: "问题清单",
			sourceType: "txtfilereader",
			sourceConfig: {
				_fileId: "file-89",
				_fileType: "csv",
				_originalName: "issues.csv",
				_fileColumns: [{ name: "issue_no", type: "varchar" }],
				_fileLanding: { version: 1, landingMode: "create_new", loadMode: "append", targetTable: "public.issues" },
			},
			destinationConfig: { targetDataSourceId: "target-1" },
			syncMode: "full_refresh",
		});

		expect(values).toMatchObject({ fileLandingMode: "create_new", fileLoadMode: "append" });
	});

	it("restores previously selected database tables from tableMapping and sourceConfig fallback", () => {
		const fromMapping = toAccessPlanFormValues({
			id: 1,
			name: "src_prs_mysql_all",
			sourceType: "mysqlreader",
			sourceDataSourceId: "11111111-1111-1111-1111-111111111111",
			sourceConfig: {
				table: ["rs_cloud_flower.a_afforest_account", "rs_cloud_flower.a_back_green"],
			},
			destinationConfig: { targetDataSourceId: "22222222-2222-2222-2222-222222222222" },
			tableMapping: [
				{ source: "rs_cloud_flower.a_afforest_account", target: "ods_prs_a_afforest_account" },
				{ source: "rs_cloud_flower.a_back_green", target: "ods_prs_a_back_green" },
			],
			syncMode: "full_refresh",
		});
		expect(fromMapping).toMatchObject({
			tableSelectionMode: "manual",
			selectedTables: ["rs_cloud_flower.a_afforest_account", "rs_cloud_flower.a_back_green"],
			syncPrefix: "ods_prs_",
		});

		const fromSourceConfigOnly = toAccessPlanFormValues({
			id: 2,
			name: "src_prs_draft",
			sourceType: "mysqlreader",
			sourceDataSourceId: "11111111-1111-1111-1111-111111111111",
			sourceConfig: {
				table: ["rs_cloud_flower.a_afforest_account", "rs_cloud_flower.a_budget"],
			},
			destinationConfig: { targetDataSourceId: "22222222-2222-2222-2222-222222222222" },
			syncMode: "full_refresh",
		});
		expect(fromSourceConfigOnly).toMatchObject({
			tableSelectionMode: "manual",
			selectedTables: ["rs_cloud_flower.a_afforest_account", "rs_cloud_flower.a_budget"],
		});
	});
});

describe("buildManagedApiConnectionTestRequest", () => {
	it("keeps the wizard default page size out of manually configured OPM requests", () => {
		const values = baseValues({ apiMethod: "POST", apiResourcePath: "/nccloud/api/pim/bi/queryData", apiPageSize: 100 });
		expect(buildManagedApiConnectionTestRequest(values).resource).not.toHaveProperty("pagination");
		expect(buildAccessPlanCreateRequest(context("api", values)).source.config.resource).not.toHaveProperty("pagination");
	});

	it("carries snapshot validation and the resource signature for the exact current body", () => {
		const values = baseValues({
			apiResourcePath: "/nccloud/api/pim/bi/queryData",
			apiMethod: "POST",
			apiBodyTemplateJson: "{}",
			apiOpmSignedBody: "{}",
			apiOpmSignedSourceId: "11111111-1111-1111-1111-111111111111",
			apiOpmBodySignature: "a".repeat(64),
			apiLandingWriteMode: "replace_snapshot",
			apiRecordPath: "data.datas",
			apiResponsePolicy: {
				successPath: "success", successValue: "true", codePath: "code", successCode: "0", totalPath: "data.total",
			},
		});
		expect(buildManagedApiConnectionTestRequest(values).resource).toMatchObject({
			landing: { writeMode: "replace_snapshot", allowEmptySnapshot: false },
			opmBodySignature: "a".repeat(64),
		});
		expect(() => buildManagedApiConnectionTestRequest({ ...values, apiBodyTemplateJson: "{ }" })).toThrow("重新生成");
	});
	it("sends managed POST query preview with exact entered bodyTemplate and optional responsePolicy", () => {
		const request = buildManagedApiConnectionTestRequest(
			baseValues({
				sourceDataSourceId: "11111111-1111-1111-1111-111111111111",
				apiMethod: "POST",
				apiResourceId: "orders",
				apiResourcePath: "/nccloud/api/pim/bi/queryData",
				apiRecordPath: "data.datas",
				apiBodyTemplateJson: "{}",
				apiResponsePolicy: {
					successPath: "success",
					successValue: "true",
					codePath: "code",
					successCode: "1000000000",
					totalPath: "data.total",
				},
			}),
		);

		expect(request).toEqual({
			dataSourceId: "11111111-1111-1111-1111-111111111111",
			resource: {
				path: "/nccloud/api/pim/bi/queryData",
				method: "POST",
				resourceId: "orders",
				displayName: undefined,
				recordPath: "data.datas",
				bodyTemplate: "{}",
				responsePolicy: {
					successPath: "success",
					successValue: true,
					codePath: "code",
					successCode: "1000000000",
					totalPath: "data.total",
				},
			},
		});
		expect(request).not.toHaveProperty("sourceConfig");
		expect(request).not.toHaveProperty("secrets");
		expect(request).not.toHaveProperty("requestPolicy");

		// Preview must match save behavior: blank POST body is not silently rewritten to "{}"
		const emptyBodyReq = buildManagedApiConnectionTestRequest(
			baseValues({
				sourceDataSourceId: "11111111-1111-1111-1111-111111111111",
				apiMethod: "POST",
				apiResourcePath: "/nccloud/api/pim/bi/queryData",
				apiBodyTemplateJson: "",
			}),
		);
		expect(emptyBodyReq.resource.bodyTemplate).toBeUndefined();
	});

	it("sends strict GET preview without bodyTemplate and rejects mutating PUT/PATCH preview", () => {
		const getReq = buildManagedApiConnectionTestRequest(
			baseValues({
				sourceDataSourceId: "11111111-1111-1111-1111-111111111111",
				apiMethod: "GET",
				apiResourcePath: "/v1/orders?status=active",
				apiRecordPath: "data.items",
			}),
		);
		expect(getReq.resource.method).toBe("GET");
		expect(getReq.resource.bodyTemplate).toBeUndefined();

		expect(() =>
			buildManagedApiConnectionTestRequest(
				baseValues({
					sourceDataSourceId: "11111111-1111-1111-1111-111111111111",
					apiMethod: "PUT",
					apiResourcePath: "/v1/orders",
				}),
			),
		).toThrow("样本预览仅支持 GET 或 POST 请求");
	});
});

describe("buildAccessPlanUpdateDTO", () => {
	it.each(["create_new", "recreate_existing"] as const)(
		"keeps a concrete managed file target when creating and editing %s",
		(mode) => {
			const table = "public.ods_orders_qa236";
			const file: ManagedFileUploadResult = {
				fileType: "csv",
				originalName: "orders.csv",
				fileId: "qa236-file",
				columns: [{ name: "order_id", type: "varchar" }],
				classification: "INTERNAL",
			};
			const input = context(
				"file",
				baseValues({
					fileTargetTable: table,
					fileStructureMode: "reference_existing",
					fileLandingMode: mode,
					fileReferenceTable: table,
					fileRecreateConfirmed: true,
				}),
				{ fileUploadResult: file },
			);
			const created = buildAccessPlanCreateRequest(input);
			const updated = buildAccessPlanUpdateDTO(
				{
					id: 236,
					name: "Old file plan",
					sourceType: "txtfilereader",
					sourceConfig: {},
					destinationType: "postgresqlwriter",
					destinationConfig: { table: ["old_target"] },
					syncMode: "full_refresh",
					status: "active",
				},
				input,
			);

			expect(created.destination.config.table).toEqual([table]);
			expect(updated.destinationConfig.table).toEqual([table]);
			expect(updated.tableMapping).toEqual([{ source: table, target: table }]);
		},
	);

	it("preserves the old DTO while replacing editable API fields", () => {
		const oldTask: IngestionTaskDTO = {
			id: 42,
			name: "旧任务",
			sourceType: "httpreader",
			sourceDataSourceId: "11111111-1111-1111-1111-111111111111",
			sourceConfig: { resource: { resourceId: "old" } },
			destinationType: "postgresqlwriter",
			destinationConfig: { targetDataSourceId: "22222222-2222-2222-2222-222222222222" },
			syncMode: "full_refresh",
			status: "active",
			createdBy: "operator",
			classificationSeal: {
				sealId: "seal-old",
				subjectType: "ASSET",
				subjectKey: "data-source:11111111-1111-1111-1111-111111111111",
				effectiveLevel: "INTERNAL",
				snapshotVersion: 1,
				checksum: "checksum-old",
				sealedAt: "2026-07-31T00:00:00Z",
			},
		};
		const updated = buildAccessPlanUpdateDTO(
			oldTask,
			context("api", baseValues({ name: "新任务", apiResourceId: "orders", apiResourcePath: "/orders" })),
		);

		expect(updated.id).toBe(42);
		expect(updated.name).toBe("新任务");
		expect(updated.createdBy).toBe("operator");
		expect(updated.status).toBe("draft");
		expect(updated.classificationSeal?.sealId).toBe("seal-old");
		expect(updated.sourceConfig.resource.resourceId).toBe("orders");
	});

	it("drops source-bound classification evidence when the managed source changes", () => {
		const oldTask: IngestionTaskDTO = {
			id: 43,
			name: "旧任务",
			sourceType: "mysqlreader",
			sourceDataSourceId: "11111111-1111-1111-1111-111111111111",
			sourceConfig: {},
			syncMode: "full_refresh",
			status: "active",
			classificationSeal: {
				sealId: "seal-old",
				subjectType: "ASSET",
				subjectKey: "data-source:11111111-1111-1111-1111-111111111111",
				effectiveLevel: "INTERNAL",
				snapshotVersion: 1,
				checksum: "checksum-old",
				sealedAt: "2026-07-31T00:00:00Z",
			},
			fieldClassifications: { customer_id: "INTERNAL" },
		};
		const updated = buildAccessPlanUpdateDTO(
			oldTask,
			context("database", baseValues({ sourceDataSourceId: "33333333-3333-3333-3333-333333333333" })),
		);

		expect(updated.status).toBe("draft");
		expect(updated.classificationSeal).toBeUndefined();
		expect(updated.fieldClassifications).toBeUndefined();
	});

	it("identifies an existing task kind before allowing same-kind editing", () => {
		expect(inferAccessKind({ sourceType: "httpreader", sourceConfig: {}, name: "a", syncMode: "full_refresh" })).toBe(
			"api",
		);
		expect(
			inferAccessKind({ sourceType: "txtfilereader", sourceConfig: {}, name: "b", syncMode: "full_refresh" }),
		).toBe("file");
		expect(
			inferAccessKind({ sourceType: "jsonfilereader", sourceConfig: {}, name: "j", syncMode: "full_refresh" }),
		).toBe("file");
		expect(
			inferAccessKind({ sourceType: "logfilereader", sourceConfig: {}, name: "l", syncMode: "full_refresh" }),
		).toBe("file");
		expect(inferAccessKind({ sourceType: "kafka", sourceConfig: {}, name: "k", syncMode: "KAFKA_STREAM" })).toBe(
			"kafka",
		);
		expect(inferAccessKind({ sourceType: "mysqlreader", sourceConfig: {}, name: "c", syncMode: "full_refresh" })).toBe(
			"database",
		);
	});

	it("preserves json and log source type, template, regex and parse summary in file requests", () => {
		const logFile: ManagedFileUploadResult = {
			fileType: "log",
			originalName: "access.log",
			fileId: "file-log-1",
			fileHash: "log-hash",
			columns: [{ name: "remote_addr", type: "string" }],
			classification: "INTERNAL",
			logTemplate: "CUSTOM_REGEX",
			logRegex: "^(?<remote_addr>\\S+)$",
			parseErrorSummary: "1 行未匹配模板",
			malformedLines: [7],
		};
		const logReq = buildAccessPlanCreateRequest(
			context("file", baseValues({ fileTargetTable: "public.ods_access_log" }), { fileUploadResult: logFile }),
		);
		expect(logReq.source.type).toBe("logfilereader");
		expect(logReq.source.config).toMatchObject({
			_fileType: "log",
			_logTemplate: "CUSTOM_REGEX",
			_logRegex: "^(?<remote_addr>\\S+)$",
			_parseErrorSummary: "1 行未匹配模板",
			_malformedLines: [7],
		});

		const jsonFile: ManagedFileUploadResult = {
			fileType: "json",
			originalName: "events.ndjson",
			fileId: "file-json-1",
			fileHash: "json-hash",
			columns: [{ name: "payload", type: "jsonb" }],
			classification: "INTERNAL",
			jsonPath: "$.items",
		};
		const jsonReq = buildAccessPlanCreateRequest(
			context("file", baseValues({ fileTargetTable: "public.ods_events" }), { fileUploadResult: jsonFile }),
		);
		expect(jsonReq.source.type).toBe("jsonfilereader");
		expect(jsonReq.source.config).toMatchObject({
			_fileType: "json",
			_jsonPath: "$.items",
		});
	});
});

it("stores odsTemplateRef as informational metadata without writing modelTarget (F2/S14/T03)", () => {
	const odsTemplateRef = {
		templateId: "tpl-1",
		templateCode: "ods_customer",
		tableName: "public.ods_customer",
		revision: 3,
	};
	const file: ManagedFileUploadResult = {
		fileType: "csv",
		originalName: "customer.csv",
		fileId: "file-tpl-1",
		columns: [{ name: "customer_id", type: "bigint" }],
		classification: "INTERNAL",
	};
	const ctx = context(
		"file",
		baseValues({ fileTargetTable: "public.ods_customer", odsTemplateRef }),
		{ fileUploadResult: file },
	);
	const created = buildAccessPlanCreateRequest(ctx);
	expect(created.destination.config).toMatchObject({ odsTemplateRef, table: ["public.ods_customer"] });
	expect(created.destination.config).not.toHaveProperty("modelTarget");
	expect(created.runNow).toBe(false);

	const updated = buildAccessPlanUpdateDTO({ id: 7 } as IngestionTaskDTO, ctx);
	expect(updated.destinationConfig).toMatchObject({ odsTemplateRef, table: ["public.ods_customer"] });
	expect(updated.destinationConfig).not.toHaveProperty("modelTarget");
	expect(toAccessPlanFormValues(updated).odsTemplateRef).toEqual(odsTemplateRef);
});

it("persists and restores a custom editable API target table name (F2/S14/T03)", () => {
	const ctx = context(
		"api",
		baseValues({
			sourceSystem: "CRM",
			apiResourceId: "orders",
			apiResourcePath: "/v1/orders",
			apiTargetTable: "public.ods_custom_orders",
		}),
	);
	const created = buildAccessPlanCreateRequest(ctx);
	expect(created.source.config.resource).toMatchObject({ targetTable: "public.ods_custom_orders" });
	const updated = buildAccessPlanUpdateDTO({ id: 18 } as IngestionTaskDTO, ctx);
	expect(updated.tableMapping).toEqual([{ source: "orders", target: "public.ods_custom_orders" }]);
	expect(toAccessPlanFormValues(updated).apiTargetTable).toBe("public.ods_custom_orders");
});

describe("source-specific sync policies", () => {
	const apiValues = (overrides: Partial<AccessPlanFormValues> = {}) =>
		baseValues({
			apiResourceId: "orders",
			apiResourcePath: "/v1/orders",
			apiRecordPath: "data.items",
			...overrides,
		});

	it("full API collection keeps paging but omits the saved incremental cursor", () => {
		const request = buildAccessPlanCreateRequest(
			context(
				"api",
				apiValues({
					syncMode: "full_refresh",
					apiCursorField: "updatedAt",
					apiCursorParam: "updatedAfter",
					apiPageParam: "page",
					apiSizeParam: "pageSize",
					apiPageSize: 50,
				}),
			),
		);
		expect(request.source.config.resource).not.toHaveProperty("cursor");
		expect(request.source.config.resource).toHaveProperty("pagination.pageSize", 50);
		expect(request.sync).not.toHaveProperty("incrementalColumn");
	});

	it("incremental API collection requires a response change cursor", () => {
		expect(() =>
			buildAccessPlanCreateRequest(
				context(
					"api",
					apiValues({
						syncMode: "incremental",
					}),
				),
			),
		).toThrow("API 增量采集需要配置响应游标字段");
	});

	it("incremental API collection uses its cursor without JDBC incremental columns", () => {
		const request = buildAccessPlanCreateRequest(
			context(
				"api",
				apiValues({
					syncMode: "incremental",
					apiCursorField: "updatedAt",
					apiCursorParam: "updatedAfter",
					incrementalColumn: "old_database_column",
					incrementalType: "datetime",
					initialWatermark: "2026-01-01",
				}),
			),
		);
		expect(request.source.config.resource).toHaveProperty("cursor.field", "updatedAt");
		expect(request.sync.mode).toBe("incremental");
		expect(request.sync).not.toHaveProperty("incrementalColumn");
		expect(request.sync).not.toHaveProperty("initialWatermark");
	});

	it("database incremental collection rejects a missing incremental column", () => {
		expect(() =>
			buildAccessPlanCreateRequest(
				context(
					"database",
					baseValues({
						syncMode: "incremental",
						incrementalColumn: " ",
					}),
				),
			),
		).toThrow("数据库增量采集需要配置增量列");
	});

	it("full database collection omits inactive incremental options", () => {
		const request = buildAccessPlanCreateRequest(
			context(
				"database",
				baseValues({
					syncMode: "full_refresh",
					incrementalColumn: "updated_at",
					incrementalType: "datetime",
					initialWatermark: "2026-01-01",
				}),
			),
		);
		expect(request.sync).not.toHaveProperty("incrementalColumn");
		expect(request.sync).not.toHaveProperty("initialWatermark");
	});

	it("editing an API task clears JDBC sync settings from the saved DTO", () => {
		const request = buildAccessPlanUpdateDTO(
			{
				id: 42,
				name: "orders",
				sourceType: "httpreader",
				syncConfig: { incrementalColumn: "old_database_column" },
			} as IngestionTaskDTO,
			context(
				"api",
				apiValues({
					syncMode: "incremental",
					apiCursorField: "updatedAt",
				}),
			),
		);
		expect(request.syncConfig).toBeUndefined();
		expect(request.sourceConfig?.resource).toHaveProperty("cursor.field", "updatedAt");
	});

	it("serializes and round-trips API datetime and numeric cursor fields", () => {
		const dtValues = apiValues({
			syncMode: "incremental",
			apiCursorField: "updatedAt",
			apiCursorParam: "updatedAfter",
			apiCursorType: "datetime",
			apiCursorInitialValue: "2026-01-01T08:00:00+08:00",
			apiCursorLookbackSeconds: 300,
		});
		const dtReq = buildAccessPlanCreateRequest(context("api", dtValues));
		expect(dtReq.source.config.resource).toMatchObject({
			cursor: {
				type: "datetime",
				field: "updatedAt",
				injectInto: "query",
				parameterName: "updatedAfter",
				initialValue: "2026-01-01T08:00:00+08:00",
				lookbackSeconds: 300,
			},
		});
		const dtTask = buildAccessPlanUpdateDTO({ id: 77 } as IngestionTaskDTO, context("api", dtValues));
		expect(toAccessPlanFormValues(dtTask)).toMatchObject({
			apiCursorField: "updatedAt",
			apiCursorParam: "updatedAfter",
			apiCursorType: "datetime",
			apiCursorInitialValue: "2026-01-01T08:00:00+08:00",
			apiCursorLookbackSeconds: 300,
		});

		const numValues = apiValues({
			syncMode: "incremental",
			apiCursorField: "seqId",
			apiCursorParam: "sinceSeq",
			apiCursorType: "numeric",
			apiCursorInitialValue: "1000",
			apiCursorLookbackSeconds: 300,
		});
		const numTask = buildAccessPlanUpdateDTO({ id: 78 } as IngestionTaskDTO, context("api", numValues));
		const numCursor = (numTask.sourceConfig?.resource as Record<string, any>)?.cursor;
		expect(numCursor).toEqual({
			type: "numeric",
			field: "seqId",
			injectInto: "query",
			parameterName: "sinceSeq",
			initialValue: "1000",
		});
		expect(numCursor).not.toHaveProperty("lookbackSeconds");
		expect(toAccessPlanFormValues(numTask)).toMatchObject({
			apiCursorType: "numeric",
			apiCursorInitialValue: "1000",
			apiCursorLookbackSeconds: undefined,
		});
	});

	it("extracts realtime task defaults cleanly for database and kafka tasks", () => {
		const dbDefaults = extractRealtimeTaskDefaults({
			id: 11,
			name: "orders_sync",
			sourceType: "mysqlreader",
			sourceConfig: {},
			syncMode: "incremental",
			tableMapping: [{ source: "orders", target: "ods.orders_rt" }],
			syncConfig: {
				incrementalColumn: "updated_at",
				incrementalPolicy: {
					strategy: "bounded_replay",
					sourceContractConfirmed: true,
					keyColumns: ["id"],
					lookbackSeconds: 120,
					numericLookback: "10",
				},
			},
		});
		expect(dbDefaults).toEqual({
			mode: "DB_MICRO_BATCH",
			targetTable: "ods.orders_rt",
			watermarkColumn: "updated_at",
			primaryKeyColumn: "id",
			lookbackSeconds: 120,
			numericLookback: "10",
			topic: undefined,
		});

		const compositeDbDefaults = extractRealtimeTaskDefaults({
			id: 12,
			name: "composite_sync",
			sourceType: "postgresreader",
			sourceConfig: {},
			syncMode: "incremental",
			syncConfig: {
				incrementalColumn: "updated_at",
				incrementalPolicy: { keyColumns: ["tenant_id", "id"] },
			},
		});
		expect(compositeDbDefaults.primaryKeyColumn).toBeUndefined();

		const kafkaDefaults = extractRealtimeTaskDefaults({
			id: 13,
			name: "kafka_sync",
			sourceType: "kafka",
			sourceConfig: { topic: "orders.topic" },
			syncMode: "incremental",
			tableMapping: [{ source: "orders.topic", target: "ods.kafka_orders" }],
			syncConfig: {
				incrementalPolicy: { keyColumns: ["tenant_id", "id"] },
			},
		});
		expect(kafkaDefaults).toEqual({
			mode: "KAFKA_STREAM",
			targetTable: "ods.kafka_orders",
			watermarkColumn: undefined,
			primaryKeyColumn: "tenant_id,id",
			lookbackSeconds: undefined,
			numericLookback: undefined,
			topic: "orders.topic",
		});
	});
});
