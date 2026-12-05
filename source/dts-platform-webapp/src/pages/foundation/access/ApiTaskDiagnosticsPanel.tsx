import {
	Alert,
	Button,
	Card,
	Checkbox,
	Descriptions,
	Input,
	message,
	Space,
	Spin,
	Table,
	Tag,
	Typography,
} from "antd";
import { useCallback, useEffect, useMemo, useState } from "react";
import {
	type ApiConnectionDiagnosisDTO,
	type ApiDiagnosisCheckDTO,
	type ApiDiagnosticEventsDTO,
	type ApiDiagnosticInfoDTO,
	type IngestionTaskDTO,
	ingestionTaskAPI,
} from "@/api/ingestion";
import { writeTextToClipboard } from "@/utils/clipboard";
import {
	buildDiagnosisReport,
	downloadTextFile,
	extractTaskApiSummary,
	formatEventLines,
	isValidOpmSignature,
	timestampForFile,
} from "./apiConnectionDiagnosis";

const { Text, Paragraph } = Typography;

const STATUS_TAG: Record<string, { color: string; text: string }> = {
	OK: { color: "green", text: "通过" },
	WARN: { color: "gold", text: "注意" },
	FAIL: { color: "red", text: "失败" },
	INFO: { color: "blue", text: "说明" },
};

function statusTag(status: string) {
	const tag = STATUS_TAG[status] || { color: "default", text: status };
	return <Tag color={tag.color}>{tag.text}</Tag>;
}

const preClass = "m-0 max-h-80 overflow-auto whitespace-pre-wrap break-all rounded bg-slate-50 p-2 text-xs";

/**
 * API 接入任务接口诊断：直接按当前已保存任务的接口路径、请求方法、请求体、业务签名与响应校验配置，
 * 在 dts-ingestion 容器中执行一次只读不落盘探测，返回配置检查、取令牌/业务调用/响应校验步骤与结论。
 * 所有返回内容与日志均由后端脱敏，不含密钥、令牌、签名原文和业务样本数据。
 */
