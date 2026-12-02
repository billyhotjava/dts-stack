import { Alert, Button, Card, Divider, Form, Input, Modal, Popconfirm, Select, Space, Switch, Tag } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useRef, useState } from "react";
import { toast } from "sonner";
import { createMaskingRule, getDatasetFields, listMaskingRules } from "@/api/platformApi";
import {
	confirmSensitiveFinding,
	createSensitiveRule,
	deleteSensitiveRule,
	getSensitiveMonitor,
	ignoreSensitiveFinding,
	listSensitiveFindings,
	listSensitiveRules,
	scanDatasetSensitive,
	type SecuritySensitiveFinding,
	type SecuritySensitiveRule,
	type SensitiveMonitorSummary,
	updateSensitiveRule,
} from "@/api/securityExtendedApi";
import { CompactTable } from "@/components/table";
import {
	detectSensitiveFields,
	type ExistingMaskingRule,
	type SensitiveFieldSuggestion,
} from "./sensitiveFieldDetection";

const STRATEGY_OPTIONS = [
	{ label: "部分隐藏 (PARTIAL)", value: "PARTIAL" },
	{ label: "手机号脱敏 (PHONE_MASK)", value: "PHONE_MASK" },
	{ label: "身份证脱敏 (ID_CARD_MASK)", value: "ID_CARD_MASK" },
	{ label: "邮箱脱敏 (EMAIL_MASK)", value: "EMAIL_MASK" },
	{ label: "哈希摘要 (HASH)", value: "HASH" },
	{ label: "固定替换 (REDACT)", value: "REDACT" },
	{ label: "置空 (NULLIFY)", value: "NULLIFY" },
];

const DATA_LEVEL_OPTIONS = [
	{ label: "公开 (PUBLIC)", value: "PUBLIC" },
	{ label: "内部 (INTERNAL)", value: "INTERNAL" },
	{ label: "秘密 (SECRET)", value: "SECRET" },
	{ label: "机密 (CONFIDENTIAL)", value: "CONFIDENTIAL" },
];

const SAMPLE_SIZE_OPTIONS = [
	{ label: "抽样 50 行", value: 50 },
	{ label: "抽样 100 行", value: 100 },
	{ label: "抽样 200 行", value: 200 },
];

const FINDING_STATUS_OPTIONS = [
	{ label: "全部状态", value: "ALL" },
	{ label: "待确认", value: "DETECTED" },
	{ label: "已确认", value: "CONFIRMED" },
	{ label: "已忽略", value: "IGNORED" },
];

const FINDING_STATUS_META: Record<string, { label: string; color: string }> = {
	DETECTED: { label: "待确认", color: "gold" },
	CONFIRMED: { label: "已确认", color: "green" },
	IGNORED: { label: "已忽略", color: "default" },
};

