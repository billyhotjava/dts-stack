import { PlusOutlined } from "@ant-design/icons";
import {
	Alert,
	Button,
	Collapse,
	ConfigProvider,
	Divider,
	Form,
	Input,
	InputNumber,
	Modal,
	message,
	Select,
	Space,
	Switch,
	Tag,
	Typography,
} from "antd";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
	type ApiAuthProviderDescriptorDTO,
	type ApiConnectionTestResultDTO,
	type ApiConnectorContractDTO,
	ingestionTaskAPI,
} from "@/api/ingestion";
import connectorsService, { type InfraConnector } from "@/api/services/connectorsService";
import dataSourcesService, {
	type ConnectionTestResult,
	type DataSourceUpdateImpact,
	type DataSourceUpsertPayload,
	type ExcelImportParseResponse,
	type ExcelImportPrepareResponse,
	type InfraDataSource,
	type YonbipOpmCredentialResult,
} from "@/api/services/dataSourcesService";
import { listDepartments } from "@/api/services/deptService";
import jdbcDriversService, { type InfraJdbcDriver } from "@/api/services/jdbcDriversService";
import { Upload } from "@/components/upload";
import { useRouter } from "@/routes/hooks";
import { ConnectorDriverNotice } from "../components/ConnectorDriverNotice";
import type { ApiAuthCatalogProvider } from "../dataSources/helpers";
import {
	asRecord,
	buildApiAuthFieldInput,
	cleanRecord,
	inferConnectorKey,
	isApiSourceType,
	isFileSource,
	isJdbcType,
	jsonObjectValidator,
	normalizeConnectorKey,
	omitReaderType,
	parseJson,
	parseObjectJson,
	readApiAuthConfig,
	readApiAuthProvider,
	readApiAuthSecretRefs,
	readApiBaseUrl,
	readApiConfigPart,
	resolveApiAuthCatalog,
	stringifyJson,
} from "../dataSources/helpers";
import {
	type MqTestResult,
	testKafkaConnection,
} from "./multiSourceIngestionApi";
import YonbipOpmCredentialModal from "./YonbipOpmCredentialModal";

type UploadRequestOption = Parameters<NonNullable<import("antd").UploadProps["customRequest"]>>[0];

const { Text } = Typography;

const CLASSIFICATION_OPTIONS = [
	{ label: "公开", value: "PUBLIC" },
	{ label: "内部", value: "INTERNAL" },
	{ label: "秘密", value: "SECRET" },
	{ label: "机密", value: "CONFIDENTIAL" },
];

const CLASSIFICATION_RANK = Object.fromEntries(
	CLASSIFICATION_OPTIONS.map((option, index) => [option.value, index]),
) as Record<string, number>;

interface ConnectionProfileFormModalProps {
	open: boolean;
	editing: InfraDataSource | null;
	initialConnectorKey?: string;
	onClose: () => void;
	onSaved: () => void;
}

const resolveDriverMatch = (record: InfraDataSource | null, driverList: InfraJdbcDriver[]) => {
	if (!record || !Array.isArray(driverList) || driverList.length === 0) return undefined;
	const props = record.props || {};
	const driverClass = String(props?.driverClass || "")
		.trim()
		.toLowerCase();
	const driverVersion = String(props?.driverVersion || "")
		.trim()
		.toLowerCase();
	if (!driverClass && !driverVersion) return undefined;
	return driverList.find((driver) => {
		const classMatch = driverClass && driver.driverClass && driver.driverClass.trim().toLowerCase() === driverClass;
		const versionMatch =
			driverVersion &&
			(driver.fileName?.trim().toLowerCase() === driverVersion ||
				driver.version?.trim().toLowerCase() === driverVersion);
		return classMatch || versionMatch;
	});
};

const showImpact = (impact: DataSourceUpdateImpact | null) => {
	if (!impact || !impact.connectionChanged) return;
	const affected = impact.affectedTasks ?? 0;
	if (affected <= 0) {
		message.info("数据源连接已更新，未发现关联入湖任务。");
		return;
	}
	Modal.info({
		title: "数据源连接已更新",
		content: (
			<div className="space-y-2">
				<div>已影响入湖任务：{affected} 个。</div>
				<div>已登记接入变更：{impact.changeLogCreated ?? 0} 条。</div>
				<div className="text-xs text-slate-500">请在关联接入任务详情中确认连接变更影响后再运行。</div>
			</div>
		),
	});
};

const buildApiAuthRefName = (fieldName: string) => `${fieldName}Ref`;