export default function ApiTaskDiagnosticsPanel({
	task,
	disabled = false,
}: {
	task: IngestionTaskDTO;
	disabled?: boolean;
}) {
	const summary = useMemo(() => extractTaskApiSummary(task), [task]);
	const taskId = task.id;
	const taskName = task.name || (taskId != null ? `任务 #${taskId}` : "API 接入任务");
	const dataSourceId = task.sourceDataSourceId;
	const supportsBody = summary.method !== "GET";
	const supportsOpmSignature = summary.method === "POST";

	const [info, setInfo] = useState<ApiDiagnosticInfoDTO | null>(null);
	const [infoLoading, setInfoLoading] = useState(true);
	const [infoError, setInfoError] = useState<string | null>(null);
	const [freshLogin, setFreshLogin] = useState(true);
	const [overrideEnabled, setOverrideEnabled] = useState(false);
	const [bodyOverride, setBodyOverride] = useState(summary.bodyTemplate ?? "");
	const [signatureOverride, setSignatureOverride] = useState("");
	const [running, setRunning] = useState(false);
	const [result, setResult] = useState<ApiConnectionDiagnosisDTO | null>(null);
	const [runError, setRunError] = useState<string | null>(null);
	const [recent, setRecent] = useState<ApiDiagnosticEventsDTO | null>(null);
	const [recentLoading, setRecentLoading] = useState(false);

	const loadInfo = useCallback(async () => {
		setInfoLoading(true);
		try {
			setInfo(await ingestionTaskAPI.getApiDiagnosticInfo());
			setInfoError(null);
		} catch (error: any) {
			setInfo(null);
			setInfoError(error?.message || "读取 dts-ingestion 版本失败");
		} finally {
			setInfoLoading(false);
		}
	}, []);

	const loadRecent = useCallback(
		async (silent = false) => {
			if (!dataSourceId) return;
			setRecentLoading(true);
			try {
				setRecent(await ingestionTaskAPI.getApiDiagnosticEvents(200, dataSourceId));
			} catch (error: any) {
				if (!silent) {
					message.error(error?.message || "读取最近 API 日志失败");
				}
			} finally {
				setRecentLoading(false);
			}
		},
		[dataSourceId],
	);

	useEffect(() => {
		void loadInfo();
	}, [loadInfo]);

	const bodyHasPlaceholder = overrideEnabled && supportsBody && bodyOverride.includes("{{");
	const signatureInvalid =
		overrideEnabled && supportsOpmSignature && signatureOverride.trim() !== "" && !isValidOpmSignature(signatureOverride);

	const blockedReason = disabled
		? "已删除的任务不支持接口诊断。"
		: taskId == null
			? "任务编号无效，无法执行诊断。"
			: !dataSourceId
				? "该任务未关联受管数据源连接，请先在编辑页绑定 API 连接。"
				: !summary.path
					? "该任务尚未配置 API 接口路径，请先编辑任务并保存。"
					: null;

	const canRun = !blockedReason && Boolean(info) && !bodyHasPlaceholder && !signatureInvalid;

	const handleToggleOverride = (checked: boolean) => {
		setOverrideEnabled(checked);
		if (checked && bodyOverride === "" && summary.bodyTemplate) {
			setBodyOverride(summary.bodyTemplate);
		}
	};

	const handleRun = async () => {
		if (!canRun || taskId == null) return;
		setRunning(true);
		setRunError(null);
		try {
			const request = {
				freshLogin,
				...(overrideEnabled && supportsBody ? { bodyTemplateOverride: bodyOverride } : {}),
				...(overrideEnabled && supportsOpmSignature && signatureOverride.trim()
					? { opmBodySignatureOverride: signatureOverride.trim() }
					: {}),
			};
			const data = await ingestionTaskAPI.diagnoseTask(taskId, request);
			setResult(data);
			void loadRecent(true);
		} catch (error: any) {
			setRunError(error?.message || "诊断请求失败");
		} finally {
			setRunning(false);
		}
	};

	const report = result ? buildDiagnosisReport(taskName, info, result) : "";

	const handleCopy = async () => {
		const copied = await writeTextToClipboard(report);
		if (copied) message.success("诊断报告已复制");
		else message.warning("浏览器不允许复制，请使用“下载报告”");
	};

	return (
		<Space direction="vertical" size="middle" className="w-full">
			{blockedReason ? <Alert type="warning" showIcon message={blockedReason} /> : null}

			<Card size="small" title="dts-ingestion 运行版本">
				{infoLoading ? (
					<Space size="small">
						<Spin size="small" />
						<Text type="secondary">正在读取 dts-ingestion 运行版本…</Text>
					</Space>
				) : info ? (
					<Descriptions
						size="small"
						column={{ xs: 1, md: 2 }}
						labelStyle={{ whiteSpace: "nowrap" }}
						contentStyle={{ minWidth: 0, overflowWrap: "anywhere", wordBreak: "break-word" }}
					>
						<Descriptions.Item label="源码提交">
							<Text code>
								{info.sourceRevision === "unknown" ? "未注入（开发环境或旧构建）" : info.sourceRevision.slice(0, 12)}
							</Text>
						</Descriptions.Item>
						<Descriptions.Item label="构建时间戳">{info.buildTimestamp}</Descriptions.Item>
						<Descriptions.Item label="本实例启动于">{info.instanceStartedAt}</Descriptions.Item>
						<Descriptions.Item label="诊断能力">
							<Space size={[4, 4]} wrap>
								{info.capabilities.map((capability) => (
									<Tag key={capability} className="m-0">
										{capability}
									</Tag>
								))}
							</Space>
						</Descriptions.Item>
					</Descriptions>
				) : (
					<Alert
						type="warning"
						showIcon
						message="暂时无法读取 dts-ingestion 诊断版本"
						description={`${infoError || "服务暂不可用或版本不支持"}。请确认 dts-ingestion 已升级到带接口诊断的镜像且服务运行正常；升级前可使用交付目录里的排查脚本。`}
						action={
							<Button size="small" onClick={() => void loadInfo()}>
								重试
							</Button>
						}
					/>
				)}
			</Card>

			<Card size="small" title="待诊断任务接口">
				<Descriptions
					size="small"
					bordered
					column={{ xs: 1, md: 2 }}
					labelStyle={{ width: 120, whiteSpace: "nowrap" }}
					contentStyle={{ minWidth: 0, overflowWrap: "anywhere", wordBreak: "break-word" }}
				>
					<Descriptions.Item label="任务名称">{taskName}</Descriptions.Item>
					<Descriptions.Item label="源连接 ID">
						{dataSourceId ? <Text code className="break-all">{dataSourceId}</Text> : "未关联"}
					</Descriptions.Item>
					<Descriptions.Item label="请求方法">
						<Tag color={summary.method === "GET" ? "blue" : "purple"}>{summary.method}</Tag>
					</Descriptions.Item>
					<Descriptions.Item label="接口路径">
						{summary.path ? <Text code className="break-all">{summary.path}</Text> : <Text type="danger">未配置</Text>}
					</Descriptions.Item>
					<Descriptions.Item label="记录路径">{summary.recordPath || "（根数组）"}</Descriptions.Item>
					<Descriptions.Item label="写入方式">{summary.writeMode}</Descriptions.Item>
					<Descriptions.Item label="响应校验策略">
						{summary.hasResponsePolicy ? <Tag color="green">已配置</Tag> : <Tag>未配置</Tag>}
					</Descriptions.Item>
					{supportsOpmSignature || summary.hasTaskSignature ? (
						<Descriptions.Item label="任务业务签名">
							{summary.hasTaskSignature ? <Tag color="blue">已配置（已脱敏）</Tag> : "未配置（沿用连接默认请求头）"}
						</Descriptions.Item>
					) : null}
				</Descriptions>
			</Card>

			<Card size="small" title="诊断选项">
				<Space direction="vertical" className="w-full">
					<Space wrap>
						<Checkbox checked={freshLogin} onChange={(event) => setFreshLogin(event.target.checked)}>
							重新登录（不用缓存的令牌）
						</Checkbox>
						{supportsBody ? (
							<Checkbox
								checked={overrideEnabled}
								onChange={(event) => handleToggleOverride(event.target.checked)}
							>
								本次临时覆盖请求体 / 业务签名（不修改已保存任务）
							</Checkbox>
						) : null}
					</Space>
					{overrideEnabled && supportsBody ? (
						<>
							<div>
								<Text>请求体原文（仅本次诊断生效）</Text>
								<Input.TextArea
									value={bodyOverride}
									onChange={(event) => setBodyOverride(event.target.value)}
									autoSize={{ minRows: 2, maxRows: 6 }}
									status={bodyHasPlaceholder ? "error" : undefined}
									className="mt-1 font-mono"
								/>
								{bodyHasPlaceholder ? (
									<Text type="danger">诊断请求体不支持模板占位符 {"{{"}</Text>
								) : (
									<Text type="secondary" className="text-xs">
										用友 OPM 签名按字节原文计算，空格和换行均参与签名校验。
									</Text>
								)}
							</div>
							{supportsOpmSignature ? (
								<div>
									<Text>本次业务签名覆盖（可选）</Text>
									<Input
										value={signatureOverride}
										onChange={(event) => setSignatureOverride(event.target.value)}
										placeholder="留空则继续使用任务已保存的业务签名或连接默认请求头签名"
										status={signatureInvalid ? "error" : undefined}
										className="mt-1 font-mono"
									/>
									{signatureInvalid ? <Text type="danger">签名应为 64 位十六进制</Text> : null}
								</div>
							) : null}
						</>
					) : null}
					<Button
						type="primary"
						loading={running}
						disabled={!canRun}
						onClick={() => void handleRun()}
						data-testid="platform-access-task-diagnose-run"
					>
						开始诊断
					</Button>
				</Space>
			</Card>

			{runError ? <Alert type="error" showIcon message="诊断未完成" description={runError} /> : null}

			{result ? (
				<Card
					size="small"
					title="诊断结果"
					extra={
						<Space>
							<Button size="small" onClick={() => void handleCopy()}>
								复制报告
							</Button>
							<Button
								size="small"
								onClick={() =>
									downloadTextFile(`api-task-${taskId ?? "unknown"}-diagnosis-${timestampForFile()}.txt`, report)
								}
							>
								下载报告
							</Button>
						</Space>
					}
				>
					<Space direction="vertical" size="middle" className="w-full">
						<Alert
							type={result.verdict.level}
							showIcon
							message={`${result.verdict.title}（${result.verdict.code}）`}
							description={
								<div>
									<div>责任方：{result.verdict.owner}</div>
									<div>处理建议：{result.verdict.advice}</div>
								</div>
							}
						/>
						<Descriptions size="small" bordered column={3}>
							{result.target?.resourcePath ? (
								<Descriptions.Item label="探测接口" span={2}>
									<Text code>
										{result.target.method || "GET"} {result.target.resourcePath}
									</Text>
								</Descriptions.Item>
							) : null}
							{result.target?.authProvider ? (
								<Descriptions.Item label="认证方式">{result.target.authProvider}</Descriptions.Item>
							) : null}
							<Descriptions.Item label="已连接">{String(result.test?.connected ?? "-")}</Descriptions.Item>
							<Descriptions.Item label="HTTP 状态">{result.test?.httpStatus ?? "-"}</Descriptions.Item>
							<Descriptions.Item label="耗时">
								{result.test?.elapsedMs != null ? `${result.test.elapsedMs} ms` : "-"}
							</Descriptions.Item>
							<Descriptions.Item label="错误码">{result.test?.errorCode || "-"}</Descriptions.Item>
							<Descriptions.Item label="样本条数">{result.test?.sampleCount ?? "-"}</Descriptions.Item>
							<Descriptions.Item label="预览状态">{result.test?.previewStatus || "-"}</Descriptions.Item>
							{result.test?.message ? (
								<Descriptions.Item label="页面报错原文" span={3}>
									{result.test.message}
								</Descriptions.Item>
							) : null}
						</Descriptions>
						<Table<ApiDiagnosisCheckDTO>
							size="small"
							rowKey="item"
							pagination={false}
							title={() => "配置检查"}
							dataSource={result.checks}
							columns={[
								{ title: "检查项", dataIndex: "item", width: 140 },
								{ title: "结果", dataIndex: "status", width: 80, render: (status: string) => statusTag(status) },
								{ title: "说明", dataIndex: "detail" },
							]}
						/>
						{result.steps.map((step) => (
							<Card
								key={step.name}
								size="small"
								type="inner"
								title={
									<Space>
										{statusTag(step.status)}
										{step.name}
										<Text type="secondary">{step.event}</Text>
									</Space>
								}
							>
								{step.note ? <Paragraph className="mb-2">{step.note}</Paragraph> : null}
								{Object.keys(step.fields).length > 0 ? (
									<Descriptions size="small" column={1} bordered>
										{Object.entries(step.fields).map(([key, value]) => (
											<Descriptions.Item key={key} label={key}>
												<Text code className="break-all">
													{value}
												</Text>
											</Descriptions.Item>
										))}
									</Descriptions>
								) : null}
							</Card>
						))}
						<div>
							<Text strong>本次诊断日志</Text>
							<pre className={preClass}>{formatEventLines(result.events) || "（无）"}</pre>
						</div>
					</Space>
				</Card>
			) : null}

			<Card
				size="small"
				title="最近 API 日志"
				extra={
					<Space>
						<Button
							size="small"
							loading={recentLoading}
							disabled={!dataSourceId}
							onClick={() => void loadRecent(false)}
						>
							{recent ? "刷新" : "加载"}
						</Button>
						<Button
							size="small"
							disabled={!recent || recent.events.length === 0}
							onClick={() =>
								recent &&
								downloadTextFile(
									`dts-ingestion-task-${taskId ?? "unknown"}-api-events-${timestampForFile()}.log`,
									formatEventLines(recent.events),
								)
							}
						>
							下载日志
						</Button>
					</Space>
				}
			>
				{recent ? (
					<>
						<Text type="secondary" className="text-xs">
							当前任务所属连接自 {recent.instanceStartedAt} 启动以来最近 {recent.events.length} 条（实例缓冲最多保留{" "}
							{recent.capacity} 条，重启后清空）。
						</Text>
						<pre className={preClass}>{formatEventLines(recent.events) || "（暂无当前连接的 API 日志）"}</pre>
					</>
				) : (
					<Text type="secondary">
						{dataSourceId ? "点击“加载”查看当前任务所属连接的最近 API 日志。" : "该任务未关联受管 API 连接。"}
					</Text>
				)}
			</Card>

			<div className="rounded-md bg-slate-50 px-3 py-2 text-xs text-slate-500">
				<div className="mb-1 font-medium text-slate-600">诊断说明</div>
				<div>
					在 dts-ingestion 容器里按当前已保存的 API 接入任务执行一次只读诊断，最多探测 1 页且不写入 ODS、不推进增量水位；返回内容和日志均已脱敏，不含密钥、令牌、签名原文和业务样本，同一任务两次诊断至少间隔 5 秒。
				</div>
			</div>
		</Space>
	);
}
