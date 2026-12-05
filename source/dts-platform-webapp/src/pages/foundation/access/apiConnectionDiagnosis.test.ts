import { describe, expect, it } from "vitest";
import type { ApiConnectionDiagnosisDTO, IngestionTaskDTO } from "@/api/ingestion";
import { buildDiagnosisReport, extractTaskApiSummary, isValidOpmSignature } from "./apiConnectionDiagnosis";

describe("API task diagnosis helpers", () => {
	it("extracts saved endpoint summary from resource or resources[] without exposing signature values", () => {
		const rawSig = "a".repeat(64);
		const opmTask = {
			id: 101,
			name: "合同台账接入",
			sourceType: "httpreader",
			sourceConfig: {
				resource: {
					path: "/nccloud/api/pim/bi/queryCustomContract",
					method: "post",
					bodyTemplate: "{\"year\":2026}",
					recordPath: "data.datas",
					responsePolicy: { successPath: "success", successValue: true },
					landing: { writeMode: "replace_snapshot" },
					opmBodySignature: rawSig,
				},
			},
		} as unknown as IngestionTaskDTO;

		const summary = extractTaskApiSummary(opmTask);
		expect(summary).toEqual({
			method: "POST",
			path: "/nccloud/api/pim/bi/queryCustomContract",
			bodyTemplate: "{\"year\":2026}",
			recordPath: "data.datas",
			writeMode: "replace_snapshot",
			hasResponsePolicy: true,
			hasTaskSignature: true,
		});
		expect(JSON.stringify(summary)).not.toContain(rawSig);

		const listShapeTask = {
			id: 102,
			sourceConfig: JSON.stringify({
				resources: [{ resourcePath: "/v1/orders", recordPath: "items" }],
			}),
		} as unknown as IngestionTaskDTO;
		expect(extractTaskApiSummary(listShapeTask)).toEqual({
			method: "GET",
			path: "/v1/orders",
			bodyTemplate: undefined,
			recordPath: "items",
			writeMode: "append_dedup",
			hasResponsePolicy: false,
			hasTaskSignature: false,
		});

		expect(isValidOpmSignature(rawSig)).toBe(true);
		expect(isValidOpmSignature("abc")).toBe(false);
	});

	it("writes a plain-text report for both YonBIP OPM and generic REST API tasks", () => {
		const opmResult: ApiConnectionDiagnosisDTO = {
			runId: "run-1",
			startedAt: "2026-12-03T15:00:00Z",
			freshLogin: true,
			target: {
				taskId: 101,
				taskName: "合同台账接入",
				dataSourceId: "ds-erp",
				connectionName: "erp连接器",
				authProvider: "jwtLogin",
				isYonbipOpm: true,
				method: "POST",
				resourcePath: "/nccloud/api/pim/bi/queryCustomContract",
				writeMode: "replace_snapshot",
				bodyBytes: 2,
				reqBodySha8: "44136fa3",
				overriddenBody: true,
				overriddenSignature: true,
			},
			test: {
				connected: true,
				httpStatus: 200,
				previewStatus: "invalid_sample",
				errorCode: "API_RUNTIME_BUSINESS_ERROR",
				message: "API 返回业务失败，成功标识与配置不符",
			},
			verdict: {
				code: "DIAG_MISSING_TOP_LEVEL_SUCCESS",
				level: "error",
				title: "响应顶层没有 success 字段",
				owner: "现场代理 / 用友 ERP",
				advice: "查网关",
			},
			checks: [{ item: "请求体", status: "OK", detail: "指纹 req_body_sha8=44136fa3" }],
			steps: [
				{
					name: "业务调用",
					status: "FAIL",
					event: "api_http_call_validation_failed",
					fields: { sig_source: "default_headers" },
				},
			],
			events: [
				{
					time: "2026-12-03T15:00:00Z",
					level: "WARN",
					logger: "ApiHttpEngine",
					runId: "run-1",
					message: "event=api_http_call_validation_failed status=200",
				},
			],
		};
		const opmReport = buildDiagnosisReport("合同台账接入", null, opmResult);
		expect(opmReport).toContain("DTS 用友 OPM 接口诊断报告（已脱敏）");
		expect(opmReport).toContain("任务：合同台账接入（#101）");
		expect(opmReport).toContain("源连接：erp连接器（ds-erp）");
		expect(opmReport).toContain("POST /nccloud/api/pim/bi/queryCustomContract");
		expect(opmReport).toContain("req_body_sha8=44136fa3（本次已覆盖）");
		expect(opmReport).toContain("[结论] DIAG_MISSING_TOP_LEVEL_SUCCESS 响应顶层没有 success 字段");
		expect(opmReport).toContain("- 通过 请求体：指纹 req_body_sha8=44136fa3");
		expect(opmReport).toContain("    sig_source=default_headers");
		expect(opmReport).toContain("WARN ApiHttpEngine: event=api_http_call_validation_failed status=200");

		const genericReport = buildDiagnosisReport("CRM 客户接入", null, {
			...opmResult,
			target: {
				taskId: 102,
				taskName: "CRM 客户接入",
				dataSourceId: "ds-crm",
				connectionName: "CRM API",
				authProvider: "bearerToken",
				isYonbipOpm: false,
				method: "GET",
				resourcePath: "/v1/customers",
				writeMode: "append_dedup",
			},
		});
		expect(genericReport).toContain("DTS API 接口诊断报告（已脱敏）");
		expect(genericReport).toContain("GET /v1/customers");
	});
});