export default function ConnectionProfileFormModal({
	open,
	editing,
	initialConnectorKey,
	onClose,
	onSaved,
}: ConnectionProfileFormModalProps) {
	const router = useRouter();
	const [form] = Form.useForm();
	const [saving, setSaving] = useState(false);
	const [connectors, setConnectors] = useState<InfraConnector[]>([]);
	const [connectorsLoading, setConnectorsLoading] = useState(false);
	const [connectorsError, setConnectorsError] = useState<string | null>(null);
	const [drivers, setDrivers] = useState<InfraJdbcDriver[]>([]);
	const [driversLoading, setDriversLoading] = useState(false);
	const [apiContract, setApiContract] = useState<ApiConnectorContractDTO | null>(null);
	const [apiContractLoading, setApiContractLoading] = useState(false);
	const apiContractRef = useRef<ApiConnectorContractDTO | null>(null);
	const apiContractLoadingRef = useRef(false);
	const appliedInitialConnectorRef = useRef<string | null>(null);
	const [apiTesting, setApiTesting] = useState(false);
	const [apiTestResult, setApiTestResult] = useState<ApiConnectionTestResultDTO | null>(null);
	const [draftTesting, setDraftTesting] = useState(false);
	const [draftTestResult, setDraftTestResult] = useState<ConnectionTestResult | null>(null);
	const [kafkaTesting, setKafkaTesting] = useState(false);
	const [kafkaTestResult, setKafkaTestResult] = useState<MqTestResult | null>(null);
	const [deptOptions, setDeptOptions] = useState<{ label: string; value: string }[]>([]);
	const [advancedOpen, setAdvancedOpen] = useState(false);
	const [opmModalOpen, setOpmModalOpen] = useState(false);
	const [pendingOpmResult, setPendingOpmResult] = useState<YonbipOpmCredentialResult | null>(null);
	const [pendingApiPresetDefaults, setPendingApiPresetDefaults] = useState<{
		authProvider: string;
		authConfig: Record<string, any>;
	} | null>(null);

	const [excelModalOpen, setExcelModalOpen] = useState(false);
	const [excelUploading, setExcelUploading] = useState(false);
	const [excelParsing, setExcelParsing] = useState(false);
	const [excelPrepared, setExcelPrepared] = useState<ExcelImportPrepareResponse | null>(null);
	const [excelSheetName, setExcelSheetName] = useState<string | undefined>();
	const [excelHeaderRow, setExcelHeaderRow] = useState(1);
	const [excelDataStartRow, setExcelDataStartRow] = useState(2);
	const [excelDelimiter, setExcelDelimiter] = useState(",");
	const [excelDateFormat, setExcelDateFormat] = useState("yyyy-MM-dd HH:mm:ss");
	const [excelSkipErrors, setExcelSkipErrors] = useState(true);
	const [excelFillMerged, setExcelFillMerged] = useState(false);
	const [excelParseResult, setExcelParseResult] = useState<ExcelImportParseResponse | null>(null);
	const [excelClassification, setExcelClassification] = useState<string>();
	const [excelColumnClassifications, setExcelColumnClassifications] = useState<Record<string, string>>({});

	const loadConnectors = useCallback(async () => {
		setConnectorsLoading(true);
		try {
			const data = await connectorsService.list();
			const records = Array.isArray(data) ? data : [];
			setConnectors(records);
			setConnectorsError(records.length ? null : "连接器目录为空，请先在连接器目录同步内置定义。");
		} catch {
			setConnectors([]);
			setConnectorsError("连接器目录暂不可用，无法确定数据源类型，请稍后重试。");
		} finally {
			setConnectorsLoading(false);
		}
	}, []);

	const loadDrivers = useCallback(async () => {
		setDriversLoading(true);
		try {
			const data = await jdbcDriversService.list();
			setDrivers(Array.isArray(data) ? data : []);
		} catch {
			setDrivers([]);
		} finally {
			setDriversLoading(false);
		}
	}, []);

	const loadDepts = useCallback(async () => {
		try {
			const departments = await listDepartments(undefined, { strict: true });
			const flat = departments.map((department) => ({
				label: department.nameZh || department.code,
				value: department.code,
			}));
			setDeptOptions(flat);
		} catch {
			/* ignore */
		}
	}, []);

	const loadApiContract = useCallback(async () => {
		if (apiContractRef.current || apiContractLoadingRef.current) return;
		apiContractLoadingRef.current = true;
		setApiContractLoading(true);
		try {
			const contract = await ingestionTaskAPI.getApiConnectorContract();
			if (contract?.authProviders?.length) {
				apiContractRef.current = contract;
				setApiContract(contract);
				return;
			}
			const authProviders = await ingestionTaskAPI.getApiAuthProviders();
			const resolved = { ...(contract || {}), authProviders };
			apiContractRef.current = resolved;
			setApiContract(resolved);
		} catch {
			apiContractRef.current = null;
			setApiContract(null);
		} finally {
			apiContractLoadingRef.current = false;
			setApiContractLoading(false);
		}
	}, []);

	// 首次打开时加载字典；后续打开复用缓存
	useEffect(() => {
		if (!open) return;
		void loadConnectors();
		void loadDrivers();
		void loadDepts();
	}, [open, loadConnectors, loadDrivers, loadDepts]);

	// 初始化表单：editing 变化或 open 上升沿都需要刷新
	useEffect(() => {
		if (!open) return;
		setExcelParseResult(null);
		setApiTestResult(null);
		setDraftTestResult(null);
		setKafkaTestResult(null);
		setAdvancedOpen(false);
		setOpmModalOpen(false);
		setPendingOpmResult(null);
		setPendingApiPresetDefaults(null);
		if (!editing) {
			form.resetFields();
			if (initialConnectorKey) {
				form.setFieldsValue({ connectorKey: initialConnectorKey });
			}
			return;
		}
		const props = editing.props || {};
		const apiSource = isApiSourceType(editing.type);
		const isKafka = String(editing.type || "").trim().toLowerCase() === "kafka";
		const existingApiRequestPolicy = apiSource ? readApiConfigPart(props, "requestPolicy") : undefined;
		const extraApiRequestPolicy = (() => {
			if (!existingApiRequestPolicy) return undefined;
			const { allowHttp: _allowHttp, ...rest } = existingApiRequestPolicy;
			return Object.keys(rest).length ? rest : undefined;
		})();
		const extraProps = omitReaderType(editing.props);
		form.setFieldsValue({
			name: editing.name,
			connectorKey: editing.connectorKey || inferConnectorKey(editing.type, props),
			type: editing.type,
			jdbcUrl: editing.jdbcUrl,
			username: editing.username,
			description: editing.description,
			ownerDept: editing.ownerDept,
			readerType: editing.props?.readerType || editing.props?.reader,
			driverClass: editing.props?.driverClass,
			driverVersion: editing.props?.driverVersion,
			propsJson: extraProps ? JSON.stringify(extraProps, null, 2) : "",
			apiBaseUrl: apiSource ? readApiBaseUrl(props) : undefined,
			apiAuthProvider: apiSource ? readApiAuthProvider(props) : undefined,
			apiAuthConfig: apiSource ? readApiAuthConfig(props) : undefined,
			apiAuthSecrets: {},
			apiAuthSecretRefs: apiSource ? readApiAuthSecretRefs(props) : undefined,
			apiDefaultHeadersJson: apiSource ? stringifyJson(readApiConfigPart(props, "defaultHeaders")) : "",
			apiRequestPolicyJson: apiSource ? stringifyJson(extraApiRequestPolicy) : "",
			apiAllowHttp: apiSource ? existingApiRequestPolicy?.allowHttp === true : false,
			apiRateLimitJson: apiSource ? stringifyJson(readApiConfigPart(props, "rateLimit")) : "",
			apiTlsJson: apiSource ? stringifyJson(readApiConfigPart(props, "tls")) : "",
			kafkaBootstrapServers: isKafka ? props.bootstrapServers || props.bootstrap_servers || editing.jdbcUrl : undefined,
			kafkaTopic: isKafka ? props.topic || props.topicName : undefined,
			kafkaConsumerGroup: isKafka ? props.consumerGroup || props.groupId : undefined,
			kafkaSecurityProtocol: isKafka ? props.securityProtocol || "PLAINTEXT" : "PLAINTEXT",
			kafkaSaslMechanism: isKafka ? props.saslMechanism || "PLAIN" : "PLAIN",
			kafkaSaslUsername: isKafka ? props.saslUsername || editing.username : undefined,
			kafkaSaslPassword: undefined,
			classification: props.classification,
		});
	}, [open, editing, form, initialConnectorKey]);

	// drivers 列表加载完后回填 driverId（编辑态）
	useEffect(() => {
		if (!open || !editing || drivers.length === 0) return;
		const match = resolveDriverMatch(editing, drivers);
		if (match?.id) {
			form.setFieldsValue({ driverId: match.id });
		}
	}, [open, editing, drivers, form]);

	const connectorValue = Form.useWatch("connectorKey", form);
	const typeValue = Form.useWatch("type", form);
	const jdbcValue = Form.useWatch("jdbcUrl", form);
	const apiBaseUrlValue = Form.useWatch("apiBaseUrl", form);
	const apiAllowHttpValue = Form.useWatch("apiAllowHttp", form);
	const apiAuthProviderValue = Form.useWatch("apiAuthProvider", form);
	const apiDefaultHeadersJsonValue = Form.useWatch("apiDefaultHeadersJson", form);
	const apiRequestPolicyJsonValue = Form.useWatch("apiRequestPolicyJson", form);
	const apiRateLimitJsonValue = Form.useWatch("apiRateLimitJson", form);
	const apiTlsJsonValue = Form.useWatch("apiTlsJson", form);
	const propsJsonValue = Form.useWatch("propsJson", form);
	const kafkaSecurityProtocolValue = Form.useWatch("kafkaSecurityProtocol", form);

	const apiSource = isApiSourceType(typeValue);
	const kafkaSource = String(typeValue || "").trim().toLowerCase() === "kafka";
	const jdbcRequired = !apiSource && !kafkaSource && isJdbcType(typeValue, jdbcValue);
	const fileSource = isFileSource(typeValue);

	const advancedConfiguredCount = useMemo(() => {
		const candidates = apiSource
			? [apiDefaultHeadersJsonValue, apiRequestPolicyJsonValue, apiRateLimitJsonValue, apiTlsJsonValue, propsJsonValue]
			: [propsJsonValue];
		return candidates.filter((value) => typeof value === "string" && value.trim().length > 0).length;
	}, [
		apiSource,
		apiDefaultHeadersJsonValue,
		apiRequestPolicyJsonValue,
		apiRateLimitJsonValue,
		apiTlsJsonValue,
		propsJsonValue,
	]);

	// API 源类型时按需加载契约
	useEffect(() => {
		if (open && apiSource) void loadApiContract();
	}, [open, apiSource, loadApiContract]);

	const driverOptions = useMemo(
		() =>
			drivers
				.filter((driver) => !driver.missing)
				.map((driver) => ({
					value: driver.id,
					label: `${driver.fileName}${driver.version ? ` (${driver.version})` : ""}${driver.driverClass ? ` · ${driver.driverClass}` : ""}`,
				})),
		[drivers],
	);

	const connectorOptions = useMemo(() => {
		return connectors.map((connector) => ({
			value: connector.connectorKey,
			label: `${connector.name}${connector.defaultEngine ? ` · ${connector.defaultEngine}` : ""}`,
		}));
	}, [connectors]);

	const selectedConnector = useMemo(
		() => connectors.find((item) => item.connectorKey === connectorValue),
		[connectorValue, connectors],
	);
	const connectorUsesCustomDriver = selectedConnector?.driver?.status === "CUSTOM_REQUIRED";
	const connectorDriverBlocked = selectedConnector?.driver?.status === "MISSING";

	const apiAuthProviders = useMemo(() => resolveApiAuthCatalog(apiContract?.authProviders), [apiContract]);

	const selectedApiAuthProvider = useMemo(
		() =>
			apiAuthProviders.find(
				(item) => String(item.id).toLowerCase() === String(apiAuthProviderValue || "none").toLowerCase(),
			),
		[apiAuthProviderValue, apiAuthProviders],
	);

	const bottomHelpNotes = useMemo(() => {
		const notes: string[] = [];
		if (selectedConnector?.description) {
			notes.push(selectedConnector.description);
		}
		if (apiSource && selectedApiAuthProvider) {
			if (selectedApiAuthProvider.description) {
				notes.push(selectedApiAuthProvider.description);
			}
			for (const field of selectedApiAuthProvider.fields || []) {
				if (field.description) {
					notes.push(`${field.label || field.name}：${field.description}`);
				}
			}
		}
		return notes;
	}, [apiSource, selectedApiAuthProvider, selectedConnector?.description]);

	// 切换到 jwtLogin 并挂载完子表单项后再写入 OPM 向导结果，避免 preserve={false} 与字段 initialValue 覆盖回填值
	useEffect(() => {
		if (!pendingOpmResult) return;
		if (String(selectedApiAuthProvider?.id || "").toLowerCase() !== "jwtlogin") return;
		let mergedHeaders: Record<string, any> = { ...pendingOpmResult.defaultHeaders };
		const currentHeadersText = String(form.getFieldValue("apiDefaultHeadersJson") || "").trim();
		if (currentHeadersText) {
			try {
				const parsed = parseJson(currentHeadersText);
				if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
					mergedHeaders = { ...parsed, ...pendingOpmResult.defaultHeaders };
				}
			} catch {
				// 草稿 JSON 语法错误时直接采用最新生成的 OPM 默认请求头
			}
		}
		form.setFieldsValue({
			apiAuthConfig: {
				loginUrl: pendingOpmResult.loginUrl,
				username: "",
				tokenPath: pendingOpmResult.tokenPath,
				expiresInPath: pendingOpmResult.expiresInPath,
				loginMethod: pendingOpmResult.loginMethod,
				loginContentType: pendingOpmResult.loginContentType,
				tokenPlacement: pendingOpmResult.tokenPlacement,
				tokenHeaderName: pendingOpmResult.tokenHeaderName,
			},
			apiAuthSecrets: {
				password: pendingOpmResult.encryptedClientSecret,
			},
			apiDefaultHeadersJson: JSON.stringify(mergedHeaders, null, 2),
		});
		setAdvancedOpen(true);
		setPendingOpmResult(null);
		message.success("已生成用友 OPM 凭据并回填至表单（含默认请求头），请核对 API Base URL 后点击保存");
	}, [pendingOpmResult, selectedApiAuthProvider?.id, form]);

	// 切换到预设 API 连接器（如 erp_yonbip_opm / plm_http / qmis_http）并挂载子表单项后再回填非敏感默认值
	useEffect(() => {
		if (!pendingApiPresetDefaults) return;
		if (
			String(selectedApiAuthProvider?.id || "").toLowerCase() !==
			pendingApiPresetDefaults.authProvider.toLowerCase()
		) {
			return;
		}
		const currentAuthConfig = asRecord(form.getFieldValue("apiAuthConfig")) || {};
		const nextAuthConfig: Record<string, any> = { ...currentAuthConfig };
		let hasUpdates = false;
		Object.entries(pendingApiPresetDefaults.authConfig).forEach(([key, value]) => {
			if (value === undefined || value === null || value === "") return;
			if (form.isFieldTouched(["apiAuthConfig", key])) return;
			nextAuthConfig[key] = value;
			hasUpdates = true;
		});
		if (hasUpdates) {
			form.setFieldsValue({ apiAuthConfig: nextAuthConfig });
		}
		setPendingApiPresetDefaults(null);
	}, [pendingApiPresetDefaults, selectedApiAuthProvider?.id, form]);

	const handleTypeChange = useCallback(
		(type: string) => {
			if (isApiSourceType(type)) {
				form.setFieldsValue({
					driverId: undefined,
					driverClass: undefined,
					driverVersion: undefined,
					jdbcUrl: undefined,
					username: undefined,
					password: undefined,
					readerType: apiContractRef.current?.defaultReaderType || "httpreader",
					apiAuthProvider: form.getFieldValue("apiAuthProvider") || "none",
				});
				return;
			}
			if (!isJdbcType(type, form.getFieldValue("jdbcUrl"))) {
				form.setFieldsValue({ readerType: form.getFieldValue("readerType") || "" });
			}
		},
		[form],
	);

	const applyConnectorDefaults = useCallback(
		(connectorKey?: string) => {
			const connector = connectors.find((item) => item.connectorKey === connectorKey);
			if (!connector) return;
			const nextType = connector.sourceType;
			if (!nextType) return;
			const previousType = form.getFieldValue("type");
			const defaults = asRecord(connector.configSchema?.defaults);
			const nextIsApi = isApiSourceType(nextType);
			const nextFields: Record<string, any> = {
				type: nextType,
				driverId: undefined,
				driverClass:
					connector.driver?.driverClass ||
					(typeof defaults?.driverClass === "string" ? defaults.driverClass : undefined),
				driverVersion:
					connector.driver?.fileName ||
					connector.driver?.version ||
					(typeof defaults?.driverVersion === "string" ? defaults.driverVersion : undefined),
				readerType:
					connectorKey === "http-api" || nextIsApi
						? typeof defaults?.readerType === "string"
							? defaults.readerType
							: apiContractRef.current?.defaultReaderType || "httpreader"
						: typeof defaults?.readerType === "string"
							? defaults.readerType
							: isApiSourceType(previousType)
								? undefined
								: form.getFieldValue("readerType"),
			};
			if (nextIsApi && defaults) {
				const rawAuthType = typeof defaults.authType === "string" ? defaults.authType.trim() : "";
				const matchedProvider = rawAuthType
					? apiAuthProviders.find(
							(item) => item.id.toLowerCase() === rawAuthType.toLowerCase() && item.enabled !== false,
						)
					: undefined;
				const authProviderTouched = form.isFieldTouched("apiAuthProvider");
				if (matchedProvider && !authProviderTouched) {
					nextFields.apiAuthProvider = matchedProvider.id;
				}
				const targetAuthProvider =
					matchedProvider && !authProviderTouched
						? matchedProvider.id
						: String(form.getFieldValue("apiAuthProvider") || matchedProvider?.id || "none");
				const authConfigDefaults: Record<string, any> = {};
				const rawLoginMethod =
					typeof defaults.loginMethod === "string" && defaults.loginMethod.trim()
						? defaults.loginMethod.trim().toUpperCase()
						: typeof defaults.method === "string" && defaults.method.trim()
							? defaults.method.trim().toUpperCase()
							: undefined;
				if (typeof defaults.tokenPath === "string" && defaults.tokenPath.trim()) {
					authConfigDefaults.tokenPath = defaults.tokenPath.trim();
				}
				if (typeof defaults.expiresInPath === "string" && defaults.expiresInPath.trim()) {
					authConfigDefaults.expiresInPath = defaults.expiresInPath.trim();
				}
				if (rawLoginMethod && targetAuthProvider.toLowerCase() === "jwtlogin") {
					authConfigDefaults.loginMethod = rawLoginMethod;
				}
				if (typeof defaults.loginContentType === "string" && defaults.loginContentType.trim()) {
					authConfigDefaults.loginContentType = defaults.loginContentType.trim();
				}
				if (typeof defaults.tokenPlacement === "string" && defaults.tokenPlacement.trim()) {
					authConfigDefaults.tokenPlacement = defaults.tokenPlacement.trim();
				}
				if (typeof defaults.tokenHeaderName === "string" && defaults.tokenHeaderName.trim()) {
					authConfigDefaults.tokenHeaderName = defaults.tokenHeaderName.trim();
				}
				if (typeof defaults.location === "string" && defaults.location.trim()) {
					authConfigDefaults.location = defaults.location.trim();
				}
				if (typeof defaults.scope === "string" && defaults.scope.trim()) {
					authConfigDefaults.scope = defaults.scope.trim();
				}
				if (Object.keys(authConfigDefaults).length > 0) {
					setPendingApiPresetDefaults({
						authProvider: targetAuthProvider,
						authConfig: authConfigDefaults,
					});
				} else {
					setPendingApiPresetDefaults(null);
				}
			} else {
				setPendingApiPresetDefaults(null);
			}
			form.setFieldsValue(nextFields);
			handleTypeChange(nextType);
		},
		[apiAuthProviders, connectors, form, handleTypeChange],
	);

	useEffect(() => {
		if (!open || editing || !initialConnectorKey) {
			appliedInitialConnectorRef.current = null;
			return;
		}
		if (appliedInitialConnectorRef.current === initialConnectorKey) return;
		const currentConnectorKey = form.getFieldValue("connectorKey");
		if (currentConnectorKey && currentConnectorKey !== initialConnectorKey) {
			appliedInitialConnectorRef.current = initialConnectorKey;
			return;
		}
		if (!connectors.some((item) => item.connectorKey === initialConnectorKey)) return;
		appliedInitialConnectorRef.current = initialConnectorKey;
		form.setFieldsValue({ connectorKey: initialConnectorKey });
		applyConnectorDefaults(initialConnectorKey);
	}, [open, editing, initialConnectorKey, connectors, form, applyConnectorDefaults]);

	const handleDriverSelect = (id?: string) => {
		if (!id) return;
		const driver = drivers.find((item) => item.id === id);
		if (!driver) return;
		const next: Record<string, string> = {};
		if (driver.driverClass) next.driverClass = driver.driverClass;
		const versionHint = driver.fileName || driver.version;
		if (versionHint) next.driverVersion = versionHint;
		form.setFieldsValue(next);
	};

	const buildApiSecrets = (
		values: Record<string, any>,
		descriptor?: ApiAuthProviderDescriptorDTO | ApiAuthCatalogProvider,
	) => {
		const secrets: Record<string, any> = {};
		const secretValues = asRecord(values.apiAuthSecrets) || {};
		(descriptor?.fields || []).forEach((field) => {
			if (!field.sensitive || String(field.type || "").toLowerCase() === "secretref") return;
			const value = secretValues[field.name];
			if (typeof value === "string" ? value.trim() : value != null) {
				secrets[field.name] = typeof value === "string" ? value.trim() : value;
			}
		});
		return Object.keys(secrets).length ? secrets : undefined;
	};

	const buildApiProps = (
		values: Record<string, any>,
		baseProps: Record<string, any> | undefined,
		descriptor?: ApiAuthProviderDescriptorDTO | ApiAuthCatalogProvider,
	) => {
		const baseUrl = String(values.apiBaseUrl || "").trim();
		const authProvider = String(values.apiAuthProvider || "none").trim() || "none";
		const defaultHeaders = parseObjectJson(values.apiDefaultHeadersJson, "默认请求头");
		const requestPolicy = parseObjectJson(values.apiRequestPolicyJson, "请求策略");
		const resolvedRequestPolicy = {
			...(requestPolicy || {}),
			allowHttp: typeof values.apiAllowHttp === "boolean" ? values.apiAllowHttp : requestPolicy?.allowHttp === true,
		};
		const rateLimit = parseObjectJson(values.apiRateLimitJson, "限流策略");
		const tls = parseObjectJson(values.apiTlsJson, "TLS 策略");
		const rawAuthConfig = cleanRecord(values.apiAuthConfig);
		const configFieldNames = new Set(
			(descriptor?.fields || [])
				.filter((field) => !field.sensitive || String(field.type || "").toLowerCase() === "secretref")
				.map((field) => field.name),
		);
		let authConfig = cleanRecord(
			configFieldNames.size
				? Object.fromEntries(Object.entries(rawAuthConfig || {}).filter(([key]) => configFieldNames.has(key)))
				: rawAuthConfig,
		);
		if (authProvider === "jwtLogin") {
			const username = String(authConfig?.username ?? "").trim();
			const jwtConfig = {
				...(authConfig || {}),
				...(username ? { loginBodyTemplate: JSON.stringify({ username, password: "{{secrets.password}}" }) } : {}),
				tokenPath: String(authConfig?.tokenPath ?? "").trim() || "access_token",
				loginMethod:
					String(authConfig?.loginMethod ?? "")
						.trim()
						.toUpperCase() || "POST",
			};
			authConfig = jwtConfig;
		}
		const secretFieldNames = new Set(
			(descriptor?.fields || [])
				.filter((field) => field.sensitive && String(field.type || "").toLowerCase() !== "secretref")
				.map((field) => field.name),
		);
		const sameEditingProvider =
			Boolean(editing) &&
			String(readApiAuthProvider(editing?.props) || "none").toLowerCase() === authProvider.toLowerCase();
		const existingSecretRefs =
			cleanRecord(
				Object.fromEntries(
					Object.entries(
						cleanRecord(values.apiAuthSecretRefs) ||
							(sameEditingProvider ? readApiAuthSecretRefs(editing?.props) : {}) ||
							{},
					).filter(([key]) => !secretFieldNames.size || secretFieldNames.has(key)),
				),
			) || {};
		const nextSecretRefs: Record<string, string> = {};
		(descriptor?.fields || []).forEach((field) => {
			if (!field.sensitive || String(field.type || "").toLowerCase() === "secretref") return;
			const value = asRecord(values.apiAuthSecrets)?.[field.name];
			if (typeof value === "string" ? value.trim() : value != null) {
				nextSecretRefs[field.name] = field.name;
			}
		});
		const secretRefs = cleanRecord({ ...existingSecretRefs, ...nextSecretRefs });
		const authRefConfig: Record<string, string> = {};
		(descriptor?.fields || []).forEach((field) => {
			if (!field.sensitive || String(field.type || "").toLowerCase() === "secretref") return;
			const secretRef = secretRefs?.[field.name];
			if (!secretRef) return;
			authRefConfig[buildApiAuthRefName(field.name)] = secretRef;
		});
		const auth =
			authProvider === "none"
				? { provider: "none" }
				: cleanRecord({
						provider: authProvider,
						...(authConfig || {}),
						...authRefConfig,
						...(secretRefs ? { secretRefs } : {}),
					}) || { provider: authProvider };
		const apiNode = {
			baseUrl,
			...(defaultHeaders ? { defaultHeaders } : {}),
			requestPolicy: resolvedRequestPolicy,
			...(rateLimit ? { rateLimit } : {}),
			...(tls ? { tls } : {}),
			auth,
		};
		return {
			...(baseProps || {}),
			baseUrl,
			authProvider,
			auth,
			requestPolicy: resolvedRequestPolicy,
			...(rateLimit ? { rateLimit } : {}),
			...(tls ? { tls } : {}),
			...(defaultHeaders ? { defaultHeaders } : {}),
			api: apiNode,
			readerConfig: {
				...(asRecord(baseProps?.readerConfig) || {}),
				...apiNode,
			},
			connectorType: "api",
			readerType: apiContract?.defaultReaderType || "httpreader",
			sourceCategory: "api",
			contractVersion: apiContract?.contractVersion || baseProps?.contractVersion || "1.0.0",
		};
	};

	const handleApiConnectionTest = async () => {
		try {
			if (!editing?.id) {
				message.warning("请先保存为托管连接");
				return;
			}
			const values = await form.validateFields(["type"]);
			if (!isApiSourceType(values.type)) {
				message.warning("请选择 API 数据源类型后再测试");
				return;
			}
			setApiTesting(true);
			setApiTestResult(null);
			const result = await ingestionTaskAPI.testManagedApiConnection({
				dataSourceId: editing.id,
				resource: { path: "/", method: "GET" },
			});
			setApiTestResult(result);
			if (result?.previewStatus) {
				message.warning(result.message);
			} else if (result?.connected) {
				message.success("API 连接成功");
			} else {
				message.warning(result?.message || result?.advice || "API 连接失败");
			}
		} catch (err: any) {
			message.error(err?.message || "API 连接测试失败");
		} finally {
			setApiTesting(false);
		}
	};

	// S10DC-173: 保存前测试 JDBC 连接配置；结果只在弹窗内展示，不落库
	const handleDraftConnectionTest = async () => {
		try {
			const values = await form.validateFields(["jdbcUrl", "username"]);
			const password = String(form.getFieldValue("password") || "");
			if (!password && !editing?.id) {
				message.warning("请输入密码后再测试连接");
				return;
			}
			const selectedDriver = drivers.find((item) => item.id === form.getFieldValue("driverId"));
			const driverClass = String(form.getFieldValue("driverClass") || selectedDriver?.driverClass || "").trim();
			const driverVersion = String(
				form.getFieldValue("driverVersion") || selectedDriver?.fileName || selectedDriver?.version || "",
			).trim();
			setDraftTesting(true);
			setDraftTestResult(null);
			const result = await dataSourcesService.testDraft({
				jdbcUrl: String(values.jdbcUrl || "").trim(),
				username: String(values.username || "").trim() || undefined,
				password: password || undefined,
				driverClass: driverClass || undefined,
				driverVersion: driverVersion || undefined,
				dataSourceId: editing?.id,
			});
			setDraftTestResult(result || { success: false, message: "未获取到测试结果" });
		} catch (error: any) {
			if (error?.errorFields) return;
			setDraftTestResult({ success: false, message: error?.message || "连接测试请求失败" });
		} finally {
			setDraftTesting(false);
		}
	};

	const handleKafkaConnectionTest = async () => {
		try {
			const values = await form.validateFields(["kafkaBootstrapServers"]);
			setKafkaTesting(true);
			setKafkaTestResult(null);
			const result = await testKafkaConnection({
				sourceDataSourceId: editing?.id,
				bootstrapServers: String(values.kafkaBootstrapServers || "").trim() || undefined,
				topic: String(form.getFieldValue("kafkaTopic") || "").trim() || undefined,
				securityProtocol: String(form.getFieldValue("kafkaSecurityProtocol") || "PLAINTEXT").trim(),
				saslMechanism: String(form.getFieldValue("kafkaSaslMechanism") || "").trim() || undefined,
				saslUsername: String(form.getFieldValue("kafkaSaslUsername") || "").trim() || undefined,
				saslPassword: String(form.getFieldValue("kafkaSaslPassword") || "") || undefined,
			});
			setKafkaTestResult(result);
			if (result?.connected) {
				message.success("Kafka Broker 连接成功");
			} else {
				message.warning(result?.message || "Kafka 连接失败");
			}
		} catch (error: any) {
			if (error?.errorFields) return;
			const msg = error?.response?.data?.message || error?.message || "Kafka 连接测试失败";
			setKafkaTestResult({ connected: false, message: msg });
		} finally {
			setKafkaTesting(false);
		}
	};

	const handleSave = async () => {
		if (connectorDriverBlocked) {
			message.error(selectedConnector?.driver?.message || "连接器驱动未就绪，请联系管理员补充驱动");
			return;
		}
		try {
			const values = await form.validateFields();
			setSaving(true);
			const apiSourceFlag = isApiSourceType(values.type);
			const kafkaSourceFlag = String(values.type || "").trim().toLowerCase() === "kafka";
			const jdbc = !apiSourceFlag && !kafkaSourceFlag && isJdbcType(values.type, values.jdbcUrl);
			let props = values.propsJson ? parseJson(values.propsJson) : undefined;
			const selectedApiDescriptor = apiAuthProviders.find(
				(item) => String(item.id).toLowerCase() === String(values.apiAuthProvider || "none").toLowerCase(),
			);
			if (apiSourceFlag && selectedApiDescriptor?.enabled === false) {
				message.warning("该鉴权方式即将支持，当前运行时暂未开放");
				return;
			}
			if (apiSourceFlag) {
				props = buildApiProps(values, asRecord(props), selectedApiDescriptor);
			} else if (kafkaSourceFlag) {
				props = {
					...(asRecord(props) || {}),
					bootstrapServers: String(values.kafkaBootstrapServers || "").trim(),
					...(values.kafkaTopic?.trim() ? { topic: String(values.kafkaTopic).trim() } : {}),
					...(values.kafkaConsumerGroup?.trim() ? { consumerGroup: String(values.kafkaConsumerGroup).trim() } : {}),
					securityProtocol: String(values.kafkaSecurityProtocol || "PLAINTEXT").trim(),
					...(values.kafkaSaslMechanism?.trim() ? { saslMechanism: String(values.kafkaSaslMechanism).trim() } : {}),
					...(values.kafkaSaslUsername?.trim() ? { saslUsername: String(values.kafkaSaslUsername).trim() } : {}),
					connectorType: "kafka",
					sourceCategory: "stream",
				};
			} else if (values.readerType) {
				props = { ...(props || {}), readerType: values.readerType };
			}
			// Classification is optional; without one the platform registers the source at its default level.
			const classification = values.classification ? String(values.classification).trim().toUpperCase() : "";
			if (classification) props = { ...(props || {}), classification };
			const selectedDriver = drivers.find((item) => item.id === values.driverId);
			const resolvedDriverClass = String(values.driverClass || selectedDriver?.driverClass || "").trim();
			const resolvedDriverVersion = String(
				values.driverVersion || selectedDriver?.fileName || selectedDriver?.version || "",
			).trim();
			if (resolvedDriverClass) props = { ...(props || {}), driverClass: resolvedDriverClass };
			if (resolvedDriverVersion) props = { ...(props || {}), driverVersion: resolvedDriverVersion };
			const apiSecrets = apiSourceFlag ? buildApiSecrets(values, selectedApiDescriptor) : undefined;
			const kafkaSecrets =
				kafkaSourceFlag && values.kafkaSaslPassword
					? { saslPassword: String(values.kafkaSaslPassword), password: String(values.kafkaSaslPassword) }
					: undefined;
			const knownConnectorKeys = connectors.map((item) => item.connectorKey);
			const payload: DataSourceUpsertPayload = {
				name: String(values.name).trim(),
				type: String(values.type).trim(),
				connectorKey:
					normalizeConnectorKey(values.connectorKey, knownConnectorKeys) ||
					inferConnectorKey(values.type, props, knownConnectorKeys),
				jdbcUrl: jdbc ? String(values.jdbcUrl || "").trim() || undefined : undefined,
				username: jdbc
					? String(values.username || "").trim() || undefined
					: kafkaSourceFlag
						? String(values.kafkaSaslUsername || "").trim() || undefined
						: undefined,
				description: String(values.description || "").trim() || undefined,
				ownerDept: String(values.ownerDept || "").trim() || undefined,
				props: props && Object.keys(props).length ? props : undefined,
				secrets: apiSourceFlag
					? apiSecrets
					: kafkaSourceFlag
						? kafkaSecrets
						: values.password
							? { password: values.password }
							: undefined,
			};
			if (editing) {
				const impact = await dataSourcesService.updateWithImpact(editing.id, payload);
				message.success("数据源已更新");
				showImpact(impact || null);
			} else {
				await dataSourcesService.create(payload);
				message.success("数据源已创建");
			}
			onSaved();
			onClose();
		} catch (error: any) {
			if (error?.errorFields) {
				const advancedFieldNames = new Set([
					"apiDefaultHeadersJson",
					"apiRequestPolicyJson",
					"apiRateLimitJson",
					"apiTlsJson",
					"propsJson",
				]);
				const hasAdvancedError = (error.errorFields as Array<{ name?: Array<string | number> }>).some((item) =>
					item.name?.some((part) => advancedFieldNames.has(String(part))),
				);
				if (hasAdvancedError) {
					setAdvancedOpen(true);
				}
				return; // validation error already surfaced by antd
			}
		} finally {
			setSaving(false);
		}
	};

	const resetExcelModal = () => {
		setExcelPrepared(null);
		setExcelParseResult(null);
		setExcelSheetName(undefined);
		setExcelHeaderRow(1);
		setExcelDataStartRow(2);
		setExcelDelimiter(",");
		setExcelDateFormat("yyyy-MM-dd HH:mm:ss");
		setExcelSkipErrors(true);
		setExcelFillMerged(true);
		setExcelClassification(undefined);
		setExcelColumnClassifications({});
	};

	// The level the upload was registered at (the platform default when none was chosen).
	const excelFileLevel = excelPrepared?.classification || excelClassification;

	const openExcelModal = () => {
		resetExcelModal();
		setExcelModalOpen(true);
	};

	const handleExcelUpload = async (options: UploadRequestOption) => {
		const file = options.file as File;
		if (!file) return;
		const maxSize = 200 * 1024 * 1024;
		if (file.size > maxSize) {
			message.error("文件超过 200MB 限制");
			options.onError?.(new Error("file_too_large"));
			return;
		}
		setExcelUploading(true);
		try {
			const resp = await dataSourcesService.excelPrepare(file, excelClassification);
			setExcelPrepared(resp);
			setExcelSheetName(resp.sheets?.[0]?.name);
			message.success("文件已上传，请选择 Sheet 并解析");
			options.onSuccess?.(resp as any);
		} catch (error: any) {
			options.onError?.(error);
		} finally {
			setExcelUploading(false);
		}
	};

	const applyExcelResultToForm = (resp: ExcelImportParseResponse) => {
		const columns = resp.columns || [];
		const readerConfig = {
			path: [resp.csvContainerPath || resp.csvPath],
			column: columns.map((col, index) => ({
				index,
				name: col.name,
				type: col.dataType || "string",
			})),
			fieldDelimiter: excelDelimiter || ",",
			encoding: "UTF-8",
			skipHeader: true,
			fileType: "csv",
		};
		form.setFieldsValue({
			readerType: "txtfilereader",
			classification: excelPrepared?.classification || excelClassification,
			propsJson: JSON.stringify(
				{
					readerConfig,
					classification: excelPrepared?.classification || excelClassification,
					classificationSeal: excelPrepared
						? {
								sealId: excelPrepared.sealId,
								subjectType: "FILE",
								subjectKey: `external-exchange-file:${excelPrepared.fileId}`,
								effectiveLevel: excelPrepared.classification,
								snapshotVersion: excelPrepared.sealVersion,
								checksum: excelPrepared.sealChecksum,
								sealedAt: excelPrepared.sealedAt,
							}
						: undefined,
					fieldClassifications: Object.fromEntries(
						columns.map((column) => [column.name, column.classification || excelClassification]),
					),
				},
				null,
				2,
			),
		});
	};

	const handleExcelParse = async () => {
		if (!excelPrepared?.fileId) {
			message.warning("请先上传 Excel/CSV");
			return;
		}
		setExcelParsing(true);
		try {
			const resp = await dataSourcesService.excelParse({
				fileId: excelPrepared.fileId,
				sheetName: excelSheetName,
				headerRow: excelHeaderRow,
				dataStartRow: excelDataStartRow,
				delimiter: excelDelimiter,
				previewLimit: 20,
				skipErrors: excelSkipErrors,
				fillMerged: excelFillMerged,
				dateFormat: excelDateFormat,
				fieldClassifications: excelColumnClassifications,
				sealClassification: Boolean(excelParseResult),
			});
			setExcelParseResult(resp);
			if (!excelParseResult) {
				setExcelColumnClassifications(
					Object.fromEntries(
						(resp.columns || []).map((column) => [column.name, column.classification || excelPrepared.classification]),
					),
				);
				message.success("字段预览已生成，请确认或升高字段密级");
			} else {
				applyExcelResultToForm(resp);
				message.success("密级已封存，字段配置已填充");
				setExcelModalOpen(false);
			}
		} catch {
			// handled by global interceptor
		} finally {
			setExcelParsing(false);
		}
	};

	const handleApplyYonbipOpmCredentials = (result: YonbipOpmCredentialResult) => {
		setPendingOpmResult(result);
		form.setFieldsValue({ apiAuthProvider: "jwtLogin" });
	};

	return (
		<>
			<Modal
				title={editing ? "编辑数据源" : "新增数据源"}
				open={open}
				width={780}
				centered
				styles={{ body: { maxHeight: "calc(100vh - 180px)", overflowY: "auto", paddingRight: 4 } }}
				onCancel={onClose}
				onOk={handleSave}
				okText="保存"
				confirmLoading={saving}
				okButtonProps={{ disabled: connectorDriverBlocked }}
				footer={(originNode) => (
					<>
						{jdbcRequired ? (
							<Button
								onClick={() => void handleDraftConnectionTest()}
								loading={draftTesting}
								disabled={connectorDriverBlocked || saving}
							>
								测试连接
							</Button>
						) : null}
						{apiSource ? (
							<Button
								onClick={() => void handleApiConnectionTest()}
								loading={apiTesting}
								disabled={!editing?.id}
								title={!editing?.id ? "请先保存为托管连接后再测试" : undefined}
							>
								{editing?.id ? "测试已保存连接" : "请先保存为托管连接"}
							</Button>
						) : null}
						{kafkaSource ? (
							<Button
								onClick={() => void handleKafkaConnectionTest()}
								loading={kafkaTesting}
								disabled={saving}
							>
								测试 Kafka 连接
							</Button>
						) : null}
						{originNode}
					</>
				)}
				destroyOnClose
			>
				<ConfigProvider
					theme={{
						components: {
							Form: { itemMarginBottom: 12, verticalLabelPadding: "0 0 4px" },
							Collapse: { headerPadding: "8px 12px", contentPadding: "12px 12px 0" },
						},
					}}
				>
					<Form layout="vertical" form={form} preserve={false} autoComplete="off">
						<div className="grid gap-x-4 md:grid-cols-12">
							<Form.Item
								name="name"
								label="名称"
								className="md:col-span-4"
								rules={[{ required: true, message: "请输入名称" }]}
							>
								<Input placeholder="例如：ERP 数据库" autoComplete="off" />
							</Form.Item>
							<Form.Item
								name="connectorKey"
								label="连接器"
								className="md:col-span-5"
								rules={[{ required: true, message: "请选择连接器" }]}
							>
								<Select
									options={connectorOptions}
									placeholder={connectorsLoading ? "连接器加载中..." : "请选择连接器"}
									loading={connectorsLoading}
									disabled={connectorsLoading || connectorOptions.length === 0}
									showSearch
									optionFilterProp="label"
									onChange={(value) => applyConnectorDefaults(value)}
								/>
							</Form.Item>
							<Form.Item
								name="type"
								label="源类型"
								className="md:col-span-3"
								tooltip="源类型由连接器目录统一维护，选择连接器后自动填充"
								rules={[{ required: true, message: "请选择连接器以确定源类型" }]}
							>
								<Input disabled placeholder="自动填充" />
							</Form.Item>
						</div>
						{connectorsError ? (
							<Alert
								type="error"
								showIcon
								className="mb-3"
								message="连接器目录不可用"
								description={connectorsError}
								action={
									<Button size="small" onClick={() => void loadConnectors()} loading={connectorsLoading}>
										重新加载
									</Button>
								}
							/>
						) : null}
						<ConnectorDriverNotice
							driver={selectedConnector?.driver}
							onManageDrivers={() => router.push("/foundation/jdbc-drivers")}
						/>
						{apiSource && (
							<>
								<div className="grid gap-x-4 md:grid-cols-12">
									<Form.Item
										name="apiBaseUrl"
										label="API Base URL"
										className="md:col-span-9"
										extra={
											typeof apiBaseUrlValue === "string" &&
											apiBaseUrlValue.trim().toLowerCase().startsWith("http://") &&
											!apiAllowHttpValue
												? "当前为明文 HTTP 地址，如需采集请开启右侧“允许明文 HTTP”开关"
												: undefined
										}
										rules={[
											{ required: true, message: "请输入 API Base URL" },
											{
												validator: async (_: any, value: string) => {
													if (!value) return Promise.resolve();
													try {
														const url = new URL(String(value).trim());
														if (url.protocol !== "http:" && url.protocol !== "https:") {
															return Promise.reject(new Error("仅支持 http/https"));
														}
														return Promise.resolve();
													} catch {
														return Promise.reject(new Error("URL 格式不合法"));
													}
												},
											},
										]}
									>
										<Input placeholder="https://api.example.com" autoComplete="off" />
									</Form.Item>
									<Form.Item
										name="apiAllowHttp"
										label="允许明文 HTTP"
										className="md:col-span-3"
										valuePropName="checked"
										initialValue={false}
									>
										<Switch checkedChildren="允许" unCheckedChildren="禁止" />
									</Form.Item>
								</div>
								<div className="grid gap-x-4 md:grid-cols-12">
									<Form.Item
										name="readerType"
										label="Reader 类型"
										className="md:col-span-4"
										initialValue="httpreader"
										rules={[{ required: true, message: "请输入 Reader 类型" }]}
									>
										<Input disabled placeholder="httpreader" />
									</Form.Item>
									<Form.Item
										name="apiAuthProvider"
										label={
											<span className="inline-flex items-center gap-2">
												<span>鉴权方式</span>
												<Button
													type="link"
													size="small"
													className="h-auto px-0 py-0 text-xs font-normal"
													onClick={() => setOpmModalOpen(true)}
												>
													打开用友 OPM 凭据向导
												</Button>
											</span>
										}
										className="md:col-span-8"
										initialValue="none"
									>
										<Select
											loading={apiContractLoading}
											options={apiAuthProviders.map((item) => ({
												label: item.enabled === false ? `${item.label || item.id}（即将支持）` : item.label || item.id,
												value: item.id,
												disabled: item.enabled === false,
											}))}
											placeholder="选择鉴权方式"
										/>
									</Form.Item>
								</div>
								{selectedApiAuthProvider?.fields?.length ? (
									<div className="mb-3 rounded-lg border border-slate-200/80 bg-slate-50/70 px-3 pt-3">
										<div className="grid gap-x-4 md:grid-cols-2">
											{selectedApiAuthProvider.fields.map((field) => {
												const secretField =
													Boolean(field.sensitive) && String(field.type || "").toLowerCase() !== "secretref";
												return (
													<Form.Item
														key={field.name}
														name={secretField ? ["apiAuthSecrets", field.name] : ["apiAuthConfig", field.name]}
														label={
															secretField && editing
																? `${field.label || field.name}（留空保持不变）`
																: field.label || field.name
														}
														initialValue={!editing && !secretField ? field.defaultValue : undefined}
														rules={[
															{
																required: Boolean(field.required) && (!secretField || !editing),
																message: `请输入${field.label || field.name}`,
															},
														]}
													>
														{buildApiAuthFieldInput(field)}
													</Form.Item>
												);
											})}
										</div>
									</div>
								) : null}
								{apiTestResult ? (
									<Alert
										className="mb-3"
										type={apiTestResult.connected && !apiTestResult.previewStatus ? "success" : "warning"}
										showIcon
										message={apiTestResult.previewStatus ? "样本未验证" : apiTestResult.connected ? "连接成功" : "连接失败"}
										description={
											apiTestResult.previewStatus ? apiTestResult.message : apiTestResult.connected
												? `HTTP ${apiTestResult.httpStatus ?? "-"} · 样本 ${apiTestResult.sampleCount ?? 0} 条 · ${apiTestResult.elapsedMs ?? 0} ms`
												: apiTestResult.advice ||
													apiTestResult.message ||
													apiTestResult.failureCategory ||
													"请检查 API 配置"
										}
									/>
								) : null}
							</>
						)}
						{jdbcRequired && connectorUsesCustomDriver && (
							<>
								<Form.Item
									name="driverId"
									label="JDBC 驱动"
									rules={[{ required: true, message: "请选择管理员已安装的 JDBC 驱动" }]}
								>
									<Select
										options={driverOptions}
										placeholder={driversLoading ? "驱动加载中..." : "选择驱动以自动填充"}
										loading={driversLoading}
										allowClear
										showSearch
										optionFilterProp="label"
										onChange={(value) => handleDriverSelect(value as string)}
									/>
								</Form.Item>
								<div className="grid gap-x-4 md:grid-cols-2">
									<Form.Item name="driverClass" label="驱动主类">
										<Input placeholder="可自动填充，例如：org.postgresql.Driver" />
									</Form.Item>
									<Form.Item name="driverVersion" label="驱动文件/版本">
										<Input placeholder="可填 jar 文件名或版本号" />
									</Form.Item>
								</div>
							</>
						)}
						{jdbcRequired && !connectorUsesCustomDriver ? (
							<>
								<Form.Item name="driverClass" hidden>
									<Input />
								</Form.Item>
								<Form.Item name="driverVersion" hidden>
									<Input />
								</Form.Item>
							</>
						) : null}
						{kafkaSource && (
							<>
								<div className="grid gap-x-4 md:grid-cols-12">
									<Form.Item
										name="kafkaBootstrapServers"
										label="Bootstrap Servers"
										className="md:col-span-7"
										rules={[{ required: true, message: "请输入 Kafka Bootstrap Servers" }]}
									>
										<Input placeholder="例如：127.0.0.1:9092 或 host1:9092,host2:9092" autoComplete="off" />
									</Form.Item>
									<Form.Item
										name="kafkaSecurityProtocol"
										label="安全协议"
										className="md:col-span-5"
										initialValue="PLAINTEXT"
									>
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
								<div className="grid gap-x-4 md:grid-cols-2">
									<Form.Item name="kafkaTopic" label="默认 Topic">
										<Input placeholder="例如：ods-events" autoComplete="off" />
									</Form.Item>
									<Form.Item name="kafkaConsumerGroup" label="Consumer Group">
										<Input placeholder="例如：dts-ingestion-group" autoComplete="off" />
									</Form.Item>
								</div>
								{String(kafkaSecurityProtocolValue || "").includes("SASL") ? (
									<div className="grid gap-x-4 md:grid-cols-3">
										<Form.Item name="kafkaSaslMechanism" label="SASL 机制" initialValue="PLAIN">
											<Select
												options={[
													{ label: "PLAIN", value: "PLAIN" },
													{ label: "SCRAM-SHA-256", value: "SCRAM-SHA-256" },
													{ label: "SCRAM-SHA-512", value: "SCRAM-SHA-512" },
												]}
											/>
										</Form.Item>
										<Form.Item name="kafkaSaslUsername" label="SASL 用户名">
											<Input placeholder="SASL 账号" autoComplete="off" />
										</Form.Item>
										<Form.Item
											name="kafkaSaslPassword"
											label={editing ? "SASL 密码（留空保持不变）" : "SASL 密码"}
										>
											<Input.Password placeholder="******" autoComplete="new-password" />
										</Form.Item>
									</div>
								) : null}
								{kafkaTestResult ? (
									<Alert
										className="mb-3"
										showIcon
										type={kafkaTestResult.connected ? "success" : "error"}
										message={kafkaTestResult.connected ? "Kafka 连接成功" : "Kafka 连接失败"}
										description={
											<div className="text-xs">
												{kafkaTestResult.message ? <div>{kafkaTestResult.message}</div> : null}
												{[
													kafkaTestResult.partitionCount != null ? `分区数 ${kafkaTestResult.partitionCount}` : null,
													kafkaTestResult.topics?.length ? `发现 Topic ${kafkaTestResult.topics.length} 个` : null,
													kafkaTestResult.elapsedMs != null ? `耗时 ${kafkaTestResult.elapsedMs} ms` : null,
												]
													.filter(Boolean)
													.join(" · ")}
											</div>
										}
									/>
								) : null}
							</>
						)}
						{!apiSource && !kafkaSource && (
							<>
								<Form.Item
									name="jdbcUrl"
									label="JDBC URL"
									rules={[{ required: jdbcRequired, message: "请输入 JDBC URL" }]}
								>
									<Input placeholder="jdbc:xxx://host:port/db" autoComplete="off" />
								</Form.Item>
								<div className="grid gap-x-4 md:grid-cols-2">
									<Form.Item
										name="username"
										label="用户名"
										rules={[{ required: jdbcRequired, message: "请输入用户名" }]}
									>
										<Input placeholder="数据库账号" autoComplete="off" />
									</Form.Item>
									<Form.Item
										name="password"
										label={editing ? "密码（留空保持不变）" : "密码"}
										rules={[{ required: jdbcRequired && !editing, message: "请输入密码" }]}
									>
										<Input.Password placeholder="******" autoComplete="new-password" />
									</Form.Item>
								</div>
								{jdbcRequired && draftTestResult ? (
									<Alert
										className="mb-3"
										showIcon
										type={draftTestResult.success ? "success" : "error"}
										message={draftTestResult.success ? "连接测试成功" : "连接测试失败"}
										description={
											<div className="text-xs">
												{draftTestResult.message ? <div>{draftTestResult.message}</div> : null}
												{[
													draftTestResult.elapsedMillis != null ? `耗时 ${draftTestResult.elapsedMillis} ms` : null,
													draftTestResult.engineVersion ? `引擎版本 ${draftTestResult.engineVersion}` : null,
													draftTestResult.driverVersion ? `驱动版本 ${draftTestResult.driverVersion}` : null,
												]
													.filter(Boolean)
													.join(" · ")}
												{draftTestResult.suggestion ? <div>建议：{draftTestResult.suggestion}</div> : null}
											</div>
										}
									/>
								) : null}
							</>
						)}
						{!jdbcRequired && !apiSource && !kafkaSource && (
							<div className={fileSource ? "grid gap-x-4 md:grid-cols-2" : undefined}>
								<Form.Item
									name="readerType"
									label="Reader 类型"
									rules={[{ required: true, message: "请输入 Reader 类型" }]}
								>
									<Input placeholder="例如：excelreader、httpreader" />
								</Form.Item>
								{fileSource && (
									<Form.Item label="字段解析">
										<Space>
											<Button onClick={openExcelModal}>上传 Excel/CSV 并解析</Button>
											{excelParseResult?.columns?.length ? (
												<Text type="secondary">已解析 {excelParseResult.columns.length} 列</Text>
											) : null}
										</Space>
									</Form.Item>
								)}
							</div>
						)}
						<div className="grid gap-x-4 md:grid-cols-2">
							<Form.Item
								name="classification"
								label="源数据密级"
								tooltip="可不选，不选按平台默认“内部”登记。设置后只能升高，不能降低；派生数据会继承全部上游中的最高密级。"
							>
								<Select
									allowClear={!editing?.props?.classification}
									placeholder="未设置（按“内部”登记）"
									options={CLASSIFICATION_OPTIONS.map((option) => ({
										...option,
										disabled:
											Boolean(editing?.props?.classification) &&
											CLASSIFICATION_RANK[option.value] <
												CLASSIFICATION_RANK[String(editing?.props?.classification).toUpperCase()],
									}))}
								/>
							</Form.Item>
							<Form.Item name="ownerDept" label="归属部门">
								<Select
									showSearch
									allowClear
									placeholder="选择归属部门（可选）"
									options={deptOptions}
									filterOption={(input, option) => (option?.label ?? "").toLowerCase().includes(input.toLowerCase())}
								/>
							</Form.Item>
						</div>
						<Form.Item name="description" label="描述">
							<Input.TextArea autoSize={{ minRows: 1, maxRows: 3 }} placeholder="可选" />
						</Form.Item>
						<Collapse
							size="small"
							className="my-1"
							activeKey={advancedOpen ? ["advanced"] : []}
							onChange={(keys) =>
								setAdvancedOpen(Array.isArray(keys) ? keys.includes("advanced") : keys === "advanced")
							}
							items={[
								{
									key: "advanced",
									forceRender: true,
									label: (
										<div className="flex flex-wrap items-center gap-2">
											<span className="font-medium">高级配置</span>
											<Text type="secondary" className="text-xs">
												{apiSource ? "默认请求头、请求/限流/TLS 策略与扩展 JSON（可选）" : "扩展配置 JSON（可选）"}
											</Text>
											{advancedConfiguredCount > 0 ? (
												<Tag color="blue" className="m-0">
													已填 {advancedConfiguredCount} 项
												</Tag>
											) : null}
										</div>
									),
									children: (
										<>
											{apiSource && (
												<>
													<div className="grid gap-x-4 md:grid-cols-2">
														<Form.Item
															name="apiDefaultHeadersJson"
															label="默认请求头 JSON（可选）"
															rules={[{ validator: jsonObjectValidator("默认请求头") }]}
														>
															<Input.TextArea rows={2} placeholder='{"Accept":"application/json"}' />
														</Form.Item>
														<Form.Item
															name="apiRequestPolicyJson"
															label="请求策略 JSON"
															rules={[{ validator: jsonObjectValidator("请求策略") }]}
														>
															<Input.TextArea
																rows={2}
																placeholder='{"connectTimeoutMillis":5000,"readTimeoutMillis":30000}'
															/>
														</Form.Item>
													</div>
													<div className="grid gap-x-4 md:grid-cols-2">
														<Form.Item
															name="apiRateLimitJson"
															label="限流策略 JSON"
															rules={[{ validator: jsonObjectValidator("限流策略") }]}
														>
															<Input.TextArea rows={2} placeholder='{"requestsPerSecond":5,"maxConcurrency":2}' />
														</Form.Item>
														<Form.Item
															name="apiTlsJson"
															label="TLS 策略 JSON"
															rules={[{ validator: jsonObjectValidator("TLS 策略") }]}
														>
															<Input.TextArea rows={2} placeholder='{"verifyTls":true}' />
														</Form.Item>
													</div>
												</>
											)}
											<Form.Item
												name="propsJson"
												label="扩展配置 JSON（可选）"
												rules={[
													{
														validator: async (_: any, value: string) => {
															if (!value) return Promise.resolve();
															try {
																parseJson(value);
																return Promise.resolve();
															} catch {
																return Promise.reject(new Error("JSON 格式错误"));
															}
														},
													},
												]}
											>
												<Input.TextArea rows={apiSource ? 2 : 3} placeholder='{"readerConfig":{"column":["*"]}}' />
											</Form.Item>
										</>
									),
								},
							]}
						/>
						{editing?.lastError && (
							<Text type="danger" className="mt-2 block">
								最近错误：{editing.lastError}
							</Text>
						)}
						{bottomHelpNotes.length > 0 ? (
							<div
								className="mt-3 rounded-md bg-slate-50 px-3 py-2 text-xs text-slate-500"
								data-testid="connection-form-bottom-notes"
							>
								<div className="mb-1 font-medium text-slate-600">配置说明</div>
								<ul className="m-0 list-disc space-y-0.5 pl-4">
									{bottomHelpNotes.map((note) => (
										<li key={note}>{note}</li>
									))}
								</ul>
							</div>
						) : null}
					</Form>
				</ConfigProvider>
			</Modal>

			<Modal
				title="Excel/CSV 字段解析"
				open={excelModalOpen}
				width={640}
				centered
				styles={{ body: { maxHeight: "calc(100vh - 200px)", overflowY: "auto", paddingRight: 4 } }}
				onCancel={() => setExcelModalOpen(false)}
				onOk={handleExcelParse}
				okText={excelParseResult ? "确认密级并应用" : "解析字段预览"}
				okButtonProps={{ disabled: !excelPrepared?.fileId }}
				confirmLoading={excelParsing}
				destroyOnClose
			>
				<ConfigProvider theme={{ components: { Form: { itemMarginBottom: 12, verticalLabelPadding: "0 0 4px" } } }}>
					<Space direction="vertical" style={{ width: "100%" }}>
						<Form layout="vertical">
							<Form.Item label="文件密级" tooltip="可不选，不选按平台默认“内部”登记">
								<Select
									allowClear
									value={excelClassification}
									onChange={(value) => {
										setExcelClassification(value);
										setExcelPrepared(null);
										setExcelParseResult(null);
										setExcelColumnClassifications({});
									}}
									placeholder="未设置（按“内部”登记）"
									options={CLASSIFICATION_OPTIONS}
									disabled={Boolean(excelPrepared)}
								/>
							</Form.Item>
						</Form>
						<Upload
							name="file"
							multiple={false}
							maxCount={1}
							showUploadList={false}
							accept=".xlsx,.xls,.csv"
							customRequest={handleExcelUpload}
							disabled={excelUploading}
						>
							<p className="ant-upload-drag-icon">
								<PlusOutlined />
							</p>
							<p className="ant-upload-text">点击或拖拽上传 Excel/CSV 文件（≤200MB）</p>
							<p className="ant-upload-hint">{excelPrepared?.fileName || "支持 .xlsx / .xls / .csv"}</p>
						</Upload>

						{excelPrepared?.sheets?.length ? (
							<Form layout="vertical">
								<Form.Item label="工作表">
									<Select
										value={excelSheetName}
										onChange={(value) => setExcelSheetName(value)}
										options={excelPrepared.sheets.map((sheet) => ({
											label: sheet.name,
											value: sheet.name,
										}))}
									/>
								</Form.Item>
							</Form>
						) : null}

						{excelParseResult?.columns?.length ? (
							<Form layout="vertical">
								<div className="grid gap-x-4 md:grid-cols-2">
									{excelParseResult.columns.map((column) => (
										<Form.Item key={column.name} label={`${column.label || column.name}（${column.name}）`}>
											<Select
												value={excelColumnClassifications[column.name] || excelFileLevel}
												onChange={(value) =>
													setExcelColumnClassifications((current) => ({ ...current, [column.name]: value }))
												}
												options={CLASSIFICATION_OPTIONS.map((option) => ({
													...option,
													disabled: CLASSIFICATION_RANK[option.value] < CLASSIFICATION_RANK[excelFileLevel || "PUBLIC"],
												}))}
											/>
										</Form.Item>
									))}
								</div>
							</Form>
						) : null}

						<Divider className="my-2" />

						<Form layout="vertical">
							<div className="grid gap-x-4 md:grid-cols-2">
								<Form.Item label="表头行（1-based）">
									<InputNumber
										min={1}
										className="w-full"
										value={excelHeaderRow}
										onChange={(v) => setExcelHeaderRow(v || 1)}
									/>
								</Form.Item>
								<Form.Item label="数据起始行（1-based）">
									<InputNumber
										min={1}
										className="w-full"
										value={excelDataStartRow}
										onChange={(v) => setExcelDataStartRow(v || 2)}
									/>
								</Form.Item>
								<Form.Item label="分隔符">
									<Input value={excelDelimiter} onChange={(e) => setExcelDelimiter(e.target.value || ",")} />
								</Form.Item>
								<Form.Item label="日期格式">
									<Input value={excelDateFormat} onChange={(e) => setExcelDateFormat(e.target.value)} />
								</Form.Item>
								<Form.Item label="合并单元格填充">
									<Switch checked={excelFillMerged} onChange={setExcelFillMerged} />
								</Form.Item>
								<Form.Item label="容错跳过">
									<Switch checked={excelSkipErrors} onChange={setExcelSkipErrors} />
								</Form.Item>
							</div>
						</Form>
					</Space>
				</ConfigProvider>
			</Modal>

			<YonbipOpmCredentialModal
				open={opmModalOpen}
				onClose={() => setOpmModalOpen(false)}
				onApply={handleApplyYonbipOpmCredentials}
			/>
		</>
	);
}
