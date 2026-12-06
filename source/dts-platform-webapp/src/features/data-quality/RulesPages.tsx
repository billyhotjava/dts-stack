import { Alert, Badge, Button, Card, Descriptions, Form, Input, Modal, Select, Space, Switch, Tag } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useNavigate, useParams, useSearchParams } from "react-router";
import { toast } from "sonner";
import {
	changeQualityRuleVersionStatus,
	deleteQualityRule,
	getRuleHistory,
	listQualityRules,
	listQualityRuleVersions,
	toggleQualityRule,
	triggerQualityDryRun,
	triggerQualityWorkflow,
} from "@/api/platformApi";
import { actionColumn, CompactTable } from "@/components/table";
import { formatTime } from "@/utils/textUtils";
import { ManagePermissionHint, QualityAlertStatus, QualityEmpty, QualityPageHeading, QualityStatus } from "./QualityShared";
import { qualityPath } from "./qualityRoutes";
import {
	type DataStandardOption,
	generateQualityRuleFromStandard,
	listDataStandardOptions,
	listQualityStandardDrift,
	type StandardDriftItem,
	syncQualityRuleStandards,
} from "./qualityStandardSyncApi";
import {
	displayName,
	isExecutableQualityRule,
	type QualityRule,
	type QualityRun,
	qualityRuleNameLabel,
	toList,
} from "./qualityTypes";
import { useDefaultLakeDatasets } from "./useDefaultLakeDatasets";
import { useQualityMaintainerAccess } from "./useQualityAccess";

type RuleVersion = {
	id?: string;
	ruleId?: string;
	version?: number;
	status?: string;
	definition?: string;
	notes?: string;
	createdBy?: string;
	createdDate?: string;
};

const qualityWorkflowRequestKey = (scope: string) =>
	`quality-workflow:${scope}:${Date.now()}:${Math.random().toString(36).slice(2, 10)}`;

