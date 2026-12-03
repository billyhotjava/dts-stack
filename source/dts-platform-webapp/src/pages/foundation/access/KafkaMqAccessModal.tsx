import { Alert, Button, Divider, Form, Input, InputNumber, Modal, message, Select, Space, Table, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useEffect, useState } from "react";
import {
	type DefaultDestinationStatus,
	type IngestionTaskDTO,
	ingestionTaskAPI,
} from "@/api/ingestion";
import { createIngestionTask } from "@/api/platformApi";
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
import { resolveCreatedTaskId } from "./shared/ingestionFormHelpers";

type Props = {
	open: boolean;
	onClose: () => void;
	onTaskSaved?: () => void;
};

type MqFormValues = {
	selectedTaskId?: number;
	taskName?: string;
	sourceDataSourceId?: string;
	bootstrapServers?: string;
	topic?: string;
	consumerGroup?: string;
	securityProtocol?: string;
	saslMechanism?: string;
	saslUsername?: string;
	saslPassword?: string;
	sslTruststoreLocation?: string;
	sslTruststorePassword?: string;
	sslKeystoreLocation?: string;
	sslKeystorePassword?: string;
	sslKeyPassword?: string;
	autoOffsetReset?: string;
	targetTable?: string;
	maxBatchSize?: number;
	dataFormat?: string;
	primaryKeyColumns?: string;
};

const parsePrimaryKeyColumns = (raw?: unknown): string[] => {
	if (Array.isArray(raw)) {
		return raw
			.flatMap((item) => String(item || "").split(/[,;，\n]+/))
			.map((item) => item.trim())
			.filter(Boolean);
	}
	return String(raw || "")
		.split(/[,;，\n]+/)
		.map((item) => item.trim())
		.filter(Boolean);
};

const KAFKA_TASK_TYPES = new Set(["kafka", "mq", "mq_kafka", "kafka_stream", "kafkareader"]);

const isKafkaTask = (task: IngestionTaskDTO) => {
	const type = String(task.sourceType || "").trim().toLowerCase();
	const cfgType = String(task.sourceConfig?.connectorType || task.sourceConfig?.sourceCategory || "").trim().toLowerCase();
	return KAFKA_TASK_TYPES.has(type) || cfgType === "kafka";
};

export const buildKafkaTaskCreatePayload = (
	values: MqFormValues,
	defaultDestination: DefaultDestinationStatus | null,
) => {
	const topic = String(values.topic || "").trim();
	const targetTable = String(values.targetTable || "").trim();
	const bootstrapServers = String(values.bootstrapServers || "").trim() || undefined;
	const consumerGroup = String(values.consumerGroup || "").trim() || undefined;
	const securityProtocol = values.securityProtocol || "PLAINTEXT";
	const dataFormat = String(values.dataFormat || "JSON").toUpperCase();
	const maxBatchSize = Number(values.maxBatchSize) || 200;
	const autoOffsetReset = values.autoOffsetReset || "earliest";
	const fallbackName = `kafka_${topic.replace(/[^a-zA-Z0-9_-]+/g, "_")}`;
	const taskName = String(values.taskName || "").trim() || fallbackName;
	const primaryKeyColumns = parsePrimaryKeyColumns(values.primaryKeyColumns);
	const sslTruststoreLocation = String(values.sslTruststoreLocation || "").trim() || undefined;
	const sslKeystoreLocation = String(values.sslKeystoreLocation || "").trim() || undefined;
	const sourceConfig: Record<string, unknown> = {
		connectorType: "kafka",
		sourceCategory: "kafka",
		topic,
		targetTable,
		dataFormat,
		maxBatchSize,
		autoOffsetReset,
		securityProtocol,
		...(bootstrapServers ? { bootstrapServers } : {}),
		...(consumerGroup ? { consumerGroup, groupId: consumerGroup } : {}),
		...(securityProtocol.includes("SASL") && values.saslMechanism ? { saslMechanism: values.saslMechanism } : {}),
		...(securityProtocol.includes("SASL") && values.saslUsername?.trim()
			? { saslUsername: values.saslUsername.trim() }
			: {}),
		...(securityProtocol.includes("SSL") && sslTruststoreLocation ? { sslTruststoreLocation } : {}),
		...(securityProtocol.includes("SSL") && sslKeystoreLocation ? { sslKeystoreLocation } : {}),
		...(primaryKeyColumns.length ? { primaryKeyColumns } : {}),
	};
	return {
		name: taskName,
		description: `Kafka Topic ${topic} 微批接入至 ${targetTable}`,
		source: {
			...(values.sourceDataSourceId ? { dataSourceId: values.sourceDataSourceId } : {}),
			type: "kafka",
			config: sourceConfig,
		},
		destination: {
			usePlatformDefault: true,
			type: defaultDestination?.writerType || "postgresqlwriter",
			config: {
				...(defaultDestination?.dataSourceId ? { targetDataSourceId: defaultDestination.dataSourceId } : {}),
				table: [targetTable],
			},
		},
		sync: {
			mode: "KAFKA_STREAM",
		},
		streams: {
			selection: "manual" as const,
			include: [topic],
		},
		airflow: { enabled: false },
		runNow: false,
		draft: true,
	};
};

