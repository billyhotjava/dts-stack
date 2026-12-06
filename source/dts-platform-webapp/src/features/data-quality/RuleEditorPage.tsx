import { QualitySqlPreflight } from "./QualitySqlPreflight";
import { Alert, Button, Card, Form, Input, Radio, Select, Space, Switch } from "antd";
import { useEffect, useMemo, useRef, useState } from "react";
import { useNavigate, useParams, useSearchParams } from "react-router";
import { toast } from "sonner";
import {
	createQualityRule,
	listCleansingFunctions,
	listQualityRules,
	listQualityTemplates,
	previewTemplateSQL,
	type QualityCleansingFunction,
	updateQualityRule,
} from "@/api/platformApi";
import { ManagePermissionHint, QualityEmpty, QualityPageHeading } from "./QualityShared";
import { buildQualityRulePayload, qualityPath } from "./qualityRoutes";
import { displayName, type QualityRule, type QualityTemplate, toList } from "./qualityTypes";
import { bindTemplateTargetTable } from "./templateBindings";
import { useDefaultLakeDatasets } from "./useDefaultLakeDatasets";
import { useQualityMaintainerAccess } from "./useQualityAccess";
import { sanitizeModelingReturnTo } from "@/features/modeling/navigation/modelingReturnPath";

type RuleForm = {
	name: string;
	code?: string;
	type: string;
	severity: string;
	datasetId?: string;
	category?: string;
	description?: string;
	owner?: string;
	dataLevel?: string;
	executor?: string;
	frequencyCron?: string;
	enabled: boolean;
	publishNow: boolean;
	alertEnabled?: boolean;
	alertOwnerLogin?: string;
	sql?: string;
	templateParams?: string;
	fieldRefs?: string[];
	cleansingFunctions?: string[];
	cleansingParams?: Record<string, string>;
};

type LoadedRuleIdentity = {
	ruleId: string;
	version: number;
	versionId: string;
};

type LoadedTemplateIdentity = {
	templateId: string;
	sequence: number;
};

const TYPE_OPTIONS = ["COMPLETENESS", "CONSISTENCY", "ACCURACY", "UNIQUENESS", "TIMELINESS", "VALIDITY", "CONFORMITY", "STANDARD_DERIVED"].map((value) => ({ value, label: displayName(value) }));
const TYPE_OPTION_VALUES = new Set(TYPE_OPTIONS.map((item) => item.value));

const normalizeStringArray = (raw: unknown): string[] => {
	const out = new Set<string>();
	const pushText = (text: string) => {
		for (const part of text.split(",")) {
			const trimmed = part.trim();
			if (trimmed) out.add(trimmed);
		}
	};
	if (Array.isArray(raw)) {
		for (const item of raw) {
			if (item != null) pushText(String(item));
		}
	} else if (typeof raw === "string" && raw.trim()) {
		pushText(raw);
	}
	return Array.from(out);
};

const parseRuleDefinition = (rule?: QualityRule): Record<string, unknown> => {
	const raw = rule?.latestVersion?.definition ?? rule?.definition;
	if (!raw) return {};
	if (typeof raw === "object" && !Array.isArray(raw)) {
		return { ...(raw as Record<string, unknown>) };
	}
	if (typeof raw === "string") {
		try {
			const parsed = JSON.parse(raw);
			if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
				return parsed as Record<string, unknown>;
			}
		} catch {
			return {};
		}
	}
	return {};
};

const extractCleansingCodes = (def: Record<string, unknown>): string[] => {
	const out = new Set<string>();
	const collect = (val: unknown) => {
		if (!val) return;
		if (typeof val === "object" && !Array.isArray(val)) {
			const obj = val as Record<string, unknown>;
			collect(obj.code ?? obj.functionCode ?? obj.functionCodes);
			return;
		}
		for (const item of normalizeStringArray(val)) {
			out.add(item.toUpperCase());
		}
	};
	collect(def.cleansingFunctions);
	collect(def.cleansingFunctionCode);
	collect(def.cleansingFunction);
	collect(def.cleansingModel);
	return Array.from(out);
};

