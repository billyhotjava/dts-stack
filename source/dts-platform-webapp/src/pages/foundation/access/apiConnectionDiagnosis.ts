import type {
	ApiConnectionDiagnosisDTO,
	ApiDiagnosticEventDTO,
	ApiDiagnosticInfoDTO,
	IngestionTaskDTO,
} from "@/api/ingestion";

const SIGNATURE_PATTERN = /^[0-9a-fA-F]{64}$/;

export interface TaskApiDiagnosisSummary {
	method: string;
	path: string;
	bodyTemplate?: string;
	recordPath: string;
	writeMode: string;
	hasResponsePolicy: boolean;
	hasTaskSignature: boolean;
}

function asRecord(value: unknown): Record<string, any> {
	if (typeof value === "string" && value.trim()) {
		try {
			const parsed = JSON.parse(value);
			if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
				return parsed as Record<string, any>;
			}
		} catch {
			return {};
		}
	}
	return value && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, any>) : {};
}

function firstApiResource(sourceConfig: Record<string, any>): Record<string, any> {
	const direct = asRecord(sourceConfig.resource);
	if (Object.keys(direct).length > 0) return direct;
	if (Array.isArray(sourceConfig.resources)) {
		for (const item of sourceConfig.resources) {
			const candidate = asRecord(item);
			if (Object.keys(candidate).length > 0) return candidate;
		}
	}
	return {};
}

/** Extracts safe, non-secret display metadata for an API ingestion task's saved endpoint. */
export function extractTaskApiSummary(task: IngestionTaskDTO | null | undefined): TaskApiDiagnosisSummary {
	const sourceConfig = asRecord(task?.sourceConfig);
	const resource = firstApiResource(sourceConfig);
	const method = String(resource.method || "GET")
		.trim()
		.toUpperCase();
	const path = String(resource.path || resource.resourcePath || sourceConfig.path || "").trim();
	const bodyTemplate = typeof resource.bodyTemplate === "string" ? resource.bodyTemplate : undefined;
	const recordPath = String(resource.recordPath || "").trim();
	const landing = asRecord(resource.landing);
	const writeMode = String(landing.writeMode || "append_dedup").trim() || "append_dedup";
	const responsePolicy = asRecord(resource.responsePolicy);
	const hasResponsePolicy = Object.keys(responsePolicy).length > 0;
	const hasTaskSignature =
		typeof resource.opmBodySignature === "string" && resource.opmBodySignature.trim().length > 0;
	return {
		method: method || "GET",
		path,
		bodyTemplate,
		recordPath,
		writeMode,
		hasResponsePolicy,
		hasTaskSignature,
	};
}

export function isValidOpmSignature(value: string): boolean {
	return SIGNATURE_PATTERN.test(value.trim());
}

export function formatEventLines(events: ApiDiagnosticEventDTO[]): string {
	return events.map((event) => `${event.time} ${event.level} ${event.logger}: ${event.message}`).join("\n");
}

const STATUS_TEXT: Record<string, string> = { OK: "通过", WARN: "注意", FAIL: "失败", INFO: "说明" };

/** Plain-text report the site can send back as is; the backend already removed secrets and sample rows. */
export function buildDiagnosisReport(
	titleName: string,
	info: ApiDiagnosticInfoDTO | null,
	result: ApiConnectionDiagnosisDTO,
): string {
	const lines: string[] = [];
	const target = result.target;
	lines.push(target?.isYonbipOpm ? "DTS 用友 OPM 接口诊断报告（已脱敏）" : "DTS API 接口诊断报告（已脱敏）");
	if (target?.taskId != null || target?.taskName) {
		lines.push(
			`任务：${target.taskName || titleName}${target.taskId != null ? `（#${target.taskId}）` : ""}`,
		);
		if (target.connectionName || target.dataSourceId) {
			lines.push(
				`源连接：${target.connectionName || "-"}${target.dataSourceId ? `（${target.dataSourceId}）` : ""}`,
			);
		}
	} else {
		lines.push(`连接：${target?.connectionName || titleName}`);
	}
	if (target?.resourcePath) {
		lines.push(
			`接口：${target.method || "GET"} ${target.resourcePath}  认证：${target.authProvider || "none"}  写入方式：${target.writeMode || "-"}`,
		);
	}
	if (target?.reqBodySha8) {
		lines.push(
			`请求体：${target.bodyBytes ?? 0} 字节  req_body_sha8=${target.reqBodySha8}${target.overriddenBody ? "（本次已覆盖）" : ""}${target.overriddenSignature ? "  业务签名：本次已覆盖" : ""}`,
		);
	}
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