const extractError = (err: unknown, fallback: string) => {
	const respMsg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
	if (typeof respMsg === "string" && respMsg.trim()) return respMsg.trim();
	if (err instanceof Error && err.message.trim()) return err.message.trim();
	return fallback;
};

export function KafkaMqAccessModal({ open, onClose, onTaskSaved }: Props) {
	const [form] = Form.useForm<MqFormValues>();
	const [kafkaSources, setKafkaSources] = useState<InfraDataSource[]>([]);
	const [kafkaTasks, setKafkaTasks] = useState<IngestionTaskDTO[]>([]);
	const [defaultDestination, setDefaultDestination] = useState<DefaultDestinationStatus | null>(null);
	const [testing, setTesting] = useState(false);
	const [previewing, setPreviewing] = useState(false);
	const [savingTask, setSavingTask] = useState(false);
	const [pulling, setPulling] = useState(false);
	const [testResult, setTestResult] = useState<MqTestResult | null>(null);
	const [previewResult, setPreviewResult] = useState<MqPreviewResult | null>(null);
	const [pullResult, setPullResult] = useState<MqPullResult | null>(null);
	const [savedTaskNotice, setSavedTaskNotice] = useState<{ id: number; name: string } | null>(null);

	const securityProtocol = Form.useWatch("securityProtocol", form) || "PLAINTEXT";
	const selectedTaskId = Form.useWatch("selectedTaskId", form);

	useEffect(() => {
		if (!open) return;
		setTestResult(null);
		setPreviewResult(null);
		setPullResult(null);
		setSavedTaskNotice(null);
		void Promise.allSettled([
			dataSourcesService.selections({ capability: "INGESTION_SOURCE" }),
			ingestionTaskAPI.getTasks({ page: 0, size: 200 }),
			ingestionTaskAPI.getDefaultDestinationStatus(),
		]).then(([sourcesRes, tasksRes, destRes]) => {
			if (sourcesRes.status === "fulfilled") {
				const items = Array.isArray(sourcesRes.value?.items) ? sourcesRes.value.items : [];
				setKafkaSources(
					items.filter((item) => {
						const type = String(item.type || "").trim().toLowerCase();
						const connectorKey = String(item.connectorKey || "").trim().toLowerCase();
						return KAFKA_TASK_TYPES.has(type) || KAFKA_TASK_TYPES.has(connectorKey);
					}),
				);
			} else {
				setKafkaSources([]);
			}
			if (tasksRes.status === "fulfilled") {
				const items = Array.isArray(tasksRes.value?.content) ? tasksRes.value.content : [];
				setKafkaTasks(items.filter(isKafkaTask));
			} else {
				setKafkaTasks([]);
			}
			if (destRes.status === "fulfilled") {
				setDefaultDestination(destRes.value || null);
			} else {
				setDefaultDestination(null);
			}
		});
	}, [open]);

	const handleSelectExistingTask = (taskId?: number) => {
		if (!taskId) {
			setSavedTaskNotice(null);
			return;
		}
		const matched = kafkaTasks.find((item) => item.id === taskId);
		if (!matched) return;
		const cfg = matched.sourceConfig || {};
		const destTables = Array.isArray(matched.destinationConfig?.table) ? matched.destinationConfig.table : [];
		const targetFromMapping = Array.isArray(matched.tableMapping) ? matched.tableMapping[0]?.target : undefined;
		form.setFieldsValue({
			selectedTaskId: taskId,
			taskName: matched.name,
			sourceDataSourceId: matched.sourceDataSourceId || undefined,
			bootstrapServers: cfg.bootstrapServers || cfg.bootstrap_servers || undefined,
			topic: cfg.topic || cfg.topicName || undefined,
			consumerGroup: cfg.consumerGroup || cfg.groupId || undefined,
			securityProtocol: cfg.securityProtocol || "PLAINTEXT",
			saslMechanism: cfg.saslMechanism || "PLAIN",
			saslUsername: cfg.saslUsername || undefined,
			sslTruststoreLocation: cfg.sslTruststoreLocation || cfg["ssl.truststore.location"] || undefined,
			sslKeystoreLocation: cfg.sslKeystoreLocation || cfg["ssl.keystore.location"] || undefined,
			autoOffsetReset: cfg.autoOffsetReset || "earliest",
			targetTable: cfg.targetTable || targetFromMapping || destTables[0] || undefined,
			dataFormat: cfg.dataFormat || "JSON",
			maxBatchSize: Number(cfg.maxBatchSize) || 200,
			primaryKeyColumns: parsePrimaryKeyColumns(cfg.primaryKeyColumns || cfg.primaryKey).join(", ") || undefined,
		});
	};

	const applySourceDefaults = (resolved?: InfraDataSource | null) => {
		if (!resolved) return;
		const props = resolved.props || {};
		const bootstrapServers = props.bootstrapServers || props.bootstrap_servers || resolved.jdbcUrl;
		const topic = props.topic || props.topicName;
		const consumerGroup = props.consumerGroup || props.groupId;
		const securityProtocol = props.securityProtocol || "PLAINTEXT";
		const saslMechanism = props.saslMechanism || "PLAIN";
		const saslUsername = props.saslUsername || resolved.username;
		const sslTruststoreLocation = props.sslTruststoreLocation || props["ssl.truststore.location"];
		const sslKeystoreLocation = props.sslKeystoreLocation || props["ssl.keystore.location"];
		const primaryKeyColumns = parsePrimaryKeyColumns(props.primaryKeyColumns || props.primaryKey).join(", ");
		form.setFieldsValue({
			...(bootstrapServers ? { bootstrapServers } : {}),
			...(topic ? { topic } : {}),
			...(consumerGroup ? { consumerGroup } : {}),
			securityProtocol,
			saslMechanism,
			...(saslUsername ? { saslUsername } : {}),
			...(sslTruststoreLocation ? { sslTruststoreLocation } : {}),
			...(sslKeystoreLocation ? { sslKeystoreLocation } : {}),
			...(primaryKeyColumns ? { primaryKeyColumns } : {}),
		});
	};

	const handleSelectSource = async (sourceId?: string) => {
		if (!sourceId) return;
		const matched = kafkaSources.find((item) => item.id === sourceId);
		const hasConnectionProps =
			Boolean(matched?.props && Object.keys(matched.props).length > 0) || Boolean(matched?.jdbcUrl);
		if (hasConnectionProps) {
			applySourceDefaults(matched);
			return;
		}
		if (typeof dataSourcesService.detail !== "function") {
			return;
		}
		try {
			const detail = await dataSourcesService.detail(sourceId);
			if (!detail || form.getFieldValue("sourceDataSourceId") !== sourceId) {
				return;
			}
			setKafkaSources((prev) =>
				prev.map((item) => (item.id === sourceId ? { ...item, ...detail } : item)),
			);
			applySourceDefaults(detail);
		} catch {
			// Gracefully keep existing form fields when detail endpoint is unavailable.
		}
	};

	const readCommonParams = () => {
		const values = form.getFieldsValue(true) as MqFormValues;
		const protocol = values.securityProtocol || "PLAINTEXT";
		const usesSsl = protocol.includes("SSL");
		return {
			sourceDataSourceId: values.sourceDataSourceId || undefined,
			bootstrapServers: values.bootstrapServers?.trim() || undefined,
			topic: values.topic?.trim() || "",
			consumerGroup: values.consumerGroup?.trim() || undefined,
			securityProtocol: protocol,
			saslMechanism: values.saslMechanism || undefined,
			saslUsername: values.saslUsername?.trim() || undefined,
			saslPassword: values.saslPassword || undefined,
			...(usesSsl && values.sslTruststoreLocation?.trim()
				? { sslTruststoreLocation: values.sslTruststoreLocation.trim() }
				: {}),
			...(usesSsl && values.sslTruststorePassword ? { sslTruststorePassword: values.sslTruststorePassword } : {}),
			...(usesSsl && values.sslKeystoreLocation?.trim()
				? { sslKeystoreLocation: values.sslKeystoreLocation.trim() }
				: {}),
			...(usesSsl && values.sslKeystorePassword ? { sslKeystorePassword: values.sslKeystorePassword } : {}),
			...(usesSsl && values.sslKeyPassword ? { sslKeyPassword: values.sslKeyPassword } : {}),
			autoOffsetReset: values.autoOffsetReset || "earliest",
		};
	};

	const createAndBindKafkaTask = async (): Promise<number | null> => {
		const values = form.getFieldsValue(true) as MqFormValues;
		const topic = String(values.topic || "").trim();
		const targetTable = String(values.targetTable || "").trim();
		if (!values.sourceDataSourceId) {
			message.warning("保存或绑定 Kafka 采集任务请先选择已托管 Kafka 连接");
			return null;
		}
		if (!topic) {
			message.warning("请输入 Topic 名称");
			return null;
		}
		if (!targetTable) {
			message.warning("请输入目标 ODS 表名（例如 ods.mq_events）");
			return null;
		}
		const payload = buildKafkaTaskCreatePayload(values, defaultDestination);
		const created = await createIngestionTask(payload);
		const createdTaskId = resolveCreatedTaskId(created);
		if (!createdTaskId) {
			throw new Error("Kafka 采集任务创建成功但未返回有效任务 ID");
		}
		const createdDto: IngestionTaskDTO = {
			id: createdTaskId,
			name: payload.name,
			sourceType: "kafka",
			sourceDataSourceId: values.sourceDataSourceId,
			sourceConfig: payload.source.config,
			destinationType: payload.destination.type,
			destinationConfig: payload.destination.config,
			syncMode: "KAFKA_STREAM",
			status: "draft",
		};
		setKafkaTasks((prev) => [createdDto, ...prev.filter((item) => item.id !== createdTaskId)]);
		form.setFieldsValue({ selectedTaskId: createdTaskId, taskName: payload.name });
		setSavedTaskNotice({ id: createdTaskId, name: payload.name });
		onTaskSaved?.();
		return createdTaskId;
	};

	const handleSaveTask = async () => {
		setSavingTask(true);
		try {
			const createdTaskId = await createAndBindKafkaTask();
			if (createdTaskId) {
				message.success(`已保存为 Kafka 采集任务（#${createdTaskId}）`);
			}
		} catch (err) {
			message.error(extractError(err, "保存 Kafka 采集任务失败"));
		} finally {
			setSavingTask(false);
		}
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
			const testPayload = {
				sourceDataSourceId: params.sourceDataSourceId,
				bootstrapServers: params.bootstrapServers,
				topic: params.topic || undefined,
				securityProtocol: params.securityProtocol,
				saslMechanism: params.saslMechanism,
				saslUsername: params.saslUsername,
				saslPassword: params.saslPassword,
				...(params.sslTruststoreLocation ? { sslTruststoreLocation: params.sslTruststoreLocation } : {}),
				...(params.sslTruststorePassword ? { sslTruststorePassword: params.sslTruststorePassword } : {}),
				...(params.sslKeystoreLocation ? { sslKeystoreLocation: params.sslKeystoreLocation } : {}),
				...(params.sslKeystorePassword ? { sslKeystorePassword: params.sslKeystorePassword } : {}),
				...(params.sslKeyPassword ? { sslKeyPassword: params.sslKeyPassword } : {}),
			};
			const res = await testKafkaConnection(testPayload);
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
			const boundTaskId = selectedTaskId ?? (await createAndBindKafkaTask());
			if (!boundTaskId) {
				return;
			}
			const primaryKeyColumns = parsePrimaryKeyColumns(form.getFieldValue("primaryKeyColumns"));
			const pullPayload = {
				taskId: boundTaskId,
				...params,
				targetTable,
				targetDataSourceId: defaultDestination?.dataSourceId || undefined,
				maxBatchSize: Number(form.getFieldValue("maxBatchSize")) || 200,
				dataFormat: String(form.getFieldValue("dataFormat") || "JSON"),
				...(primaryKeyColumns.length ? { primaryKeyColumns } : {}),
			};
			const res = await pullKafkaBatch(pullPayload);
			setPullResult(res);
			if (res.success) {
				message.success(`拉取完成（任务 #${boundTaskId}）：写入 ${res.writtenRows} 行至 ${res.targetTable || targetTable}`);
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

	const busy = testing || previewing || pulling || savingTask;

	return (
		<Modal
			title="Kafka 消息队列接入（测试 / 预览 / 任务保存 / 单次拉取入湖）"
			open={open}
			onCancel={onClose}
			width={880}
			destroyOnClose
			footer={
				<Space wrap>
					<Button onClick={onClose}>关闭</Button>
					<Button onClick={() => void handleTest()} loading={testing} disabled={busy && !testing}>
						测试连接
					</Button>
					<Button onClick={() => void handlePreview()} loading={previewing} disabled={busy && !previewing}>
						消息预览
					</Button>
					<Button onClick={() => void handleSaveTask()} loading={savingTask} disabled={busy && !savingTask}>
						保存为采集任务
					</Button>
					<Button type="primary" onClick={() => void handlePull()} loading={pulling} disabled={busy && !pulling}>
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
						<Form.Item name="selectedTaskId" label="关联已有 Kafka 任务（留空将自动新建）">
							<Select
								allowClear
								showSearch
								optionFilterProp="label"
								placeholder={kafkaTasks.length ? "选择已有 Kafka 采集任务" : "暂无 Kafka 任务，保存或拉取时自动创建"}
								onChange={(value) => handleSelectExistingTask(value)}
								options={kafkaTasks
									.filter((task): task is IngestionTaskDTO & { id: number } => typeof task.id === "number")
									.map((task) => ({
										label: `#${task.id} · ${task.name}${task.sourceConfig?.topic ? ` (${task.sourceConfig.topic})` : ""}`,
										value: task.id,
									}))}
							/>
						</Form.Item>
						<Form.Item name="taskName" label="采集任务名称">
							<Input placeholder="留空按 Topic 自动生成，例如：kafka_ods_events" autoComplete="off" />
						</Form.Item>
					</div>
					<div className="grid gap-x-4 md:grid-cols-2">
						<Form.Item name="sourceDataSourceId" label="已托管 Kafka 连接（保存/拉取必填）">
							<Select
								allowClear
								placeholder={kafkaSources.length ? "选择已保存的 Kafka 连接" : "暂无已保存 Kafka 连接，测试/预览可直接填地址"}
								onChange={(value) => void handleSelectSource(value)}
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
					<div className="grid gap-x-4 md:grid-cols-4">
						<Form.Item name="topic" label="Topic">
							<Input placeholder="例如：ods-events" autoComplete="off" />
						</Form.Item>
						<Form.Item name="consumerGroup" label="Consumer Group">
							<Input placeholder="例如：dts-ingestion-group" autoComplete="off" />
						</Form.Item>
						<Form.Item name="autoOffsetReset" label="起始偏移策略">
							<Select
								options={[
									{ label: "earliest（最早）", value: "earliest" },
									{ label: "latest（最新）", value: "latest" },
								]}
							/>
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
					{String(securityProtocol).includes("SSL") ? (
						<div className="grid gap-x-4 md:grid-cols-2">
							<Form.Item name="sslTruststoreLocation" label="SSL Truststore 路径（可选）">
								<Input placeholder="例如：/etc/kafka/certs/kafka.truststore.jks" autoComplete="off" />
							</Form.Item>
							<Form.Item name="sslTruststorePassword" label="SSL Truststore 密码（可选）">
								<Input.Password autoComplete="new-password" />
							</Form.Item>
							<Form.Item name="sslKeystoreLocation" label="SSL Keystore 路径（可选，mTLS）">
								<Input placeholder="例如：/etc/kafka/certs/kafka.keystore.jks" autoComplete="off" />
							</Form.Item>
							<Form.Item name="sslKeystorePassword" label="SSL Keystore 密码（可选）">
								<Input.Password autoComplete="new-password" />
							</Form.Item>
							<Form.Item name="sslKeyPassword" label="SSL 私钥密码（可选）">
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
					<Form.Item
						name="primaryKeyColumns"
						label="业务主键列（启用增量更新 Upsert，逗号分隔）"
						extra="留空按 (_mq_topic, _mq_partition, _mq_offset) 幂等追加去重；填写业务主键列后将基于唯一索引执行 ON CONFLICT DO UPDATE。"
					>
						<Input placeholder="可选，例如：order_id 或 tenant_id,order_id" autoComplete="off" />
					</Form.Item>
				</Form>

				{savedTaskNotice ? (
					<Alert
						showIcon
						type="success"
						message={`已绑定 Kafka 采集任务 #${savedTaskNotice.id}（${savedTaskNotice.name}）`}
						description="任务已写入数据接入任务列表，后续拉取与实时微批将复用该任务的 Offset Checkpoint。"
					/>
				) : null}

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
								? `任务 #${pullResult.taskId ?? selectedTaskId ?? "-"} · 目标表：${pullResult.targetTable || "-"} · 拉取 ${pullResult.fetchedRows} 条 · 写入 ${pullResult.writtenRows} 行 · 解析异常 ${pullResult.errorRows} 行`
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