const extractCleansingParams = (def: Record<string, unknown>): Record<string, string> => {
	const out: Record<string, string> = {};
	const collectMap = (candidate: unknown) => {
		if (!candidate || typeof candidate !== "object" || Array.isArray(candidate)) return;
		for (const [k, v] of Object.entries(candidate as Record<string, unknown>)) {
			if (!k.trim() || v == null) continue;
			const text = Array.isArray(v) ? v.map((item) => String(item)).join(",") : String(v);
			if (text.trim()) out[k.trim()] = text.trim();
		}
	};
	collectMap(def.cleansingParams);
	if (!out.default_value && out.defaultValue) {
		out.default_value = out.defaultValue;
	}
	if (extractCleansingCodes(def).length > 0) {
		for (const key of ["default_value", "target", "aliases"] as const) {
			const raw = def[key];
			if (!out[key] && raw != null) {
				const text = Array.isArray(raw) ? raw.map((item) => String(item)).join(",") : String(raw);
				if (text.trim()) out[key] = text.trim();
			}
		}
	}
	return out;
};

const extractFieldRefs = (def: Record<string, unknown>, bindings?: QualityRule["bindings"]): string[] => {
	const fromBinding = normalizeStringArray(bindings?.[0]?.fieldRefs);
	if (fromBinding.length > 0) return fromBinding;
	const fromDef = normalizeStringArray([
		...normalizeStringArray(def.fieldRefs),
		...normalizeStringArray(def.targetColumns),
		...normalizeStringArray(def.column),
		...normalizeStringArray(def.columnName),
		...normalizeStringArray(def.columns),
	]);
	if (fromDef.length > 0) return fromDef;
	const params = def.params;
	if (params && typeof params === "object" && !Array.isArray(params)) {
		const p = params as Record<string, unknown>;
		return normalizeStringArray([...normalizeStringArray(p.column), ...normalizeStringArray(p.columns)]);
	}
	return [];
};