export function SensitiveFieldDetectionPanel({
	datasets,
	onComplete,
}: {
	datasets: { id: string; name: string }[];
	onComplete: () => Promise<void>;
}) {
	const [datasetId, setDatasetId] = useState<string>();
	const [suggestions, setSuggestions] = useState<SensitiveFieldSuggestion[]>([]);
	const [selected, setSelected] = useState<string[]>([]);
	const [busy, setBusy] = useState(false);
	const running = useRef(false);
	const [notice, setNotice] = useState("");
	const [scanWarning, setScanWarning] = useState("");
	const [error, setError] = useState("");

	// Backend sensitive identification state (S6/T01)
	const [sampleSize, setSampleSize] = useState<number>(50);
	const [backendScanning, setBackendScanning] = useState(false);
	const [monitor, setMonitor] = useState<SensitiveMonitorSummary | null>(null);
	const [findings, setFindings] = useState<SecuritySensitiveFinding[]>([]);
	const [findingsLoading, setFindingsLoading] = useState(false);
	const [findingStatusFilter, setFindingStatusFilter] = useState<string>("ALL");
	const [strategyOverrides, setStrategyOverrides] = useState<Record<string, string>>({});
	const [actingFindingId, setActingFindingId] = useState<string | null>(null);

	// Custom regex rules CRUD modal state
	const [rulesModalOpen, setRulesModalOpen] = useState(false);
	const [rules, setRules] = useState<SecuritySensitiveRule[]>([]);
	const [rulesLoading, setRulesLoading] = useState(false);
	const [ruleFormOpen, setRuleFormOpen] = useState(false);
	const [editingRule, setEditingRule] = useState<SecuritySensitiveRule | null>(null);
	const [ruleSaving, setRuleSaving] = useState(false);
	const [ruleForm] = Form.useForm<SecuritySensitiveRule>();

	const loadMonitorAndFindings = useCallback(
		async (targetDatasetId?: string, statusFilter = findingStatusFilter) => {
			setFindingsLoading(true);
			try {
				const [mon, list] = await Promise.all([
					getSensitiveMonitor(true).catch(() => null),
					listSensitiveFindings(
						{
							datasetId: targetDatasetId || undefined,
							status: statusFilter === "ALL" ? undefined : statusFilter,
						},
						true,
					).catch(() => []),
				]);
				setMonitor(mon && typeof mon === "object" ? mon : null);
				setFindings(Array.isArray(list) ? list : []);
			} finally {
				setFindingsLoading(false);
			}
		},
		[findingStatusFilter],
	);

	useEffect(() => {
		void loadMonitorAndFindings(datasetId, findingStatusFilter);
	}, [datasetId, findingStatusFilter, loadMonitorAndFindings]);

	const loadRules = useCallback(async () => {
		setRulesLoading(true);
		try {
			const list = await listSensitiveRules(true);
			setRules(Array.isArray(list) ? list : []);
		} catch {
			setRules([]);
		} finally {
			setRulesLoading(false);
		}
	}, []);

	const openRulesModal = () => {
		setRulesModalOpen(true);
		setRuleFormOpen(false);
		setEditingRule(null);
		void loadRules();
	};

	const openRuleEditor = (rule?: SecuritySensitiveRule) => {
		setEditingRule(rule || null);
		if (rule) {
			ruleForm.setFieldsValue({
				code: rule.code,
				name: rule.name,
				category: rule.category,
				columnNamePattern: rule.columnNamePattern || "",
				valueRegex: rule.valueRegex || "",
				dataLevel: rule.dataLevel || "INTERNAL",
				defaultMaskingStrategy: rule.defaultMaskingStrategy || "PARTIAL",
				enabled: rule.enabled !== false,
				description: rule.description || "",
			});
		} else {
			ruleForm.resetFields();
			ruleForm.setFieldsValue({
				category: "PII",
				dataLevel: "INTERNAL",
				defaultMaskingStrategy: "PARTIAL",
				enabled: true,
			});
		}
		setRuleFormOpen(true);
	};

	const saveSensitiveRule = async () => {
		try {
			const values = await ruleForm.validateFields();
			setRuleSaving(true);
			if (editingRule?.id) {
				await updateSensitiveRule(editingRule.id, values);
				toast.success("敏感识别规则已更新");
			} else {
				await createSensitiveRule(values);
				toast.success("敏感识别规则已创建");
			}
			setRuleFormOpen(false);
			setEditingRule(null);
			await Promise.all([loadRules(), loadMonitorAndFindings(datasetId, findingStatusFilter)]);
		} catch (err: any) {
			if (err?.errorFields) return;
			toast.error(err?.message || "保存识别规则失败");
		} finally {
			setRuleSaving(false);
		}
	};

	const removeSensitiveRule = async (id?: string) => {
		if (!id) return;
		try {
			await deleteSensitiveRule(id);
			toast.success("已删除敏感识别规则");
			await Promise.all([loadRules(), loadMonitorAndFindings(datasetId, findingStatusFilter)]);
		} catch (err: any) {
			toast.error(err?.message || "删除识别规则失败");
		}
	};

	// Client-side preview scan (preserved compatible fallback)
	const scan = async () => {
		if (!datasetId || running.current) return;
		running.current = true;
		setBusy(true);
		setError("");
		setNotice("");
		setScanWarning("");
		setSuggestions([]);
		setSelected([]);
		try {
			const [fields, existing] = await Promise.all([getDatasetFields(datasetId), listMaskingRules()]);
			const next = detectSensitiveFields(fields, existing, datasetId);
			setSuggestions(next);
			setNotice(`已检查 ${fields.length} 个字段，发现 ${next.length} 个尚未配置脱敏规则的候选字段。请核对后勾选保存。`);
		} catch {
			setError("识别失败，请确认数据集字段已同步且当前账号具有访问权限后重试。");
		} finally {
			running.current = false;
			setBusy(false);
		}
	};

	// Backend real dataset sensitive scan (S6/T01)
	const runBackendScan = async () => {
		if (!datasetId || backendScanning) return;
		setBackendScanning(true);
		setError("");
		setNotice("");
		setScanWarning("");
		try {
			const result = await scanDatasetSensitive({ datasetId, sampleSize });
			const sampleStatus = String(result?.sampleStatus || "")
				.trim()
				.toUpperCase();
			const sampleMessage = result?.sampleMessage ? String(result.sampleMessage).trim() : "";
			const sampleDegraded =
				sampleStatus === "FAILED" ||
				sampleStatus === "UNAVAILABLE" ||
				(Boolean(sampleStatus) && sampleStatus !== "SAMPLED") ||
				Boolean(sampleMessage);
			if (sampleDegraded) {
				const statusLabel =
					sampleStatus === "FAILED"
						? "数据抽样失败"
						: sampleStatus === "UNAVAILABLE"
							? "数据抽样不可用"
							: sampleStatus === "SKIPPED"
								? "已跳过数据抽样"
								: `数据抽样未完成 (${sampleStatus || "UNKNOWN"})`;
				const detailSuffix = sampleMessage ? `：${sampleMessage}` : "，请检查数据源连通性与表配置后重试。";
				setScanWarning(
					`${statusLabel}（仅完成列名元数据扫描：扫描 ${result?.columnsScanned ?? 0} 列、抽样 ${result?.sampleRows ?? 0} 行、发现 ${result?.findingsCount ?? 0} 条敏感字段）${detailSuffix}`,
				);
			} else {
				setNotice(
					`后端深度扫描完成：扫描 ${result?.columnsScanned ?? 0} 列、抽样 ${result?.sampleRows ?? 0} 行、发现 ${result?.findingsCount ?? 0} 条敏感字段，结果已持久化至下方列表。`,
				);
			}
			await loadMonitorAndFindings(datasetId, findingStatusFilter);
		} catch (err: any) {
			setError(err?.message || "后端深度扫描失败，可尝试使用“识别敏感字段”进行本地快速预览。");
		} finally {
			setBackendScanning(false);
		}
	};

	const handleConfirmFinding = async (finding: SecuritySensitiveFinding) => {
		setActingFindingId(finding.id);
		try {
			const strategy = strategyOverrides[finding.id] || finding.recommendedStrategy || "PARTIAL";
			await confirmSensitiveFinding(finding.id, { applyMasking: true, strategy });
			toast.success(`已确认敏感字段 ${finding.columnName} 并生成脱敏规则 (${strategy})`);
			await Promise.all([loadMonitorAndFindings(datasetId, findingStatusFilter), onComplete()]);
		} catch (err: any) {
			toast.error(err?.message || "确认敏感字段失败");
		} finally {
			setActingFindingId(null);
		}
	};

	const handleIgnoreFinding = async (finding: SecuritySensitiveFinding) => {
		setActingFindingId(finding.id);
		try {
			await ignoreSensitiveFinding(finding.id);
			toast.success(`已忽略字段 ${finding.columnName}`);
			await loadMonitorAndFindings(datasetId, findingStatusFilter);
		} catch (err: any) {
			toast.error(err?.message || "忽略敏感字段失败");
		} finally {
			setActingFindingId(null);
		}
	};

	const apply = async () => {
		if (!datasetId || !selected.length || selected.length > 100 || running.current) return;
		running.current = true;
		setBusy(true);
		setError("");
		try {
			const existing: ExistingMaskingRule[] = await listMaskingRules();
			const covered = new Set(
				existing
					.filter((rule) => !rule.dataset?.id || rule.dataset.id === datasetId)
					.map((rule) => rule.column?.trim().toLowerCase()),
			);
			const done = new Set<string>();
			let saved = 0;
			const failed: string[] = [];
			for (const suggestion of suggestions.filter((item) => selected.includes(item.column))) {
				if (covered.has(suggestion.column.trim().toLowerCase())) {
					done.add(suggestion.column);
					continue;
				}
				try {
					await createMaskingRule({
						dataset: { id: datasetId },
						column: suggestion.column,
						function: suggestion.function,
						args: "",
					});
					done.add(suggestion.column);
					saved += 1;
				} catch {
					failed.push(suggestion.column);
				}
			}
			setSuggestions((items) => items.filter((item) => !done.has(item.column)));
			setSelected((items) => items.filter((item) => !done.has(item)));
			setNotice(`已新增 ${saved} 条规则；已有规则自动跳过。`);
			if (failed.length) setError(`以下字段保存失败，可重试：${failed.join("、")}`);
			await onComplete();
		} catch {
			setError("规则读取或刷新失败，请刷新页面核对已有规则后重试。");
		} finally {
			running.current = false;
			setBusy(false);
		}
	};

	const findingColumns: ColumnsType<SecuritySensitiveFinding> = [
		{ title: "数据集", dataIndex: "datasetName", width: 150, ellipsis: true, render: (v) => v || "-" },
		{ title: "字段", dataIndex: "columnName", width: 140 },
		{
			title: "命中规则",
			key: "rule",
			width: 170,
			render: (_: unknown, row) => (
				<Space size={4} wrap>
					<span>{row.ruleName || row.ruleCode || "-"}</span>
					{row.category ? <Tag>{row.category}</Tag> : null}
				</Space>
			),
		},
		{
			title: "置信度 / 抽样命中",
			key: "confidence",
			width: 150,
			render: (_: unknown, row) => (
				<span>
					{row.confidence ?? 0}%
					{Number(row.sampleTotal || 0) > 0 ? ` (${row.sampleHits ?? 0}/${row.sampleTotal})` : ""}
				</span>
			),
		},
		{
			title: "建议脱敏策略",
			dataIndex: "recommendedStrategy",
			width: 190,
			render: (value: string | null | undefined, row) => {
				const isDetected = String(row.status || "").toUpperCase() === "DETECTED";
				const current = strategyOverrides[row.id] || value || "PARTIAL";
				if (!isDetected) return <Tag>{current}</Tag>;
				return (
					<Select
						size="small"
						style={{ width: 170 }}
						value={current}
						options={STRATEGY_OPTIONS}
						onChange={(next) => setStrategyOverrides((prev) => ({ ...prev, [row.id]: next }))}
					/>
				);
			},
		},
		{
			title: "状态",
			dataIndex: "status",
			width: 90,
			render: (value?: string) => {
				const key = String(value || "DETECTED").toUpperCase();
				const meta = FINDING_STATUS_META[key] || { label: value || "-", color: "default" };
				return <Tag color={meta.color}>{meta.label}</Tag>;
			},
		},
		{
			title: "操作",
			key: "actions",
			width: 200,
			render: (_: unknown, row) => {
				const isDetected = String(row.status || "").toUpperCase() === "DETECTED";
				if (!isDetected) {
					return <span className="text-xs text-slate-500">{row.confirmedBy ? `${row.confirmedBy} 处理` : "已处理"}</span>;
				}
				return (
					<Space size={6}>
						<Button
							size="small"
							type="primary"
							loading={actingFindingId === row.id}
							onClick={() => void handleConfirmFinding(row)}
						>
							确认并脱敏
						</Button>
						<Button
							size="small"
							loading={actingFindingId === row.id}
							onClick={() => void handleIgnoreFinding(row)}
						>
							忽略
						</Button>
					</Space>
				);
			},
		},
	];

	const ruleColumns: ColumnsType<SecuritySensitiveRule> = [
		{ title: "编码", dataIndex: "code", width: 130 },
		{ title: "规则名称", dataIndex: "name", width: 150 },
		{ title: "分类", dataIndex: "category", width: 100, render: (v) => <Tag>{v || "-"}</Tag> },
		{ title: "列名正则", dataIndex: "columnNamePattern", width: 180, ellipsis: true, render: (v) => v || "-" },
		{ title: "内容正则", dataIndex: "valueRegex", width: 180, ellipsis: true, render: (v) => v || "-" },
		{ title: "默认策略", dataIndex: "defaultMaskingStrategy", width: 120, render: (v) => <Tag color="blue">{v || "PARTIAL"}</Tag> },
		{
			title: "启用",
			dataIndex: "enabled",
			width: 75,
			render: (v) => <Tag color={v !== false ? "green" : "default"}>{v !== false ? "是" : "否"}</Tag>,
		},
		{
			title: "操作",
			key: "actions",
			width: 130,
			render: (_: unknown, row) => (
				<Space size={6}>
					<Button size="small" onClick={() => openRuleEditor(row)}>
						编辑
					</Button>
					<Popconfirm title="确认删除该敏感识别规则？" onConfirm={() => void removeSensitiveRule(row.id)}>
						<Button size="small" danger>
							删除
						</Button>
					</Popconfirm>
				</Space>
			),
		},
	];

	return (
		<Card
			size="small"
			title="敏感字段自动识别"
			className="mb-3"
			extra={
				<Space size={8}>
					<Button size="small" onClick={openRulesModal}>
						识别规则管理{monitor ? `（${monitor.enabledRules}/${monitor.totalRules}）` : ""}
					</Button>
				</Space>
			}
		>
			{monitor ? (
				<div className="mb-3 flex flex-wrap gap-3 rounded border border-slate-200 bg-slate-50 px-3 py-2 text-xs text-slate-700">
					<span>
						启用规则：<strong>{monitor.enabledRules}</strong> / {monitor.totalRules}
					</span>
					<span>
						已扫描数据集：<strong>{monitor.scannedDatasets}</strong>
					</span>
					<span>
						累计识别发现：<strong>{monitor.totalFindings}</strong>
					</span>
					<span>
						待确认：<strong>{monitor.byStatus?.DETECTED ?? 0}</strong>
					</span>
					<span>
						已确认：<strong>{monitor.byStatus?.CONFIRMED ?? 0}</strong>
					</span>
					<span>
						已忽略：<strong>{monitor.byStatus?.IGNORED ?? 0}</strong>
					</span>
				</div>
			) : null}

			<Space wrap className="mb-3">
				<Select
					aria-label="识别数据集"
					placeholder="选择数据集"
					style={{ minWidth: 240 }}
					value={datasetId}
					disabled={busy || backendScanning}
					options={datasets.map((item) => ({ value: item.id, label: item.name }))}
					onChange={(id) => {
						setDatasetId(id);
						setSuggestions([]);
						setSelected([]);
						setNotice("");
						setScanWarning("");
						setError("");
					}}
				/>
				<Select
					aria-label="扫描抽样行数"
					style={{ width: 120 }}
					value={sampleSize}
					disabled={busy || backendScanning}
					options={SAMPLE_SIZE_OPTIONS}
					onChange={setSampleSize}
				/>
				<Button
					type="primary"
					disabled={!datasetId || busy || backendScanning}
					loading={backendScanning}
					onClick={() => void runBackendScan()}
				>
					后端深度扫描
				</Button>
				<Button disabled={!datasetId || busy || backendScanning} loading={busy} onClick={() => void scan()}>
					识别敏感字段
				</Button>
				<Button
					type="primary"
					disabled={busy || !selected.length || selected.length > 100}
					onClick={() => void apply()}
				>
					保存选中规则（{selected.length}）
				</Button>
			</Space>
			{notice ? <Alert type="info" showIcon message={notice} className="mb-3" /> : null}
			{scanWarning ? <Alert type="warning" showIcon message={scanWarning} className="mb-3" /> : null}
			{error ? <Alert type="error" showIcon message={error} className="mb-3" /> : null}
			{selected.length > 100 ? <Alert type="warning" message="每次最多保存 100 条规则" /> : null}
			<CompactTable<SensitiveFieldSuggestion>
				rowKey="column"
				dataSource={suggestions}
				pagination={{ pageSize: 10 }}
				rowSelection={{
					selectedRowKeys: selected,
					onChange: (keys) => setSelected(keys.map(String)),
					getCheckboxProps: () => ({ disabled: busy }),
				}}
				columns={[
					{ title: "字段", dataIndex: "column" },
					{ title: "识别类别", dataIndex: "category" },
					{ title: "识别依据", dataIndex: "reason" },
					{
						title: "建议脱敏方式",
						dataIndex: "function",
						render: (value) => (value === "REDACT" ? "固定替换" : "部分隐藏"),
					},
				]}
			/>

			{findings.length > 0 || findingStatusFilter !== "ALL" ? (
				<>
					<Divider style={{ margin: "16px 0 12px" }} />
					<div className="mb-2 flex flex-wrap items-center justify-between gap-2">
						<span className="text-sm font-medium text-slate-700">
							后端持久化识别结果（{findings.length}）
						</span>
						<Space size={8}>
							<Select
								size="small"
								style={{ width: 110 }}
								value={findingStatusFilter}
								options={FINDING_STATUS_OPTIONS}
								onChange={setFindingStatusFilter}
							/>
							<Button
								size="small"
								loading={findingsLoading}
								onClick={() => void loadMonitorAndFindings(datasetId, findingStatusFilter)}
							>
								刷新结果
							</Button>
						</Space>
					</div>
					<CompactTable<SecuritySensitiveFinding>
						rowKey="id"
						size="small"
						loading={findingsLoading}
						dataSource={findings}
						columns={findingColumns}
						scroll={{ x: 1060 }}
						pagination={{ pageSize: 8 }}
					/>
				</>
			) : null}

			<Modal
				open={rulesModalOpen}
				title="敏感数据识别规则管理"
				onCancel={() => setRulesModalOpen(false)}
				footer={<Button onClick={() => setRulesModalOpen(false)}>关闭</Button>}
				width={980}
				destroyOnClose
			>
				<Space direction="vertical" size={12} className="w-full">
					<Space>
						<Button type="primary" size="small" onClick={() => openRuleEditor()}>
							新增识别规则
						</Button>
						<Button size="small" loading={rulesLoading} onClick={() => void loadRules()}>
							刷新
						</Button>
					</Space>

					{ruleFormOpen ? (
						<Card size="small" title={editingRule ? `编辑规则：${editingRule.code}` : "新增识别规则"}>
							<Form form={ruleForm} layout="vertical">
								<div className="grid gap-3 md:grid-cols-3">
									<Form.Item label="规则编码" name="code" rules={[{ required: true, message: "请输入规则编码" }]}>
										<Input disabled={Boolean(editingRule)} placeholder="例如：CUSTOM_MOBILE" />
									</Form.Item>
									<Form.Item label="规则名称" name="name" rules={[{ required: true, message: "请输入规则名称" }]}>
										<Input placeholder="例如：手机号识别" />
									</Form.Item>
									<Form.Item label="敏感分类" name="category" rules={[{ required: true, message: "请输入敏感分类" }]}>
										<Input placeholder="例如：PII / FINANCIAL" />
									</Form.Item>
								</div>
								<div className="grid gap-3 md:grid-cols-2">
									<Form.Item label="列名匹配正则 (columnNamePattern)" name="columnNamePattern">
										<Input placeholder="例如：(?i)(mobile|phone|tel)" />
									</Form.Item>
									<Form.Item label="样本值正则 (valueRegex)" name="valueRegex">
										<Input placeholder="例如：^1[3-9]\\d{9}$" />
									</Form.Item>
								</div>
								<div className="grid gap-3 md:grid-cols-3">
									<Form.Item label="建议数据密级" name="dataLevel">
										<Select options={DATA_LEVEL_OPTIONS} />
									</Form.Item>
									<Form.Item label="默认脱敏策略" name="defaultMaskingStrategy">
										<Select options={STRATEGY_OPTIONS} />
									</Form.Item>
									<Form.Item label="启用" name="enabled" valuePropName="checked">
										<Switch />
									</Form.Item>
								</div>
								<Form.Item label="描述说明" name="description">
									<Input placeholder="可选描述" />
								</Form.Item>
								<Space>
									<Button type="primary" loading={ruleSaving} onClick={() => void saveSensitiveRule()}>
										保存规则
									</Button>
									<Button onClick={() => setRuleFormOpen(false)}>取消</Button>
								</Space>
							</Form>
						</Card>
					) : null}

					<CompactTable<SecuritySensitiveRule>
						rowKey={(row, idx) => row.id || row.code || String(idx)}
						size="small"
						loading={rulesLoading}
						dataSource={rules}
						columns={ruleColumns}
						scroll={{ x: 900 }}
						pagination={{ pageSize: 8 }}
					/>
				</Space>
			</Modal>
		</Card>
	);
}
