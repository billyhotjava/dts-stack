import type {
	ApiConnectionDiagnosisDTO,
	ApiDiagnosticEventDTO,
	ApiDiagnosticInfoDTO,
	ManagedApiConnectionTestResourceDTO,
} from "@/api/ingestion";

export const OPM_TOKEN_PATH = "/nccloud/opm/accesstoken";

/** Registered read-only YonBIP OPM queries; the backend only allows POST diagnosis for these. */
export const OPM_DIAGNOSIS_ENDPOINTS = [
	{ path: "/nccloud/api/pim/bi/queryData", label: "预算执行明细（queryData）" },
	{ path: "/nccloud/api/pim/bi/queryProject", label: "项目档案（queryProject）" },
	{ path: "/nccloud/api/pim/bi/queryPBS", label: "PBS（queryPBS）" },
] as const;

const SIGNATURE_PATTERN = /^[0-9a-fA-F]{64}$/;

type SourceLike =
	| { type?: string | null; connectorKey?: string | null; props?: Record<string, any> | null }
	| null
	| undefined;

function loginUrlOf(props: Record<string, any>): string {
	const candidates = [props.auth, props.auth?.config, props.api?.auth, props.api?.auth?.config];
	for (const auth of candidates) {
		if (auth && typeof auth.loginUrl === "string" && auth.loginUrl.trim()) return auth.loginUrl.trim();
	}
	return "";
}

/** A saved API connection that logs in through the YonBIP OPM token endpoint. */
export function isYonbipOpmConnection(source: SourceLike): boolean {
	if (!source?.props) return false;
	return loginUrlOf(source.props).split("?")[0].endsWith(OPM_TOKEN_PATH);
}

export function isValidOpmSignature(value: string): boolean {
	return SIGNATURE_PATTERN.test(value.trim());
}

export function buildOpmDiagnosisResource(input: {
	path: string;
	body: string;
	signature?: string;
}): ManagedApiConnectionTestResourceDTO {
	const signature = (input.signature || "").trim();
	return {
		path: input.path,
		method: "POST",
		bodyTemplate: input.body,
		recordPath: "data.datas",
		responsePolicy: {
			successPath: "success",
			successValue: true,
			codePath: "code",
			successCode: "1000000000",
			totalPath: "data.total",
		},
		landing: { writeMode: "replace_snapshot", allowEmptySnapshot: false },
		...(signature ? { opmBodySignature: signature } : {}),
	};
}

export function formatEventLines(events: ApiDiagnosticEventDTO[]): string {
	return events.map((event) => `${event.time} ${event.level} ${event.logger}: ${event.message}`).join("\n");
}

const STATUS_TEXT: Record<string, string> = { OK: "通过", WARN: "注意", FAIL: "失败", INFO: "说明" };

/** Plain-text report the site can send back as is; the backend already removed secrets and sample rows. */
export function buildDiagnosisReport(
	connectionName: string,
	info: ApiDiagnosticInfoDTO | null,
	result: ApiConnectionDiagnosisDTO,
): string {
	const lines: string[] = [];
	lines.push("DTS 用友 OPM 接口诊断报告（已脱敏）");
	lines.push(`连接：${connectionName}`);
	lines.push(`诊断时间：${result.startedAt}  诊断编号：${result.runId}  重新登录：${result.freshLogin ? "是" : "否"}`);
	if (info) {
		lines.push(
			`dts-ingestion 版本：${info.sourceRevision}  构建：${info.buildTimestamp}  启动：${info.instanceStartedAt}`,
		);
	}
	lines.push("");
	lines.push(`[结论] ${result.verdict.code} ${result.verdict.title}`);
	lines.push(`责任方：${result.verdict.owner}`);
	lines.push(`处理建议：${result.verdict.advice}`);
	lines.push("");
	const test = result.test || {};
	lines.push("[测试结果]");
	lines.push(
		`connected=${test.connected ?? "-"} httpStatus=${test.httpStatus ?? "-"} previewStatus=${test.previewStatus ?? "-"} errorCode=${test.errorCode ?? "-"} elapsedMs=${test.elapsedMs ?? "-"} sampleCount=${test.sampleCount ?? "-"}`,
	);
	if (test.message) lines.push(`message=${test.message}`);
	lines.push("");
	lines.push("[配置检查]");
	for (const check of result.checks || []) {
		lines.push(`- ${STATUS_TEXT[check.status] || check.status} ${check.item}：${check.detail}`);
	}
	lines.push("");
	lines.push("[步骤]");
	for (const step of result.steps || []) {
		lines.push(
			`- ${STATUS_TEXT[step.status] || step.status} ${step.name}（${step.event}）${step.note ? `：${step.note}` : ""}`,
		);
		for (const [key, value] of Object.entries(step.fields || {})) {
			lines.push(`    ${key}=${value}`);
		}
	}
	lines.push("");
	lines.push("[本次诊断日志]");
	lines.push(formatEventLines(result.events || []));
	return lines.join("\n");
}

export function downloadTextFile(filename: string, text: string): void {
	const blob = new Blob([text], { type: "text/plain;charset=utf-8" });
	const url = URL.createObjectURL(blob);
	const anchor = document.createElement("a");
	anchor.href = url;
	anchor.download = filename;
	document.body.appendChild(anchor);
	anchor.click();
	document.body.removeChild(anchor);
	window.setTimeout(() => URL.revokeObjectURL(url), 0);
}

export function timestampForFile(date = new Date()): string {
	const pad = (value: number) => String(value).padStart(2, "0");
	return `${date.getFullYear()}${pad(date.getMonth() + 1)}${pad(date.getDate())}-${pad(date.getHours())}${pad(date.getMinutes())}${pad(date.getSeconds())}`;
}