export function RuleEditorPage() {
	const { ruleId } = useParams();
	const [searchParams] = useSearchParams();
	const linkedDatasetId = searchParams.get("datasetId") || undefined;
	const linkedTemplateId = searchParams.get("templateId") || undefined;
	const workflowReturnTo = sanitizeModelingReturnTo(searchParams.get("returnTo"));
	const navigate = useNavigate();
	const canManage = useQualityMaintainerAccess();
	const { datasets, loading: datasetsLoading, message, lakeName } = useDefaultLakeDatasets();
	const [form] = Form.useForm<RuleForm>();
	const draftSql = Form.useWatch("sql", form);
	const draftDatasetId = Form.useWatch("datasetId", form);
	const [saving, setSaving] = useState(false);
	const [loading, setLoading] = useState(Boolean(ruleId));
	const [loadError, setLoadError] = useState("");
	const [selectedTemplate, setSelectedTemplate] = useState<QualityTemplate>();
	const [originalRule, setOriginalRule] = useState<QualityRule>();
	const [cleansingFunctions, setCleansingFunctions] = useState<QualityCleansingFunction[]>([]);
	const [previewSql, setPreviewSql] = useState("");
	const [previewing, setPreviewing] = useState(false);
	const originalDefinition = useRef<Record<string, unknown>>({});
	const loadSequence = useRef(0);
	const activeRuleId = useRef(ruleId);
	const loadedRuleIdentity = useRef<LoadedRuleIdentity>();
	const templateLoadSequence = useRef(0);
	const activeTemplateId = useRef(linkedTemplateId);
	const loadedTemplateIdentity = useRef<LoadedTemplateIdentity>();
	activeRuleId.current = ruleId;
	activeTemplateId.current = linkedTemplateId;
	const isEditing = Boolean(ruleId);
	const isLoadedRuleCurrent = (operationRuleId: string, operationRule: QualityRule | undefined) => {
		const loadedIdentity = loadedRuleIdentity.current;
		return Boolean(
			operationRule &&
				activeRuleId.current === operationRuleId &&
				String(operationRule.id) === operationRuleId &&
				(!operationRule.latestVersion?.ruleId || String(operationRule.latestVersion.ruleId) === operationRuleId) &&
				loadedIdentity?.ruleId === operationRuleId &&
				loadedIdentity.version === Number(operationRule.latestVersion?.version) &&
				loadedIdentity.versionId === String(operationRule.latestVersion?.id || ""),
		);
	};
	const isTemplateSelectionCurrent = (
		operationTemplateId: string | undefined,
		operationTemplate: QualityTemplate | undefined,
	) => {
		const loadedIdentity = loadedTemplateIdentity.current;
		if (activeTemplateId.current !== operationTemplateId) return false;
		if (!operationTemplateId) return !operationTemplate && !loadedIdentity;
		return Boolean(
			!activeRuleId.current &&
				operationTemplate &&
				String(operationTemplate.id) === operationTemplateId &&
				loadedIdentity?.templateId === operationTemplateId &&
				loadedIdentity.sequence === templateLoadSequence.current,
		);
	};
	const currentTemplate = isTemplateSelectionCurrent(linkedTemplateId, selectedTemplate) ? selectedTemplate : undefined;

	useEffect(() => {
		if (typeof listCleansingFunctions !== "function") return;
		let cancelled = false;
		void Promise.resolve(listCleansingFunctions())
			.then((response) => {
				if (!cancelled) setCleansingFunctions(toList<QualityCleansingFunction>(response));
			})
			.catch(() => {
				if (!cancelled) setCleansingFunctions([]);
			});
		return () => {
			cancelled = true;
		};
	}, []);

	useEffect(() => {
		const requestedRuleId = ruleId;
		const sequence = ++loadSequence.current;
		loadedRuleIdentity.current = undefined;
		originalDefinition.current = {};
		setOriginalRule(undefined);
		setLoadError("");
		setPreviewSql("");
		form.resetFields();
		if (!requestedRuleId) {
			setLoading(false);
			form.setFieldsValue({
				type: "COMPLETENESS",
				severity: "MEDIUM",
				enabled: true,
				publishNow: true,
				alertEnabled: true,
				alertOwnerLogin: "",
				datasetId: linkedDatasetId,
				templateParams: "{}",
				fieldRefs: [],
				cleansingFunctions: [],
				cleansingParams: {},
			});
			return;
		}
		setLoading(true);
		setLoadError("");
		void listQualityRules()
			.then((response) => {
				if (sequence !== loadSequence.current || activeRuleId.current !== requestedRuleId) return;
				const rule = toList<QualityRule>(response).find((item) => String(item.id) === requestedRuleId);
				if (!rule) throw new Error("未找到需要编辑的规则");
				if (linkedDatasetId && rule.datasetId !== linkedDatasetId) {
					throw new Error("该规则不属于当前模型构建资产，不能在此上下文编辑");
				}
				const version = Number(rule.latestVersion?.version);
				if (
					!Number.isSafeInteger(version) ||
					version <= 0 ||
					(rule.latestVersion?.ruleId && String(rule.latestVersion.ruleId) !== requestedRuleId)
				) {
					throw new Error("规则当前版本信息不完整，无法安全编辑");
				}
				loadedRuleIdentity.current = {
					ruleId: requestedRuleId,
					version,
					versionId: String(rule.latestVersion?.id || ""),
				};
				setOriginalRule(rule);
				const parsedDef = parseRuleDefinition(rule);
				originalDefinition.current = parsedDef;
				let sql = "";
				if (typeof parsedDef.sql === "string") {
					sql = parsedDef.sql;
				} else if (typeof rule.latestVersion?.definition === "string" && !rule.latestVersion.definition.trim().startsWith("{")) {
					sql = rule.latestVersion.definition;
				}
				form.setFieldsValue({
					name: rule.name || "",
					code: rule.code,
					type: rule.type || "COMPLETENESS",
					severity: rule.severity || "MEDIUM",
					datasetId: rule.datasetId,
					category: rule.category,
					description: rule.description,
					owner: rule.owner,
					dataLevel: rule.dataLevel,
					executor: rule.executor,
					frequencyCron: rule.frequencyCron,
					enabled: rule.enabled !== false,
					publishNow: true,
					alertEnabled: rule.alertEnabled !== false,
					alertOwnerLogin: rule.alertOwnerLogin || "",
					sql,
					fieldRefs: extractFieldRefs(parsedDef, rule.bindings),
					cleansingFunctions: extractCleansingCodes(parsedDef),
					cleansingParams: extractCleansingParams(parsedDef),
				});
			})
			.catch((error) => {
				if (sequence !== loadSequence.current || activeRuleId.current !== requestedRuleId) return;
				const message = error instanceof Error ? error.message : "规则加载失败";
				loadedRuleIdentity.current = undefined;
				setOriginalRule(undefined);
				setLoadError(message);
				toast.error(message);
			})
			.finally(() => {
				if (sequence === loadSequence.current && activeRuleId.current === requestedRuleId) setLoading(false);
			});
	}, [form, linkedDatasetId, ruleId]);

	useEffect(() => {
		const requestedTemplateId = linkedTemplateId;
		const requestedRuleId = ruleId;
		const sequence = ++templateLoadSequence.current;
		loadedTemplateIdentity.current = undefined;
		setSelectedTemplate(undefined);
		setPreviewSql("");
		setPreviewing(false);
		setLoadError("");
		if (!requestedTemplateId || requestedRuleId) return;
		void listQualityTemplates()
			.then((response) => {
				if (
					sequence !== templateLoadSequence.current ||
					activeTemplateId.current !== requestedTemplateId ||
					activeRuleId.current !== requestedRuleId
				) {
					return;
				}
				const template = toList<QualityTemplate>(response).find((item) => String(item.id) === requestedTemplateId);
				if (!template) throw new Error("未找到所选质量规则模板");
				loadedTemplateIdentity.current = { templateId: requestedTemplateId, sequence };
				setSelectedTemplate(template);
				const templateCategory = String(template.category || "").trim().toUpperCase();
				form.setFieldsValue({
					name: template.name ? `${template.name}规则` : "",
					...(TYPE_OPTION_VALUES.has(templateCategory) ? { type: templateCategory } : {}),
					severity: template.severityDefault || "MEDIUM",
					category: template.category,
					description: template.description,
				});
			})
			.catch((error) => {
				if (
					sequence !== templateLoadSequence.current ||
					activeTemplateId.current !== requestedTemplateId ||
					activeRuleId.current !== requestedRuleId
				) {
					return;
				}
				loadedTemplateIdentity.current = undefined;
				const message = error instanceof Error ? error.message : "规则模板加载失败";
				setLoadError(message);
				toast.error(message);
			});
	}, [form, linkedTemplateId, ruleId]);

	const datasetOptions = useMemo(
		() =>
			datasets.map((item) => ({
				value: item.id,
				label: `${item.name}${item.schemaName ? ` · ${item.schemaName}` : ""} · ${item.domainName || "未归属业务域"}`,
			})),
		[datasets],
	);
	const selectedDatasetId = Form.useWatch("datasetId", form);
	const selectedDataset = datasets.find((item) => item.id === selectedDatasetId);
	const selectedCleansingCodes = Form.useWatch("cleansingFunctions", form);
	const selectedCleansingRequiredParams = useMemo(() => {
		const codeSet = new Set(normalizeStringArray(selectedCleansingCodes).map((code) => code.toUpperCase()));
		if (codeSet.size === 0) return [];
		const ordered = new Set<string>();
		for (const fn of cleansingFunctions) {
			if (!codeSet.has(String(fn.code || "").toUpperCase())) continue;
			for (const param of fn.requiredParams || []) {
				const trimmed = String(param || "").trim();
				if (trimmed) ordered.add(trimmed);
			}
		}
		return Array.from(ordered);
	}, [cleansingFunctions, selectedCleansingCodes]);

	const renderTemplate = async (template: QualityTemplate, paramsText: string, datasetId?: string) => {
		const dataset = datasets.find((item) => item.id === datasetId);
		if (!dataset) throw new Error("请先选择默认数据湖资产");
		const params = bindTemplateTargetTable(JSON.parse(paramsText || "{}"), dataset, template.paramSchema);
		const result = await previewTemplateSQL(template.id, params, { datasetId: dataset.id });
		const sql = typeof result === "string" ? result : String((result as { sql?: string })?.sql || "");
		if (!sql.trim()) throw new Error("模板未生成可执行检测 SQL");
		return sql.trim();
	};

	const preview = async () => {
		const operationTemplateId = linkedTemplateId;
		const operationTemplate = selectedTemplate;
		if (
			!operationTemplateId ||
			!operationTemplate ||
			!isTemplateSelectionCurrent(operationTemplateId, operationTemplate)
		) {
			toast.error("规则模板尚未安全加载，请刷新后重试");
			return;
		}
		try {
			setPreviewing(true);
			const values = await form.validateFields(["datasetId", "templateParams"]);
			if (!isTemplateSelectionCurrent(operationTemplateId, operationTemplate)) return;
			const sql = await renderTemplate(operationTemplate, values.templateParams || "{}", values.datasetId);
			if (!isTemplateSelectionCurrent(operationTemplateId, operationTemplate)) return;
			setPreviewSql(sql);
		} catch (error) {
			if (!isTemplateSelectionCurrent(operationTemplateId, operationTemplate)) return;
			toast.error(
				error instanceof SyntaxError
					? "模板参数必须是有效 JSON"
					: error instanceof Error
						? error.message
						: "模板预览失败",
			);
		} finally {
			if (isTemplateSelectionCurrent(operationTemplateId, operationTemplate)) setPreviewing(false);
		}
	};

	const save = async () => {
		const operationRuleId = ruleId;
		const operationRule = originalRule;
		const operationTemplateId = linkedTemplateId;
		const operationTemplate = selectedTemplate;
		if (!canManage || loadError || loading) return;
		if (operationRuleId && !isLoadedRuleCurrent(operationRuleId, operationRule)) {
			toast.error("规则或版本尚未安全加载，请刷新后重试");
			return;
		}
		if (!isTemplateSelectionCurrent(operationTemplateId, operationTemplate)) {
			toast.error("规则模板尚未安全加载，请刷新后重试");
			return;
		}
		try {
			const values = await form.validateFields();
			if (linkedDatasetId && values.datasetId !== linkedDatasetId) {
				throw new Error("模型构建资产不可变更，请返回模型交付流程后重新进入");
			}
			if (
				activeRuleId.current !== operationRuleId ||
				(operationRuleId && !isLoadedRuleCurrent(operationRuleId, operationRule)) ||
				!isTemplateSelectionCurrent(operationTemplateId, operationTemplate)
			) {
				throw new Error("规则、版本或模板已切换，请重新确认后保存");
			}
			setSaving(true);
			let renderedSql = String(values.sql || "").trim();
			let boundTemplateParams: Record<string, unknown> | undefined;
			let templateFieldRefs: string[] = [];
			if (operationTemplateId) {
				if (!operationTemplate) throw new Error("规则模板尚未安全加载，请刷新后重试");
				const targetDatasetId = linkedDatasetId || values.datasetId;
				const targetDataset = datasets.find((item) => item.id === targetDatasetId);
				if (targetDataset) {
					const rawTemplateParams = JSON.parse(values.templateParams || "{}") as Record<string, unknown>;
					boundTemplateParams = bindTemplateTargetTable(
						rawTemplateParams,
						targetDataset,
						operationTemplate.paramSchema,
					);
					templateFieldRefs = normalizeStringArray([
						...normalizeStringArray(boundTemplateParams.column),
						...normalizeStringArray(boundTemplateParams.columns),
					]);
				}
				renderedSql = await renderTemplate(operationTemplate, values.templateParams || "{}", values.datasetId);
			}
			if (
				activeRuleId.current !== operationRuleId ||
				(operationRuleId && !isLoadedRuleCurrent(operationRuleId, operationRule)) ||
				!isTemplateSelectionCurrent(operationTemplateId, operationTemplate)
			) {
				throw new Error("规则、版本或模板已切换，请重新确认后保存");
			}
			const explicitFieldRefs = normalizeStringArray(values.fieldRefs);
			const resolvedFieldRefs = explicitFieldRefs.length > 0 ? explicitFieldRefs : templateFieldRefs;
			const chosenCleansing = normalizeStringArray(values.cleansingFunctions).map((code) => code.toUpperCase());
			const mergedDefinition: Record<string, unknown> = {
				...originalDefinition.current,
				sql: renderedSql,
			};
			if (operationTemplate?.code) {
				mergedDefinition.templateCode = operationTemplate.code;
			}
			if (boundTemplateParams) {
				mergedDefinition.params = boundTemplateParams;
			}
			if (resolvedFieldRefs.length > 0) {
				mergedDefinition.fieldRefs = resolvedFieldRefs;
				delete mergedDefinition.targetColumns;
				delete mergedDefinition.columnName;
				delete mergedDefinition.columns;
				if (resolvedFieldRefs.length === 1) {
					mergedDefinition.column = resolvedFieldRefs[0];
				} else {
					delete mergedDefinition.column;
				}
			} else {
				delete mergedDefinition.fieldRefs;
				delete mergedDefinition.column;
				delete mergedDefinition.targetColumns;
				delete mergedDefinition.columnName;
				delete mergedDefinition.columns;
			}
			delete mergedDefinition.cleansingFunctionCode;
			delete mergedDefinition.cleansingFunction;
			delete mergedDefinition.cleansingModel;
			if (chosenCleansing.length > 0) {
				mergedDefinition.cleansingFunctions = chosenCleansing;
			} else {
				delete mergedDefinition.cleansingFunctions;
			}
			const rawCleansingParams = chosenCleansing.length > 0 ? values.cleansingParams || {} : {};
			const normalizedCleansingParams: Record<string, string> = {};
			for (const [paramKey, paramValue] of Object.entries(rawCleansingParams)) {
				if (
					chosenCleansing.length > 0 &&
					cleansingFunctions.length > 0 &&
					!selectedCleansingRequiredParams.includes(paramKey)
				) {
					continue;
				}
				const trimmed = String(paramValue ?? "").trim();
				if (trimmed) {
					normalizedCleansingParams[paramKey] = trimmed;
				}
			}
			if (Object.keys(normalizedCleansingParams).length > 0) {
				mergedDefinition.cleansingParams = normalizedCleansingParams;
			} else {
				delete mergedDefinition.cleansingParams;
			}
			const payload = {
				...buildQualityRulePayload(
					{
						name: values.name.trim(),
						code: values.code?.trim() || undefined,
						type: values.type,
						severity: values.severity,
						datasetId: linkedDatasetId || values.datasetId,
						category: values.category?.trim() || undefined,
						description: values.description?.trim() || undefined,
						owner: values.owner?.trim() || undefined,
						dataLevel: values.dataLevel?.trim() || undefined,
						executor: values.executor?.trim() || undefined,
						frequencyCron: values.frequencyCron?.trim() || undefined,
						template: operationRule?.template ?? Boolean(operationTemplate),
						enabled: values.enabled,
						publishNow: values.publishNow,
						alertEnabled: values.alertEnabled !== false,
						alertOwnerLogin: values.alertOwnerLogin?.trim() || undefined,
						fieldRefs: resolvedFieldRefs,
						definition: mergedDefinition,
					},
					operationRule,
				),
				...(operationRuleId ? { expectedVersion: loadedRuleIdentity.current?.version } : {}),
			};
			if (operationRuleId) await updateQualityRule(operationRuleId, payload);
			else await createQualityRule(payload);
			if (
				activeRuleId.current !== operationRuleId ||
				!isTemplateSelectionCurrent(operationTemplateId, operationTemplate)
			)
				return;
			toast.success(operationRuleId ? "规则已更新并保存新版本" : "规则已创建");
			navigate(
				workflowReturnTo || (operationRuleId ? qualityPath("rule-detail", { ruleId: operationRuleId }) : qualityPath("rule-list")),
			);
		} catch (error) {
			if ((error as { errorFields?: unknown })?.errorFields) return;
			if (
				activeRuleId.current !== operationRuleId ||
				!isTemplateSelectionCurrent(operationTemplateId, operationTemplate)
			)
				return;
			toast.error(error instanceof Error ? error.message : "规则保存失败");
		} finally {
			setSaving(false);
		}
	};

	if (!loading && (loadError || (isEditing && !originalRule))) {
		return <QualityEmpty description={loadError || "未找到需要编辑的质量规则"} />;
	}

	return (
		<div className="dq-page">
			<QualityPageHeading
				title={isEditing ? "编辑质量规则" : "新建质量规则"}
				actions={<ManagePermissionHint canManage={canManage} />}
			/>
			{message ? <Alert showIcon type="warning" message="默认数据湖资产不可用" description={message} /> : null}
			<Card loading={loading} title="规则定义">
				<Form form={form} layout="vertical" style={{ maxWidth: 860 }}>
					<Space align="start" size={16} wrap style={{ width: "100%" }}>
						<Form.Item
							name="name"
							label="规则名称"
							rules={[{ required: true, message: "请输入规则名称" }]}
							style={{ width: 360 }}
						>
							<Input placeholder="例如：订单主键完整性" />
						</Form.Item>
						<Form.Item name="code" label="规则编码" style={{ width: 260 }}>
							<Input placeholder="可选，例如 order_pk_not_null" />
						</Form.Item>
					</Space>
					<Space align="start" size={16} wrap style={{ width: "100%" }}>
						<Form.Item name="type" label="质量维度" rules={[{ required: true }]} style={{ width: 220 }}>
							<Select options={TYPE_OPTIONS} />
						</Form.Item>
						<Form.Item name="severity" label="严重性" rules={[{ required: true }]} style={{ width: 220 }}>
							<Select
								options={["LOW", "MEDIUM", "HIGH", "CRITICAL"].map((value) => ({
									value,
									label: displayName(value),
								}))}
							/>
						</Form.Item>
						<Form.Item name="dataLevel" label="数据分层" style={{ width: 220 }}>
							<Input placeholder="可选，例如 D2" />
						</Form.Item>
					</Space>
					<Form.Item name="description" label="规则说明">
						<Input.TextArea rows={2} />
					</Form.Item>
					<Space align="start" size={16} wrap style={{ width: "100%" }}>
						<Form.Item name="category" label="规则分类" style={{ width: 200 }}>
							<Input />
						</Form.Item>
						<Form.Item name="owner" label="负责人" style={{ width: 200 }}>
							<Input />
						</Form.Item>
						<Form.Item label="执行方式" style={{ width: 260 }}>
							<Input value="使用检测资产的数据源" disabled />
						</Form.Item>
						<Form.Item name="executor" hidden>
							<Input />
						</Form.Item>
						<Form.Item name="frequencyCron" label="调度表达式" style={{ width: 200 }}>
							<Input placeholder="可选，例如每天凌晨执行" />
						</Form.Item>
					</Space>
					<Form.Item
						name="datasetId"
						label={`检测对象（${lakeName}）`}
						rules={[{ required: true, message: "请选择默认数据湖资产" }]}
					>
						<Select
							showSearch
							optionFilterProp="label"
							loading={datasetsLoading}
							disabled={Boolean(message) || Boolean(linkedDatasetId)}
							options={datasetOptions}
							placeholder="选择数据资产"
							onChange={() => setPreviewSql("")}
						/>
					</Form.Item>
					{currentTemplate ? (
						<Card
							size="small"
							title={`模板：${currentTemplate.name || currentTemplate.code || currentTemplate.id}`}
							style={{ marginBottom: 16 }}
						>
							<Space direction="vertical" size={12} style={{ width: "100%" }}>
								{currentTemplate.description ? <div className="dq-muted">{currentTemplate.description}</div> : null}
								<Alert
									showIcon
									type="info"
									message={`目标表自动绑定：${selectedDataset?.hiveTable || selectedDataset?.tableName || "请先选择数据资产"}`}
								/>
								<pre className="dq-code-block">
									{JSON.stringify(currentTemplate.paramSchema || { params: [] }, null, 2)}
								</pre>
								<Form.Item
									name="templateParams"
									label="模板参数（JSON）"
									rules={[{ required: true, message: "请输入模板参数" }]}
									style={{ marginBottom: 0 }}
								>
									<Input.TextArea rows={6} className="dq-code-block" onChange={() => setPreviewSql("")} />
								</Form.Item>
								<Button loading={previewing} disabled={!canManage} onClick={() => void preview()}>
									预览渲染 SQL
								</Button>
								{previewSql ? <pre className="dq-code-block">{previewSql}</pre> : null}
							</Space>
						</Card>
					) : (
						<Form.Item name="sql" label="检测 SQL" rules={[{ required: true, message: "请输入检测 SQL" }]}>
							<Input.TextArea
								rows={10}
								placeholder="SELECT * FROM public.your_table WHERE column_name IS NULL"
								className="dq-code-block"
							/>
						</Form.Item>
					)}
					<QualitySqlPreflight datasetId={draftDatasetId} sql={currentTemplate ? previewSql : draftSql} disabled={!canManage || saving || loading} />
					<Card size="small" title="关联数据清洗模型（可选）" style={{ marginBottom: 16 }}>
						<Space direction="vertical" size={8} style={{ width: "100%" }}>
							<Form.Item name="fieldRefs" label="目标清洗字段（可选，模板规则自动带出）">
								<Select
									mode="tags"
									allowClear
									placeholder="目标清洗字段列名（模板规则会自动带出）"
								/>
							</Form.Item>
							<Form.Item name="cleansingFunctions" label="关联清洗模型（可选）">
								<Select
									mode="multiple"
									allowClear
									showSearch
									optionFilterProp="label"
									placeholder="留空则按质量规则模板自动匹配"
									options={cleansingFunctions.map((fn) => ({
										value: fn.code,
										label: `[${fn.code}] ${fn.name}${fn.requiredParams?.length ? `（参数：${fn.requiredParams.join(", ")}）` : ""}`,
									}))}
								/>
							</Form.Item>
							{selectedCleansingRequiredParams.map((param) => (
								<Form.Item
									key={param}
									name={["cleansingParams", param]}
									label={`清洗参数：${param}`}
								>
									<Input
										placeholder={
											param === "aliases"
												? "多个枚举别名以英文逗号分隔，例如：Y,yes,1"
												: `请输入 ${param} 的取值`
										}
									/>
								</Form.Item>
							))}
						</Space>
					</Card>
					<Space size={24} wrap>
						<Form.Item name="enabled" label="启用规则" valuePropName="checked">
							<Switch />
						</Form.Item>
						<Form.Item name="publishNow" label="保存后发布">
							<Radio.Group
								options={[
									{ label: "发布", value: true },
									{ label: "仅草稿", value: false },
								]}
							/>
						</Form.Item>
						<Form.Item name="alertEnabled" label="启用失败告警" valuePropName="checked">
							<Switch />
						</Form.Item>
						<Form.Item name="alertOwnerLogin" label="告警负责人登录名" style={{ width: 220 }}>
							<Input placeholder="可选，默认取规则负责人" />
						</Form.Item>
					</Space>
					<Space>
						<Button
							onClick={() =>
								navigate(workflowReturnTo || (ruleId ? qualityPath("rule-detail", { ruleId }) : qualityPath("rule-list")))
							}
						>
							取消
						</Button>
						<Button
							type="primary"
							loading={saving}
							disabled={
								!canManage ||
								Boolean(message) ||
								loading ||
								Boolean(loadError) ||
								(isEditing && !originalRule) ||
								!isTemplateSelectionCurrent(linkedTemplateId, selectedTemplate)
							}
							onClick={() => void save()}
						>
							保存规则
						</Button>
					</Space>
				</Form>
			</Card>
		</div>
	);
}
