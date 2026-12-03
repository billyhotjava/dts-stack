import {
	Alert,
	Button,
	Card,
	Checkbox,
	Descriptions,
	Input,
	message,
	Select,
	Space,
	Table,
	Tag,
	Typography,
} from "antd";
import { useCallback, useEffect, useState } from "react";
import {
	type ApiConnectionDiagnosisDTO,
	type ApiDiagnosisCheckDTO,
	type ApiDiagnosticEventsDTO,
	type ApiDiagnosticInfoDTO,
	ingestionTaskAPI,
} from "@/api/ingestion";
import { writeTextToClipboard } from "@/utils/clipboard";
import {
	buildDiagnosisReport,
	buildOpmDiagnosisResource,
	downloadTextFile,
	formatEventLines,
	isValidOpmSignature,
	OPM_DIAGNOSIS_ENDPOINTS,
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
 * 用友 OPM 连接的接口诊断：在 dts-ingestion 容器里按真实采集方式调用一次用友接口，
 * 给出配置检查、取令牌 / 业务调用 / 响应校验各步骤和结论，并可查看、下载最近的 API 诊断日志。
 * 所有内容由后端脱敏，不含密钥、令牌、签名值和业务数据。
 */
export default function ApiConnectionDiagnosticsPanel({
	dataSourceId,
	connectionName,
}: {
	dataSourceId: string;
	connectionName: string;
}) {
	const [info, setInfo] = useState<ApiDiagnosticInfoDTO | null>(null);
	const [infoError, setInfoError] = useState<string | null>(null);
	const [path, setPath] = useState<string>(OPM_DIAGNOSIS_ENDPOINTS[0].path);
	const [body, setBody] = useState("{}");
	const [signature, setSignature] = useState("");
	const [freshLogin, setFreshLogin] = useState(true);
	const [running, setRunning] = useState(false);
	const [result, setResult] = useState<ApiConnectionDiagnosisDTO | null>(null);
	const [runError, setRunError] = useState<string | null>(null);
	const [recent, setRecent] = useState<ApiDiagnosticEventsDTO | null>(null);
	const [recentLoading, setRecentLoading] = useState(false);

	const loadInfo = useCallback(async () => {
		try {
			setInfo(await ingestionTaskAPI.getApiDiagnosticInfo());
			setInfoError(null);
		} catch (error: any) {
			setInfo(null);
			setInfoError(error?.message || "读取 dts-ingestion 版本失败");
		}
	}, []);

	const loadRecent = useCallback(async () => {
		setRecentLoading(true);
		try {
			setRecent(await ingestionTaskAPI.getApiDiagnosticEvents(200));
		} catch (error: any) {
			message.error(error?.message || "读取最近 API 日志失败");
		} finally {
			setRecentLoading(false);
		}
	}, []);

	useEffect(() => {
		void loadInfo();
	}, [loadInfo]);

	const signatureInvalid = signature.trim() !== "" && !isValidOpmSignature(signature);

	const handleRun = async () => {
		if (signatureInvalid) return;
		setRunning(true);
		setRunError(null);
		try {
			const data = await ingestionTaskAPI.diagnoseApiConnection({
				dataSourceId,
				resource: buildOpmDiagnosisResource({ path, body, signature }),
				freshLogin,
			});
			setResult(data);
			void loadRecent();
		} catch (error: any) {
			setRunError(error?.message || "诊断请求失败");
		} finally {
			setRunning(false);
		}
	};

	const report = result ? buildDiagnosisReport(connectionName, info, result) : "";

	const handleCopy = async () => {
		const copied = await writeTextToClipboard(report);
		if (copied) message.success("诊断报告已复制");
		else message.warning("浏览器不允许复制，请使用“下载报告”");
	};

	return (
		<Space direction="vertical" size="middle" className="w-full">
			<Alert
				type="info"
				showIcon
				message="在 dts-ingestion 容器里按采集任务的方式调用一次用友接口，用于排查连接和响应校验问题。"
				description="诊断只调用已登记的用友只读查询接口；结果和日志都已脱敏，不含密钥、令牌、签名值和业务数据，可直接下载发回研发。同一连接两次诊断至少间隔 5 秒。"
			/>

			<Card size="small" title="dts-ingestion 运行版本">
				{info ? (
					<Descriptions size="small" column={2}>
						<Descriptions.Item label="源码提交">
							<Text code>
								{info.sourceRevision === "unknown" ? "未注入（开发环境或旧构建）" : info.sourceRevision.slice(0, 12)}
							</Text>
						</Descriptions.Item>
						<Descriptions.Item label="构建时间戳">{info.buildTimestamp}</Descriptions.Item>
						<Descriptions.Item label="本实例启动于">{info.instanceStartedAt}</Descriptions.Item>
						<Descriptions.Item label="诊断能力">
							{info.capabilities.map((capability) => (
								<Tag key={capability}>{capability}</Tag>
							))}
						</Descriptions.Item>
					</Descriptions>
				) : (
					<Alert
						type="warning"
						showIcon
						message="当前 dts-ingestion 版本不支持页面诊断"
						description={`${infoError || ""}。请升级到带接口诊断的 dts-ingestion 镜像；升级前可使用交付目录里的排查脚本。`}
					/>
				)}
			</Card>

			<Card size="small" title="诊断参数">
				<Space direction="vertical" className="w-full">
					<Space wrap>
						<Text>接口</Text>
						<Select
							value={path}
							onChange={setPath}
							style={{ width: 280 }}
							options={OPM_DIAGNOSIS_ENDPOINTS.map((endpoint) => ({ value: endpoint.path, label: endpoint.label }))}
						/>
						<Checkbox checked={freshLogin} onChange={(event) => setFreshLogin(event.target.checked)}>
							重新登录（不用缓存的令牌）
						</Checkbox>
					</Space>
					<div>
						<Text>请求体原文</Text>
						<Input.TextArea
							value={body}
							onChange={(event) => setBody(event.target.value)}
							autoSize={{ minRows: 1, maxRows: 6 }}
							className="mt-1 font-mono"
						/>
						<Text type="secondary" className="text-xs">
							用友 OPM 首期为严格的 {"{}"}，空格和换行也参与签名计算。
						</Text>
					</div>
					<div>
						<Text>任务业务签名（可选）</Text>
						<Input
							value={signature}
							onChange={(event) => setSignature(event.target.value)}
							placeholder="仅当接入任务为自定义请求体生成了用友业务签名时填写；留空则使用连接默认请求头里的签名"
							status={signatureInvalid ? "error" : undefined}
							className="mt-1 font-mono"
						/>
						{signatureInvalid ? <Text type="danger">签名应为 64 位十六进制</Text> : null}
					</div>
					<Button
						type="primary"
						loading={running}
						disabled={!info || signatureInvalid}
						onClick={() => void handleRun()}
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
								onClick={() => downloadTextFile(`erp-opm-diagnosis-${timestampForFile()}.txt`, report)}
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
						<Button size="small" loading={recentLoading} onClick={() => void loadRecent()}>
							{recent ? "刷新" : "加载"}
						</Button>
						<Button
							size="small"
							disabled={!recent || recent.events.length === 0}
							onClick={() =>
								recent &&
								downloadTextFile(`dts-ingestion-api-events-${timestampForFile()}.log`, formatEventLines(recent.events))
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
							本实例自 {recent.instanceStartedAt} 启动以来最近 {recent.events.length} 条（最多保留 {recent.capacity}{" "}
							条，重启后清空）。连接测试、样本预览和采集任务的 API 调用都会记在这里。
						</Text>
						<pre className={preClass}>{formatEventLines(recent.events) || "（暂无 API 日志）"}</pre>
					</>
				) : (
					<Text type="secondary">点击“加载”查看 dts-ingestion 最近的 API 诊断日志。</Text>
				)}
			</Card>
		</Space>
	);
}