export function RuleListPage() {
	const navigate = useNavigate();
	const [searchParams] = useSearchParams();
	const linkedDatasetId = searchParams.get("datasetId") || "";
	const linkedKeyword = searchParams.get("keyword") || "";
	const canManage = useQualityMaintainerAccess();
	const { datasets, message: datasetMessage } = useDefaultLakeDatasets();
	const [rules, setRules] = useState<QualityRule[]>([]);
	const [driftItems, setDriftItems] = useState<StandardDriftItem[]>([]);
	const [loading, setLoading] = useState(true);
	const [keyword, setKeyword] = useState(linkedKeyword);
	const [actingId, setActingId] = useState("");
	const [fromStdModalOpen, setFromStdModalOpen] = useState(false);
	const [standards, setStandards] = useState<DataStandardOption[]>([]);
	const [standardsLoading, setStandardsLoading] = useState(false);
	const [generatingFromStd, setGeneratingFromStd] = useState(false);
	const [stdForm] = Form.useForm();
	const [driftModalOpen, setDriftModalOpen] = useState(false);
	const [syncingStandards, setSyncingStandards] = useState(false);

	const load = useCallback(async () => {
		setLoading(true);
		try {
			const [ruleResp, driftResp] = await Promise.all([
				listQualityRules(),
				canManage ? listQualityStandardDrift(true).catch(() => []) : Promise.resolve([]),
			]);
			setRules(toList<QualityRule>(ruleResp));
			setDriftItems(Array.isArray(driftResp) ? driftResp : []);
		} catch (error) {
			toast.error(error instanceof Error ? error.message : "质量规则加载失败");
		} finally {
			setLoading(false);
		}
	}, [canManage]);

	useEffect(() => {
		void load();
	}, [load]);

	useEffect(() => setKeyword(linkedKeyword), [linkedKeyword]);

	const driftByRuleId = useMemo(
		() => new Map(driftItems.map((item) => [String(item.ruleId), item])),
		[driftItems],
	);
	const driftedCount = useMemo(() => driftItems.filter((item) => item.drifted).length, [driftItems]);

	const openFromStandardModal = async () => {
		stdForm.resetFields();
		stdForm.setFieldsValue({
			datasetId: linkedDatasetId || undefined,
			autoSyncStandard: true,
			alertEnabled: true,
			alertOwnerLogin: "",
		});
		setFromStdModalOpen(true);
		setStandardsLoading(true);
		try {
			const list = await listDataStandardOptions();
			setStandards(list);
		} catch (error) {
			toast.error(error instanceof Error ? error.message : "数据标准列表加载失败");
			setStandards([]);
		} finally {
			setStandardsLoading(false);
		}
	};

	const submitFromStandard = async () => {
		try {
			const values = await stdForm.validateFields();
			setGeneratingFromStd(true);
			const created = await generateQualityRuleFromStandard({
				standardId: String(values.standardId),
				datasetId: String(values.datasetId),
				columnName: String(values.columnName || "").trim(),
				autoSyncStandard: values.autoSyncStandard !== false,
				alertEnabled: values.alertEnabled !== false,
				alertOwnerLogin: values.alertOwnerLogin ? String(values.alertOwnerLogin).trim() : undefined,
			});
			toast.success(`已由数据标准生成质量规则：${created?.name || created?.code || "成功"}`);
			setFromStdModalOpen(false);
			await load();
		} catch (error: any) {
			if (error?.errorFields) return;
			toast.error(error instanceof Error ? error.message : "从数据标准生成规则失败");
		} finally {
			setGeneratingFromStd(false);
		}
	};

	const handleSyncStandards = async (params?: { ruleId?: string; force?: boolean }) => {
		setSyncingStandards(true);
		try {
			const summary = await syncQualityRuleStandards(params);
			toast.success(
				`标准同步完成：检查 ${summary?.checked ?? 0} 条，漂移 ${summary?.drifted ?? 0} 条，已更新 ${summary?.updated ?? 0} 条`,
			);
			await load();
		} catch (error) {
			toast.error(error instanceof Error ? error.message : "同步标准变更失败");
		} finally {
			setSyncingStandards(false);
		}
	};

	const datasetNames = useMemo(() => new Map(datasets.map((item) => [item.id, item.name])), [datasets]);
	const filtered = useMemo(() => {
		const query = keyword.trim().toLowerCase();
		return rules.filter((rule) => {
			if (linkedDatasetId && String(rule.datasetId || "") !== linkedDatasetId) return false;
			if (!query) return true;
			return [rule.name, rule.code, rule.type, rule.datasetId].some((value) =>
				String(value || "")
					.toLowerCase()
					.includes(query),
			);
		});
	}, [keyword, linkedDatasetId, rules]);

	const runAction = async (rule: QualityRule, action: "toggle" | "run" | "dry-run" | "delete") => {
		if (!rule.id) return;
		if (["run", "dry-run"].includes(action) && !isExecutableQualityRule(rule)) {
			toast.error("仅启用、当前版本已发布且存在数据集绑定的规则可以执行");
			return;
		}
		setActingId(rule.id);
		try {
			if (action === "toggle") await toggleQualityRule(rule.id, !rule.enabled);
			let workflowId = "";
			if (action === "run") {
				const binding = (rule.bindings || []).find((item) => item.datasetId === rule.datasetId) || rule.bindings?.[0];
				const workflow = (await triggerQualityWorkflow(
					{ ruleId: rule.id, datasetId: binding?.datasetId || rule.datasetId, bindingId: binding?.id },
					qualityWorkflowRequestKey(`rule:${rule.id}:manual`),
				)) as { id?: string; status?: string; message?: string };
				workflowId = String(workflow.id || "");
				if (["FAILED", "BLOCKED", "CANCELLED"].includes(String(workflow.status || "").toUpperCase())) {
					throw new Error(workflow.message || "质量验证未能启动");
				}
			}
			if (action === "dry-run") await triggerQualityDryRun({ ruleId: rule.id, datasetId: rule.datasetId });
			if (action === "delete") await deleteQualityRule(rule.id);
			toast.success(action === "run" ? "质量验证已启动" : action === "dry-run" ? "试跑完成" : "操作成功");
			if (["toggle", "delete"].includes(action)) await load();
			if (action === "run") {
				navigate(`${qualityPath("run-records")}${workflowId ? `?workflowId=${encodeURIComponent(workflowId)}` : ""}`);
			}
		} catch (error) {
			toast.error(error instanceof Error ? error.message : "操作失败");
		} finally {
			setActingId("");
		}
	};

	const columns: ColumnsType<QualityRule> = [
		{
			title: "规则名称",
			dataIndex: "name",
			minWidth: 180,
			render: (value, row) => (
				<Button type="link" onClick={() => navigate(qualityPath("rule-detail", { ruleId: row.id }))}>
					{qualityRuleNameLabel(value)}
				</Button>
			),
		},
		{ title: "类型", dataIndex: "type", width: 120, render: (value) => <Tag>{displayName(value)}</Tag> },
		{
			title: "严重性",
			dataIndex: "severity",
			width: 100,
			render: (value) => (
				<Tag color={value === "CRITICAL" ? "red" : value === "HIGH" ? "orange" : "blue"}>{displayName(value)}</Tag>
			),
		},
		{
			title: "数据资产",
			dataIndex: "datasetId",
			minWidth: 160,
			ellipsis: true,
			render: (value) => datasetNames.get(String(value)) || displayName(value),
		},
		{
			title: "版本 / 标准",
			width: 190,
			render: (_, row) => {
				const drift = driftByRuleId.get(String(row.id));
				const stdVer = row.sourceStandardVersion || drift?.syncedVersion;
				return (
					<Space size={4} wrap>
						<Tag color="blue">v{row.latestVersion?.version || "-"}</Tag>
						<QualityStatus status={row.latestVersion?.status} />
						{row.sourceStandardId || stdVer ? (
							drift?.drifted ? (
								<Tag color="orange">
									{stdVer && drift.latestStandardVersion && stdVer === drift.latestStandardVersion
										? `标准 ${stdVer} (内容变更)`
										: `标准 ${stdVer || "-"} → ${drift.latestStandardVersion || "新版"}`}
								</Tag>
							) : (
								<Tag color="cyan">标准 {stdVer || "已关联"}</Tag>
							)
						) : null}
					</Space>
				);
			},
		},
		{
			title: "告警",
			key: "alert",
			width: 140,
			render: (_, row) =>
				row.alertEnabled !== false ? (
					<Tag color="gold">{row.alertOwnerLogin ? `告警 · ${row.alertOwnerLogin}` : "已开启"}</Tag>
				) : (
					<Tag>关闭</Tag>
				),
		},
		{
			title: "启用",
			dataIndex: "enabled",
			width: 90,
			render: (value, row) => (
				<Switch
					size="small"
					checked={Boolean(value)}
					disabled={!canManage}
					loading={actingId === row.id}
					onChange={() => void runAction(row, "toggle")}
				/>
			),
		},
		actionColumn<QualityRule>(
			(row) => [
				{
					key: "dry-run",
					label: "试跑",
					disabled: !canManage || !isExecutableQualityRule(row),
					loading: actingId === row.id,
					tooltip: "仅启用、当前版本已发布且存在数据集绑定的规则可以试跑",
					onClick: () => void runAction(row, "dry-run"),
				},
				{
					key: "run",
					label: "执行",
					disabled: !canManage || !isExecutableQualityRule(row),
					tooltip: "仅启用、当前版本已发布且存在数据集绑定的规则可以执行",
					onClick: () => void runAction(row, "run"),
				},
				{
					key: "edit",
					label: "编辑",
					disabled: !canManage,
					onClick: () => navigate(`${qualityPath("rule-detail", { ruleId: row.id })}/edit`),
				},
				{
					key: "delete",
					label: "删除",
					danger: true,
					disabled: !canManage,
					confirm: "确认删除该规则？",
					onClick: () => void runAction(row, "delete"),
				},
			],
			{ width: 280 },
		),
	];

	return (
		<div className="dq-page">
			<QualityPageHeading
				title="质量规则"
				actions={[
					<ManagePermissionHint key="permission" canManage={canManage} />,
					<Button key="reload" onClick={() => void load()}>
						刷新
					</Button>,
					<Badge key="sync-standards" count={driftedCount} size="small" overflowCount={99}>
						<Button disabled={!canManage} onClick={() => setDriftModalOpen(true)}>
							同步标准变更
						</Button>
					</Badge>,
					<Button
						key="from-standard"
						disabled={!canManage || Boolean(datasetMessage)}
						onClick={() => void openFromStandardModal()}
					>
						从数据标准生成规则
					</Button>,
					<Button
						key="new"
						type="primary"
						disabled={!canManage || Boolean(datasetMessage)}
						onClick={() => navigate(qualityPath("rule-editor"))}
					>
						新建规则
					</Button>,
				]}
			/>
			<Card size="small">
				<Input.Search
					allowClear
					placeholder="搜索规则名称、编码、类型或数据资产"
					value={keyword}
					onChange={(event) => setKeyword(event.target.value)}
					style={{ maxWidth: 420 }}
				/>
			</Card>
			<CompactTable
				rowKey="id"
				columns={columns}
				dataSource={filtered}
				loading={loading}
				pagination={{ pageSize: 10 }}
			/>
			<Modal
				open={fromStdModalOpen}
				title="从数据标准生成质量规则"
				okText="生成规则"
				cancelText="取消"
				confirmLoading={generatingFromStd}
				onOk={() => void submitFromStandard()}
				onCancel={() => {
					if (!generatingFromStd) setFromStdModalOpen(false);
				}}
				width={560}
				destroyOnClose
			>
				<Form form={stdForm} layout="vertical">
					<Form.Item
						name="standardId"
						label="数据标准"
						rules={[{ required: true, message: "请选择数据标准" }]}
					>
						<Select
							showSearch
							optionFilterProp="label"
							loading={standardsLoading}
							placeholder="选择数据标准"
							options={standards.map((std) => ({
								value: std.id,
								label: `[${std.code}] ${std.name}${std.currentVersion ? ` (${std.currentVersion})` : ""}`,
							}))}
						/>
					</Form.Item>
					<Form.Item
						name="datasetId"
						label="目标数据资产"
						rules={[{ required: true, message: "请选择目标数据资产" }]}
					>
						<Select
							showSearch
							optionFilterProp="label"
							placeholder="选择数据资产"
							options={datasets.map((item) => ({
								value: item.id,
								label: `${item.name}${item.schemaName ? ` · ${item.schemaName}` : ""}`,
							}))}
						/>
					</Form.Item>
					<Form.Item
						name="columnName"
						label="检测字段列名"
						rules={[
							{ required: true, message: "请输入字段列名" },
							{
								pattern: /^[A-Za-z_][A-Za-z0-9_]*$/,
								message: "列名需以字母或下划线开头，仅包含字母、数字和下划线",
							},
						]}
					>
						<Input placeholder="例如：customer_code" />
					</Form.Item>
					<Space size={24} wrap>
						<Form.Item name="autoSyncStandard" label="自动同步标准变更" valuePropName="checked">
							<Switch />
						</Form.Item>
						<Form.Item name="alertEnabled" label="启用失败告警" valuePropName="checked">
							<Switch />
						</Form.Item>
					</Space>
					<Form.Item name="alertOwnerLogin" label="告警负责人登录名（可选）">
						<Input placeholder="留空默认取规则负责人" />
					</Form.Item>
				</Form>
			</Modal>
			<Modal
				open={driftModalOpen}
				title="数据标准联动漂移检查与同步"
				onCancel={() => {
					if (!syncingStandards) setDriftModalOpen(false);
				}}
				width={860}
				footer={
					<Space wrap>
						<Button onClick={() => setDriftModalOpen(false)}>关闭</Button>
						<Button
							loading={syncingStandards}
							disabled={driftItems.length === 0}
							onClick={() => void handleSyncStandards({ force: true })}
						>
							强制同步全部关联规则
						</Button>
						<Button
							type="primary"
							loading={syncingStandards}
							disabled={driftedCount === 0}
							onClick={() => void handleSyncStandards({ force: false })}
						>
							同步漂移规则（{driftedCount}）
						</Button>
					</Space>
				}
			>
				<Space direction="vertical" size={12} style={{ width: "100%" }}>
					<Alert
						type={driftedCount > 0 ? "warning" : "info"}
						showIcon
						message={
							driftedCount > 0
								? `检测到 ${driftedCount} 条规则与数据标准最新版本存在版本漂移，可一键同步更新规则 SQL。`
								: `当前共关联 ${driftItems.length} 条标准派生规则，均已与最新数据标准版本保持同步。`
						}
					/>
					<CompactTable<StandardDriftItem>
						rowKey="ruleId"
						size="small"
						dataSource={driftItems}
						pagination={{ pageSize: 8 }}
						columns={[
							{ title: "规则名称", dataIndex: "ruleName", ellipsis: true },
							{
								title: "关联标准",
								key: "standard",
								width: 180,
								render: (_, row) =>
									row.sourceStandardCode
										? `[${row.sourceStandardCode}] ${row.sourceStandardName || ""}`
										: row.sourceStandardName || "-",
							},
							{ title: "已同步版本", dataIndex: "syncedVersion", width: 100, render: (v) => <Tag>{v || "-"}</Tag> },
							{
								title: "最新标准版本",
								dataIndex: "latestStandardVersion",
								width: 110,
								render: (v) => <Tag color="blue">{v || "-"}</Tag>,
							},
							{
								title: "漂移状态",
								dataIndex: "drifted",
								width: 130,
								render: (drifted?: boolean, row?: StandardDriftItem) => {
									if (!drifted) return <Tag color="green">已同步</Tag>;
									if (row?.driftReason === "CODE_SET_INVALID") return <Tag color="red">码表失效</Tag>;
									if (row?.definitionDrifted && row?.syncedVersion === row?.latestStandardVersion) {
										return <Tag color="orange">内容/码值变更</Tag>;
									}
									if (row?.legacyLimitDrifted) return <Tag color="orange">SQL 待刷新</Tag>;
									return <Tag color="orange">版本漂移</Tag>;
								},
							},
							{
								title: "自动同步",
								dataIndex: "autoSyncStandard",
								width: 90,
								render: (v?: boolean) => <Tag color={v ? "cyan" : "default"}>{v ? "开启" : "关闭"}</Tag>,
							},
							{
								title: "操作",
								key: "sync",
								width: 90,
								render: (_, row) => (
									<Button
										size="small"
										type={row.drifted ? "primary" : "default"}
										loading={syncingStandards}
										onClick={() => void handleSyncStandards({ ruleId: row.ruleId, force: true })}
									>
										同步
									</Button>
								),
							},
						]}
					/>
				</Space>
			</Modal>
		</div>
	);
}

