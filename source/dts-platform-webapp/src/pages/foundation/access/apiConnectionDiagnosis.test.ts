import { describe, expect, it } from "vitest";
import type { ApiConnectionDiagnosisDTO } from "@/api/ingestion";
import {
	buildDiagnosisReport,
	buildOpmDiagnosisResource,
	isValidOpmSignature,
	isYonbipOpmConnection,
} from "./apiConnectionDiagnosis";

describe("YonBIP OPM connection diagnosis helpers", () => {
	it("recognises OPM connections by the token endpoint in any saved auth shape", () => {
		const loginUrl = "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=BI";
		expect(isYonbipOpmConnection({ props: { auth: { loginUrl } } })).toBe(true);
		expect(
			isYonbipOpmConnection({ props: { api: { auth: { config: { loginUrl: `http://10.1.1.5:8081${loginUrl}` } } } } }),
		).toBe(true);
		expect(isYonbipOpmConnection({ props: { auth: { loginUrl: "/oauth/token" } } })).toBe(false);
		expect(isYonbipOpmConnection({ type: "POSTGRESQL" })).toBe(false);
	});

	it("builds the standard OPM read-only snapshot probe and only adds a valid task signature", () => {
		expect(buildOpmDiagnosisResource({ path: "/nccloud/api/pim/bi/queryPBS", body: "{}" })).toEqual({
			path: "/nccloud/api/pim/bi/queryPBS",
			method: "POST",
			bodyTemplate: "{}",
			recordPath: "data.datas",
			responsePolicy: {
				successPath: "success",
				successValue: true,
				codePath: "code",
				successCode: "1000000000",
				totalPath: "data.total",
			},
			landing: { writeMode: "replace_snapshot", allowEmptySnapshot: false },
		});
		const signature = "a".repeat(64);
		expect(buildOpmDiagnosisResource({ path: "/p", body: "{ }", signature: ` ${signature} ` }).opmBodySignature).toBe(
			signature,
		);
		expect(isValidOpmSignature("abc")).toBe(false);
	});

	it("writes a plain-text report with verdict, checks, steps and the run's log lines", () => {
		const result: ApiConnectionDiagnosisDTO = {
			runId: "run-1",
			startedAt: "2026-12-03T15:00:00Z",
			freshLogin: true,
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
		const report = buildDiagnosisReport("erp连接器", null, result);
		expect(report).toContain("[结论] DIAG_MISSING_TOP_LEVEL_SUCCESS 响应顶层没有 success 字段");
		expect(report).toContain("- 通过 请求体：指纹 req_body_sha8=44136fa3");
		expect(report).toContain("    sig_source=default_headers");
		expect(report).toContain("WARN ApiHttpEngine: event=api_http_call_validation_failed status=200");
	});
});
