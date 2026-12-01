import { Alert, Button, Divider, Form, Input, InputNumber, Modal, message, Select, Space, Table, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useEffect, useState } from "react";
import dataSourcesService, { type InfraDataSource } from "@/api/services/dataSourcesService";
import {
	type MqPreviewMessage,
	type MqPreviewResult,
	type MqPullResult,
	type MqTestResult,
	previewKafkaMessages,
	pullKafkaBatch,
	testKafkaConnection,
} from "./multiSourceIngestionApi";

type Props = {
	open: boolean;
	onClose: () => void;
};

type MqFormValues = {
	sourceDataSourceId?: string;
	bootstrapServers?: string;
	topic?: string;
	consumerGroup?: string;
	securityProtocol?: string;
	saslMechanism?: string;
	saslUsername?: string;
	saslPassword?: string;
	autoOffsetReset?: string;
	targetTable?: string;
	maxBatchSize?: number;
	dataFormat?: string;
};

const extractError = (err: unknown, fallback: string) => {
	const respMsg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
	if (typeof respMsg === "string" && respMsg.trim()) return respMsg.trim();
	if (err instanceof Error && err.message.trim()) return err.message.trim();
	return fallback;
};

export function KafkaMqAccessModal({ open, onClose }: Props) {
	const [form] = Form.useForm<MqFormValues>();
	const [kafkaSources, setKafkaSources] = useState<InfraDataSource[]>([]);
	const [testing, setTesting] = useState(false);
	const [previewing, setPreviewing] = useState(false);
	const [pulling, setPulling] = useState(false);
	const [testResult, setTestResult] = useState<MqTestResult | null>(null);
	const [previewResult, setPreviewResult] = useState<MqPreviewResult | null>(null);
	const [pullResult, setPullResult] = useState<MqPullResult | null>(null);

	const securityProtocol = Form.useWatch("securityProtocol", form) || "PLAINTEXT";

	useEffect(() => {
		if (!open) return;
		setTestResult(null);
		setPreviewResult(null);
		setPullResult(null);
		void dataSourcesService
			.selections({ capability: "INGESTION_SOURCE" })
			.then((res) => {
				const items = Array.isArray(res?.items) ? res.items : [];
				setKafkaSources(items.filter((item) => String(item.type || "").trim().toLowerCase() === "kafka"));
			})
			.catch(() => {
				setKafkaSources([]);
			});
	}, [open]);

	const handleSelectSource = (sourceId?: string) => {
		if (!sourceId) return;
		const matched = kafkaSources.find((item) => item.id === sourceId);
		const props = matched?.props || {};
		form.setFieldsValue({
			bootstrapServers: props.bootstrapServers || props.bootstrap_servers || matched?.jdbcUrl || undefined,
			topic: props.topic || props.topicName || undefined,
			consumerGroup: props.consumerGroup || props.groupId || undefined,
			securityProtocol: props.securityProtocol || "PLAINTEXT",
			saslMechanism: props.saslMechanism || "PLAIN",
			saslUsername: props.saslUsername || matched?.username || undefined,
		});
	};

	const readCommonParams = () => {
		const values = form.getFieldsValue(true) as MqFormValues;
		return {
			sourceDataSourceId: values.sourceDataSourceId || undefined,
			bootstrapServers: values.bootstrapServers?.trim() || undefined,
			topic: values.topic?.trim() || "",
			consumerGroup: values.consumerGroup?.trim() || undefined,
			securityProtocol: values.securityProtocol || "PLAINTEXT",
			saslMechanism: values.saslMechanism || undefined,
			saslUsername: values.saslUsername?.trim() || undefined,
			saslPassword: values.saslPassword || undefined,
			autoOffsetReset: values.autoOffsetReset || "earliest",
		};
	};

	const handleTest = async () => {
		const params = readCommonParams();
		if (!params.sourceDataSourceId && !params.bootstrapServers) {
			message.warning("请选择 Kafka 连接或填写 Bootstrap Servers");
			return;
		}
		setTesting(true);
		setTestResult(null);
		try {
			const res = await testKafkaConnection({
				sourceDataSourceId: params.sourceDataSourceId,
				bootstrapServers: params.bootstrapServers,
				topic: params.topic || undefined,
				securityProtocol: params.securityProtocol,
				saslMechanism: params.saslMechanism,
				saslUsername: params.saslUsername,
				saslPassword: params.saslPassword,
			});
			setTestResult(res);
			if (res.connected) message.success("Kafka 连接测试通过");
			else message.warning(res.message || "Kafka 连接测试失败");
		} catch (err) {
			const msg = extractError(err, "Kafka 连接测试失败");
			setTestResult({ connected: false, message: msg });
			message.error(msg);
		} finally {
			setTesting(false);
		}
	};

	const handlePreview = async () => {
		const params = readCommonParams();
		if (!params.sourceDataSourceId && !params.bootstrapServers) {
			message.warning("请选择 Kafka 连接或填写 Bootstrap Servers");
			return;
		}
		if (!params.topic) {
			message.warning("请输入要预览的 Topic 名称");
			return;
		}
		setPreviewing(true);
		setPreviewResult(null);
		try {
			const res = await previewKafkaMessages({
				...params,
				limit: 10,
			});
			setPreviewResult(res);
			if (res.success) message.success(`已采样 ${res.messageCount ?? 0} 条消息`);
			else message.warning(res.message || "消息预览失败");
		} catch (err) {
			const msg = extractError(err, "消息预览失败");
			setPreviewResult({ success: false, message: msg });
			message.error(msg);
		} finally {
			setPreviewing(false);
		}
	};

	const handlePull = async () => {
		const params = readCommonParams();
		const targetTable = String(form.getFieldValue("targetTable") || "").trim();
		if (!params.sourceDataSourceId && !params.bootstrapServers) {
			message.warning("请选择 Kafka 连接或填写 Bootstrap Servers");
			return;
		}
		if (!params.topic) {
			message.warning("请输入 Topic 名称");
			return;
		}
		if (!targetTable) {
			message.warning("请输入目标 ODS 表名（例如 ods.mq_events）");
			return;
		}
		setPulling(true);
		setPullResult(null);
		try {
			const res = await pullKafkaBatch({
				...params,
				targetTable,
				maxBatchSize: Number(form.getFieldValue("maxBatchSize")) || 200,
				dataFormat: String(form.getFieldValue("dataFormat") || "JSON"),
			});
			setPullResult(res);
			if (res.success) {
				message.success(`拉取完成：写入 ${res.writtenRows} 行至 ${res.targetTable || targetTable}`);
			} else {
				message.warning(res.errorSummary || "消息拉取失败");
			}
		} catch (err) {
			const msg = extractError(err, "单次拉取入湖失败");
			setPullResult({ success: false, fetchedRows: 0, writtenRows: 0, errorRows: 0, errorSummary: msg });
			message.error(msg);
		} finally {
			setPulling(false);
		}
	};

	const previewColumns: ColumnsType<MqPreviewMessage> = [
		{ title: "分区", dataIndex: "partition", width: 68 },
		{ title: "Offset", dataIndex: "offset", width: 92 },
		{ title: "Key", dataIndex: "key", width: 120, ellipsis: true, render: (v) => v || "-" },
		{
			title: "JSON",
			dataIndex: "validJson",
			width: 72,
			render: (v: boolean) => <Tag color={v ? "success" : "default"}>{v ? "有效" : "原始"}</Tag>,
		},
		{ title: "消息内容", dataIndex: "rawValue", ellipsis: true, render: (v) => v || "-" },
	];

	return (
		<Modal
			title="Kafka 消息队列接入（测试 / 预览 / 单次拉取入湖）"
			open={open}
			onCancel={onClose}
			width={860}
			destroyOnClose
			footer={
				<Space>
					<Button onClick={onClose}>关闭</Button>
					<Button onClick={() => void handleTest()} loading={testing} disabled={previewing || pulling}>
						测试连接
					</Button>
					<Button onClick={() => void handlePreview()} loading={previewing} disabled={testing || pulling}>
						消息预览
					</Button>
					<Button type="primary" onClick={() => void handlePull()} loading={pulling} disabled={testing || previewing}>
						单次拉取入湖
					</Button>
				</Space>
			}
		>
			<div className="space-y-4">
				<Form
					form={form}
					layout="vertical"
					initialValues={{
						securityProtocol: "PLAINTEXT",
						saslMechanism: "PLAIN",
						autoOffsetReset: "earliest",
						maxBatchSize: 200,
						dataFormat: "JSON",
					}}
				>
					<div className="grid gap-x-4 md:grid-cols-2">
						<Form.Item name="sourceDataSourceId" label="已托管 Kafka 连接（可选）">
							<Select
								allowClear
								placeholder={kafkaSources.length ? "选择已保存的 Kafka 连接" : "暂无已保存 Kafka 连接，可直接填写地址"}
								onChange={(value) => handleSelectSource(value)}
								options={kafkaSources.map((src) => ({
									label: `${src.name}${src.props?.bootstrapServers ? ` · ${src.props.bootstrapServers}` : ""}`,
									value: src.id,
								}))}
							/>
						</Form.Item>
						<Form.Item name="bootstrapServers" label="Bootstrap Servers">
							<Input placeholder="例如：dts-kafka:9092" autoComplete="off" />
						</Form.Item>
					</div>
					<div className="grid gap-x-4 md:grid-cols-3">
						<Form.Item name="topic" label="Topic">
							<Input placeholder="例如：ods-events" autoComplete="off" />
						</Form.Item>
						<Form.Item name="consumerGroup" label="Consumer Group">
							<Input placeholder="例如：dts-ingestion-group" autoComplete="off" />
						</Form.Item>
						<Form.Item name="securityProtocol" label="安全协议">
							<Select
								options={[
									{ label: "PLAINTEXT", value: "PLAINTEXT" },
									{ label: "SASL_PLAINTEXT", value: "SASL_PLAINTEXT" },
									{ label: "SASL_SSL", value: "SASL_SSL" },
									{ label: "SSL", value: "SSL" },
								]}
							/>
						</Form.Item>
					</div>
					{String(securityProtocol).includes("SASL") ? (
						<div className="grid gap-x-4 md:grid-cols-3">
							<Form.Item name="saslMechanism" label="SASL 机制">
								<Select
									options={[
										{ label: "PLAIN", value: "PLAIN" },
										{ label: "SCRAM-SHA-256", value: "SCRAM-SHA-256" },
										{ label: "SCRAM-SHA-512", value: "SCRAM-SHA-512" },
									]}
								/>
							</Form.Item>
							<Form.Item name="saslUsername" label="SASL 用户名">
								<Input autoComplete="off" />
							</Form.Item>
							<Form.Item name="saslPassword" label="SASL 密码">
								<Input.Password autoComplete="new-password" />
							</Form.Item>
						</div>
					) : null}
					<Divider className="!my-2" />
					<div className="grid gap-x-4 md:grid-cols-4">
						<Form.Item name="targetTable" label="目标 ODS 表" className="md:col-span-2">
							<Input placeholder="例如：ods.mq_events" autoComplete="off" />
						</Form.Item>
						<Form.Item name="dataFormat" label="消息格式">
							<Select
								options={[
									{ label: "JSON 结构化展开", value: "JSON" },
									{ label: "原始报文 (RAW)", value: "RAW" },
								]}
							/>
						</Form.Item>
						<Form.Item name="maxBatchSize" label="单次最大拉取条数">
							<InputNumber min={1} max={10000} className="w-full" />
						</Form.Item>
					</div>
				</Form>

				{testResult ? (
					<Alert
						showIcon
						type={testResult.connected ? "success" : "error"}
						message={testResult.connected ? "Kafka 连接成功" : "Kafka 连接失败"}
						description={
							<div className="space-y-1 text-xs">
								{testResult.message ? <div>{testResult.message}</div> : null}
								<div>
									{[
										testResult.partitionCount != null ? `目标 Topic 分区数：${testResult.partitionCount}` : null,
										testResult.elapsedMs != null ? `耗时：${testResult.elapsedMs} ms` : null,
									]
										.filter(Boolean)
										.join(" · ")}
								</div>
								{testResult.topics?.length ? (
									<div className="flex flex-wrap gap-1 pt-1">
										<Typography.Text type="secondary">可用 Topic（点击填入）：</Typography.Text>
										{testResult.topics.slice(0, 15).map((topic) => (
											<Tag
												key={topic}
												className="cursor-pointer"
												onClick={() => form.setFieldValue("topic", topic)}
											>
												{topic}
											</Tag>
										))}
									</div>
								) : null}
							</div>
						}
					/>
				) : null}

				{pullResult ? (
					<Alert
						showIcon
						type={pullResult.success ? "success" : "error"}
						message={pullResult.success ? "单次拉取入湖完成" : "单次拉取入湖失败"}
						description={
							pullResult.success
								? `目标表：${pullResult.targetTable || "-"} · 拉取 ${pullResult.fetchedRows} 条 · 写入 ${pullResult.writtenRows} 行 · 解析异常 ${pullResult.errorRows} 行`
								: pullResult.errorSummary || "请检查 Topic 与目标表配置"
						}
					/>
				) : null}

				{previewResult ? (
					<div className="space-y-2">
						<Alert
							showIcon
							type={previewResult.success ? "info" : "error"}
							message={
								previewResult.success
									? `采样 ${previewResult.messageCount ?? 0} 条消息（分区数 ${previewResult.partitionCount ?? 0}）`
									: previewResult.message || "消息预览失败"
							}
							description={
								previewResult.inferredColumns?.length
									? `识别字段：${previewResult.inferredColumns.join("、")}`
									: undefined
							}
						/>
						{previewResult.messages?.length ? (
							<Table<MqPreviewMessage>
								size="small"
								rowKey={(row) => `${row.partition}-${row.offset}`}
								columns={previewColumns}
								dataSource={previewResult.messages}
								pagination={false}
								scroll={{ x: 640, y: 220 }}
							/>
						) : null}
					</div>
				) : null}
			</div>
		</Modal>
	);
}
