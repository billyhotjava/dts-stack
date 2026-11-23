import { Alert, Button, Drawer, Space, Spin, Typography } from "antd";
import { useEffect, useMemo, useRef, useState } from "react";
import { useNavigate } from "react-router";
import { ingestionTaskAPI } from "@/api/ingestion";
import { getAirflowTaskLog, getDbtRunLog } from "@/api/platformApi";
import { getModelRunTaskLog, isModelRunDag } from "@/api/services/opsService";
import type { LogPreviewParams } from "./LogPreviewContext";
import { useLogPreview } from "./LogPreviewContext";

const { Text } = Typography;

export function extractDirtyColumnDiagnostics(logText: string): string[] {
	if (!logText || !logText.trim()) return [];
	const diagnostics: string[] = [];
	const seen = new Set<string>();

	// Extract writer column names if printed in Addax job configuration or SQL in the log
	let writerColumns: string[] = [];
	const insertMatch = /INSERT\s+INTO\s+\S+\s*\(([^)]+)\)/i.exec(logText);
	if (insertMatch?.[1]) {
		writerColumns = insertMatch[1]
			.split(",")
			.map((col) => col.replace(/["`']/g, "").trim())
			.filter(Boolean);
	} else {
		const colArrayMatch = /"writer"[\s\S]{0,1200}?"column"\s*:\s*\[([^\]]+)\]/i.exec(logText);
		if (colArrayMatch?.[1]) {
			const matches = [...colArrayMatch[1].matchAll(/"([^"]+)"/g)];
			if (matches.length > 0) {
				writerColumns = matches.map((m) => m[1].trim()).filter(Boolean);
			}
		}
	}

	// 1. Check explicit FILE_VALUE_TYPE_MISMATCH lines
	for (const match of logText.matchAll(/FILE_VALUE_TYPE_MISMATCH[：:]\s*([^\n\r"）)]+)/g)) {
		const summary = match[1].trim();
		if (summary && !seen.has(summary)) {
			seen.add(summary);
			diagnostics.push(summary);
		}
	}

	// 2. Check Addax "The dirty data: {"exception":..., "record":[...]}" lines
	for (const lineMatch of logText.matchAll(/The dirty data:\s*(\{[^\n\r]+\})/g)) {
		const rawJson = lineMatch[1];
		const varcharMatch = /value too long for type character varying\((\d+)\)/i.exec(rawJson);
		if (varcharMatch) {
			const limit = Number.parseInt(varcharMatch[1], 10);
			const recordIdx = rawJson.indexOf('"record"');
			if (recordIdx >= 0 && Number.isFinite(limit)) {
				const cellRegex =
					/\{\s*"byteSize"\s*:\s*(\d+)\s*,\s*"rawData"\s*:\s*"((?:\\.|[^"\\])*)"\s*,\s*"type"\s*:\s*"[^"]*"\s*\}/g;
				const cells = [...rawJson.slice(recordIdx).matchAll(cellRegex)];
				const hits: string[] = [];
				let maxByteIdx = -1;
				let maxBytes = -1;
				let maxCharLen = 0;
				cells.forEach((cell, idx) => {
					const byteSize = Number.parseInt(cell[1], 10);
					const rawData = cell[2]
						.replace(/\\n/g, "\n")
						.replace(/\\r/g, "\r")
						.replace(/\\t/g, "\t")
						.replace(/\\"/g, '"')
						.replace(/\\\\/g, "\\");
					const charLen = Array.from(rawData).length;
					const colName = writerColumns[idx] ? `「${writerColumns[idx]}」` : "";
					if (charLen > limit) {
						hits.push(`第 ${idx + 1} 列${colName}（字符长度 ${charLen}，超过 character varying(${limit}) 限制）`);
					}
					if (byteSize > maxBytes) {
						maxBytes = byteSize;
						maxByteIdx = idx;
						maxCharLen = charLen;
					}
				});
				if (hits.length === 0 && maxByteIdx >= 0 && maxBytes > limit) {
					const colName = writerColumns[maxByteIdx] ? `「${writerColumns[maxByteIdx]}」` : "";
					const len = maxCharLen > limit ? maxCharLen : maxBytes;
					hits.push(`第 ${maxByteIdx + 1} 列${colName}（长度 ${len}，超过 character varying(${limit}) 限制）`);
				}
				for (const hit of hits) {
					if (!seen.has(hit)) {
						seen.add(hit);
						diagnostics.push(`字段超长定位：${hit}`);
					}
				}
			}
		}
	}

	return diagnostics.slice(0, 5);
}

function buildLogCenterUrl(params: LogPreviewParams | null): string {
	if (!params) return "/ops/logs";
	const q = new URLSearchParams();
	q.set("entryKey", params.entryKey);
	if (params.dagRunId) q.set("runId", params.dagRunId);
	if (params.dagId) q.set("dagId", params.dagId);
	if (params.taskId) q.set("taskId", params.taskId);
	if (params.tryNumber && params.tryNumber > 0) q.set("tryNumber", String(params.tryNumber));
	return `/ops/logs?${q.toString()}`;
}

export default function LogPreviewDrawer() {
	const { params, open, closeLogPreview } = useLogPreview();
	const navigate = useNavigate();
	const [log, setLog] = useState<string>("");
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState<string | null>(null);
	const [refresh, setRefresh] = useState(0);
	const logRef = useRef<HTMLPreElement>(null);

	useEffect(() => {
		if (!open || !params) return;
		let current = true;
		setLog("");
		setError(null);
		setLoading(true);

		const fetchLog = async () => {
			try {
				let logText = "";
				if (params.entryKey === "INGESTION_TASK" && params.ingestionTaskId && params.executionId) {
					const result = await ingestionTaskAPI.getExecutionLog(params.ingestionTaskId, params.executionId, {
						scope: "all",
					});
					if (result.errorMessage && !result.log) throw new Error(result.errorMessage);
					logText = result.log || result.message || "";
				} else if (isModelRunDag(params.dagId)) {
					if (!params.dagRunId || !params.taskId) {
						setError("本次模型加工的运行编号或执行步骤缺失。");
						return;
					}
					const result = await getModelRunTaskLog(params.dagId, params.dagRunId, params.taskId, params.tryNumber ?? 1);
					logText = result.log;
				} else if (params.entryKey === "AIRFLOW_DAG" && params.dagId && params.taskId) {
					// Generic Airflow log (non-dbt or explicit taskId)
					const result = await getAirflowTaskLog(
						params.dagId,
						params.dagRunId ?? "",
						params.taskId,
						params.tryNumber ?? 1,
					);
					logText = typeof result === "string" ? result : ((result as any)?.log ?? "");
				} else if ((params.entryKey === "DBT_RUN" || params.entryKey === "AIRFLOW_DAG") && params.dagRunId) {
					// dbt default log (dbt_run task)
					const result = await getDbtRunLog(params.dagRunId, {
						dagId: params.dagId,
						taskId: params.taskId ?? "dbt_run",
						tryNumber: params.tryNumber ?? 1,
					});
					logText = typeof result === "string" ? result : ((result as any)?.log ?? "");
				} else {
					setError("不支持的日志类型或参数不完整");
					return;
				}
				if (!current) return;
				setLog(logText);
				setTimeout(() => {
					if (current && logRef.current) logRef.current.scrollTop = logRef.current.scrollHeight;
				}, 50);
			} catch (e: unknown) {
				if (current) setError((e as { message?: string })?.message ?? "日志加载失败");
			} finally {
				if (current) setLoading(false);
			}
		};
		void fetchLog();
		return () => {
			current = false;
		};
	}, [open, params, refresh]);

	const title =
		params?.title ?? `[${params?.entryKey ?? ""}] ${params?.dagId ?? ""}${params?.taskId ? ` / ${params.taskId}` : ""}`;
	const dirtyColumnDiagnostics = useMemo(() => extractDirtyColumnDiagnostics(log), [log]);

	return (
		<Drawer
			title={title}
			open={open}
			onClose={closeLogPreview}
			width="min(680px, 100vw)"
			footer={
				<Space wrap>
					{isModelRunDag(params?.dagId) ? (
						<Button disabled={loading} onClick={() => setRefresh((value) => value + 1)}>
							刷新日志
						</Button>
					) : null}
					<Button
						type="link"
						onClick={() => {
							closeLogPreview();
							navigate(buildLogCenterUrl(params));
						}}
					>
						在日志中心打开 →
					</Button>
					{params?.tryNumber && params.tryNumber > 1 && (
						<Text type="secondary">当前查看第 {params.tryNumber} 次尝试</Text>
					)}
				</Space>
			}
		>
			{loading && (
				<div className="flex h-40 items-center justify-center">
					<Spin aria-label="加载日志中" />
				</div>
			)}
			{error && !loading && <Text type="danger">{error}</Text>}
			{!loading && !error && dirtyColumnDiagnostics.length > 0 && (
				<Alert
					type="error"
					showIcon
					style={{ marginBottom: 12 }}
					message="报错列定位"
					description={
						<ul style={{ margin: 0, paddingLeft: 18 }}>
							{dirtyColumnDiagnostics.map((item) => (
								<li key={item}>{item}</li>
							))}
						</ul>
					}
				/>
			)}
			{!loading && !error && (
				<pre
					ref={logRef}
					style={{
						background: "#1e1e1e",
						color: "#d4d4d4",
						fontFamily: "monospace",
						fontSize: 12,
						lineHeight: 1.6,
						padding: 16,
						borderRadius: 6,
						maxHeight: "calc(100vh - 200px)",
						overflowY: "auto",
						overflowX: "auto",
						whiteSpace: "pre-wrap",
						wordBreak: "break-all",
					}}
				>
					{log || "（日志为空）"}
				</pre>
			)}
		</Drawer>
	);
}