export function RuleDetailPage() {
	const { ruleId = "" } = useParams();
	const navigate = useNavigate();
	const canManage = useQualityMaintainerAccess();
	const { datasets } = useDefaultLakeDatasets();
	const [rule, setRule] = useState<QualityRule>();
	const [versions, setVersions] = useState<RuleVersion[]>([]);
	const [history, setHistory] = useState<QualityRun[]>([]);
	const [loading, setLoading] = useState(true);
	const [loadError, setLoadError] = useState("");
	const loadSequence = useRef(0);
	const activeRuleId = useRef(ruleId);
	activeRuleId.current = ruleId;

	const load = useCallback(async () => {
		const requestedRuleId = ruleId;
		const sequence = ++loadSequence.current;
		setLoading(true);
		setLoadError("");
		setRule(undefined);
		setVersions([]);
		setHistory([]);
		try {
			const [ruleResponse, versionResponse, historyResponse] = await Promise.all([
				listQualityRules(),
				listQualityRuleVersions(requestedRuleId),
				getRuleHistory(requestedRuleId, 20),
			]);
			if (sequence !== loadSequence.current || activeRuleId.current !== requestedRuleId) return;
			const loadedRule = toList<QualityRule>(ruleResponse).find((item) => String(item.id) === requestedRuleId);
			if (!loadedRule) throw new Error("未找到该质量规则，可能已被删除");
			setRule(loadedRule);
			setVersions(toList<RuleVersion>(versionResponse));
			setHistory(toList<QualityRun>(historyResponse));
		} catch (error) {
			if (sequence !== loadSequence.current || activeRuleId.current !== requestedRuleId) return;
			const message = error instanceof Error ? error.message : "规则详情加载失败";
			setLoadError(message);
			toast.error(message);
		} finally {
			if (sequence === loadSequence.current && activeRuleId.current === requestedRuleId) setLoading(false);
		}
	}, [ruleId]);

	useEffect(() => {
		void load();
	}, [load]);

	const version = Number(rule?.latestVersion?.version);
	const loadedVersion = versions.find(
		(item) =>
			Number(item.version) === version &&
			(!item.ruleId || String(item.ruleId) === ruleId) &&
			(!item.id || !rule?.latestVersion?.id || String(item.id) === String(rule.latestVersion.id)),
	);
	const currentRuleMatches = Boolean(!loading && !loadError && rule && String(rule.id) === ruleId);
	const currentVersionMatches =
		currentRuleMatches && Number.isSafeInteger(version) && version > 0 && loadedVersion?.version === version;
	const currentVersionStatus = String(loadedVersion?.status || rule?.latestVersion?.status || "").toUpperCase();

	const changeStatus = async (status: "PUBLISHED" | "ARCHIVED") => {
		const transitionAllowed =
			(status === "PUBLISHED" && currentVersionStatus === "DRAFT") ||
			(status === "ARCHIVED" && ["DRAFT", "PUBLISHED"].includes(currentVersionStatus));
		if (!canManage || !rule || String(rule.id) !== ruleId || !currentVersionMatches || !transitionAllowed) {
			toast.error("规则或版本状态尚未安全加载，请刷新后重试");
			return;
		}
		const operationRuleId = String(rule.id);
		try {
			await changeQualityRuleVersionStatus(operationRuleId, version, { status });
			toast.success(status === "PUBLISHED" ? "版本已发布" : "版本已归档");
			if (activeRuleId.current === operationRuleId) await load();
		} catch (error) {
			toast.error(error instanceof Error ? error.message : "版本状态变更失败");
		}
	};

	if (!loading && loadError) return <QualityEmpty description={`规则详情加载失败：${loadError}`} />;
	if (!loading && !rule) return <QualityEmpty description="未找到该质量规则，可能已被删除。" />;
	const datasetName = datasets.find((item) => item.id === rule?.datasetId)?.name || rule?.datasetId;

	return (
		<div className="dq-page">
			<QualityPageHeading
				title={qualityRuleNameLabel(rule?.name, "规则详情")}
				actions={[
					<Button key="back" onClick={() => navigate(qualityPath("rule-list"))}>
						返回列表
					</Button>,
					<Button
						key="edit"
						type="primary"
						disabled={!canManage || !currentRuleMatches}
						onClick={() => navigate(`${qualityPath("rule-detail", { ruleId })}/edit`)}
					>
						编辑规则
					</Button>,
					<Button
						key="publish"
						disabled={!canManage || !currentVersionMatches || currentVersionStatus !== "DRAFT"}
						onClick={() => void changeStatus("PUBLISHED")}
					>
						发布当前版本
					</Button>,
					<Button
						key="archive"
						disabled={!canManage || !currentVersionMatches || !["DRAFT", "PUBLISHED"].includes(currentVersionStatus)}
						onClick={() => void changeStatus("ARCHIVED")}
					>
						归档
					</Button>,
				]}
			/>
			<Card loading={loading} title="基本信息">
				<Descriptions column={{ xs: 1, md: 2, xl: 3 }} size="small">
					<Descriptions.Item label="规则编码">{displayName(rule?.code)}</Descriptions.Item>
					<Descriptions.Item label="类型">{displayName(rule?.type)}</Descriptions.Item>
					<Descriptions.Item label="严重性">{displayName(rule?.severity)}</Descriptions.Item>
					<Descriptions.Item label="数据资产">{displayName(datasetName)}</Descriptions.Item>
					<Descriptions.Item label="执行方式">使用检测资产的数据源</Descriptions.Item>
					<Descriptions.Item label="规则分类">{displayName(rule?.category)}</Descriptions.Item>
					<Descriptions.Item label="当前版本">
						<Space>
							<Tag color="blue">v{rule?.latestVersion?.version || "-"}</Tag>
							<QualityStatus status={rule?.latestVersion?.status} />
						</Space>
					</Descriptions.Item>
					{rule?.sourceStandardId || rule?.sourceStandardVersion ? (
						<Descriptions.Item label="关联数据标准">
							<Space size={4}>
								<Tag color="cyan">{rule?.sourceStandardVersion || "已关联"}</Tag>
								<Tag>{rule?.autoSyncStandard ? "自动同步" : "手动同步"}</Tag>
							</Space>
						</Descriptions.Item>
					) : null}
					<Descriptions.Item label="失败告警">
						<Space size={4}>
							<Tag color={rule?.alertEnabled !== false ? "gold" : "default"}>
								{rule?.alertEnabled !== false ? "已开启" : "已关闭"}
							</Tag>
							{rule?.alertOwnerLogin ? <span>负责人：{rule.alertOwnerLogin}</span> : null}
						</Space>
					</Descriptions.Item>
				</Descriptions>
			</Card>
			<Card title="规则定义">
				<pre className="dq-code-block">
					{displayName(
						rule?.latestVersion?.definition || (rule?.definition ? JSON.stringify(rule.definition, null, 2) : ""),
					)}
				</pre>
			</Card>
			<Card title="版本历史">
				<CompactTable
					rowKey={(row) => String(row.id || row.version)}
					dataSource={versions}
					pagination={false}
					columns={[
						{ title: "版本", dataIndex: "version", width: 100, render: (value) => <Tag color="blue">v{value}</Tag> },
						{ title: "状态", dataIndex: "status", width: 130, render: (value) => <QualityStatus status={value} /> },
						{ title: "说明", dataIndex: "notes", ellipsis: true },
						{ title: "创建人", dataIndex: "createdBy", width: 130 },
						{ title: "创建时间", dataIndex: "createdDate", width: 180, render: formatTime },
					]}
				/>
			</Card>
			<Card title="最近执行">
				<CompactTable
					rowKey="runId"
					dataSource={history}
					pagination={false}
					columns={[
						{ title: "运行 ID", dataIndex: "runId", ellipsis: true },
						{ title: "时间", dataIndex: "time", width: 180, render: formatTime },
						{ title: "状态", dataIndex: "status", width: 110, render: (value) => <QualityStatus status={value} /> },
						{
							title: "通过率",
							dataIndex: "passRate",
							width: 100,
							render: (value, row) =>
								["QUEUED", "RUNNING"].includes(String(row.status || "").toUpperCase()) || value == null
									? "暂无统计"
									: `${value}%`,
						},
						{ title: "失败行数", dataIndex: "failingRows", width: 120 },
						{
							title: "告警状态",
							key: "alertStatus",
							width: 180,
							render: (_, row) => (
								<QualityAlertStatus
									alertStatus={row.alertStatus}
									alertOwnerLogin={row.alertOwnerLogin}
									alertRecoveredAt={row.alertRecoveredAt}
								/>
							),
						},
					]}
				/>
			</Card>
		</div>
	);
}
