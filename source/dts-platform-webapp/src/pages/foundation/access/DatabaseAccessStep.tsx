import { Alert, Button, Empty, Form, Input, Radio, Select, Space, Tag, Typography } from "antd";
import type { FormInstance } from "antd/es/form";
import { useMemo, useState } from "react";
import { useNavigate } from "react-router";
import type { TableInfo } from "@/api/ingestion";
import type { InfraDataSource } from "@/api/services/dataSourcesService";
import { CompactTable, compareCell } from "@/components/table";
import styles from "./AccessPlanWizardPage.module.css";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { applyPrefixToTables } from "./shared/ingestionFormHelpers";

type Props = {
	form: FormInstance<AccessPlanFormValues>;
	phase?: "source" | "resource";
	dataSources: InfraDataSource[];
	discoveredTables: TableInfo[];
	discovering: boolean;
	discoverError: string;
	onDiscover: () => void;
	onDiscoveryInputChange: (options?: { clearSelection?: boolean }) => void;
};

const tableKey = (table: TableInfo) => (table.schema ? `${table.schema}.${table.name}` : table.name);

const parseSavedTableInfo = (entry: string): TableInfo => {
	const trimmed = entry.trim();
	const dotIndex = trimmed.indexOf(".");
	if (dotIndex > 0 && dotIndex < trimmed.length - 1) {
		return {
			schema: trimmed.slice(0, dotIndex),
			name: trimmed.slice(dotIndex + 1),
			type: "TABLE",
		};
	}
	return { name: trimmed, type: "TABLE" };
};

export function DatabaseAccessStep({
	form,
	phase = "resource",
	dataSources,
	discoveredTables,
	discovering,
	discoverError,
	onDiscover,
	onDiscoveryInputChange,
}: Props) {
	const navigate = useNavigate();
	const watchedSelectionMode = Form.useWatch("tableSelectionMode", { form, preserve: true });
	const selectionMode = watchedSelectionMode ?? form.getFieldValue("tableSelectionMode") ?? "all";
	const watchedSelectedTables = Form.useWatch("selectedTables", { form, preserve: true });
	const selectedTables = watchedSelectedTables ?? form.getFieldValue("selectedTables") ?? [];
	const watchedReaderSchema = Form.useWatch("readerSchema", { form, preserve: true });
	const readerSchema = watchedReaderSchema ?? form.getFieldValue("readerSchema") ?? "";
	const watchedReaderTablePattern = Form.useWatch("readerTablePattern", { form, preserve: true });
	const readerTablePattern = watchedReaderTablePattern ?? form.getFieldValue("readerTablePattern") ?? "";
	const watchedSyncPrefix = Form.useWatch("syncPrefix", { form, preserve: true });
	const syncPrefix = watchedSyncPrefix ?? form.getFieldValue("syncPrefix") ?? "";
	const [pagination, setPagination] = useState({ current: 1, pageSize: 10 });
	const [showSelectedOnly, setShowSelectedOnly] = useState(false);
	const hasFilter = Boolean(String(readerSchema).trim() || String(readerTablePattern).trim());

	const { tableRows, savedOnlyKeys, hiddenSelectedCount } = useMemo(() => {
		const discoveredByKey = new Map<string, TableInfo>();
		for (const table of discoveredTables) {
			discoveredByKey.set(tableKey(table), table);
		}
		const missingSelected =
			selectionMode === "manual" ? selectedTables.filter((key) => !discoveredByKey.has(key)) : [];
		const savedOnly = new Set(missingSelected);
		if (selectionMode === "manual" && showSelectedOnly && selectedTables.length > 0) {
			return {
				tableRows: selectedTables.map((key) => discoveredByKey.get(key) || parseSavedTableInfo(key)),
				savedOnlyKeys: savedOnly,
				hiddenSelectedCount: 0,
			};
		}
		if (discoveredTables.length > 0) {
			if (!hasFilter && missingSelected.length > 0) {
				return {
					tableRows: [...missingSelected.map(parseSavedTableInfo), ...discoveredTables],
					savedOnlyKeys: savedOnly,
					hiddenSelectedCount: 0,
				};
			}
			return {
				tableRows: discoveredTables,
				savedOnlyKeys: savedOnly,
				hiddenSelectedCount: missingSelected.length,
			};
		}
		if (selectionMode === "manual" && selectedTables.length > 0) {
			return {
				tableRows: selectedTables.map(parseSavedTableInfo),
				savedOnlyKeys: savedOnly,
				hiddenSelectedCount: 0,
			};
		}
		return {
			tableRows: [],
			savedOnlyKeys: savedOnly,
			hiddenSelectedCount: 0,
		};
	}, [discoveredTables, hasFilter, selectedTables, selectionMode, showSelectedOnly]);

	const previewSourceTables =
		selectionMode === "manual" ? selectedTables : discoveredTables.map((table) => tableKey(table));
	const previewTargetTables = applyPrefixToTables(previewSourceTables, syncPrefix);

	if (phase === "source") {
		return (
			<div className="space-y-5">
				<div className="flex flex-wrap items-center justify-between gap-2">
					<Typography.Title level={4} className="!mb-0">
						选择数据库连接
					</Typography.Title>
					<Space wrap>
						<Button type="link" className="h-auto p-0" onClick={() => navigate("/foundation/connections")}>管理连接</Button>
						<Button type="link" className="h-auto p-0" onClick={() => navigate("/foundation/connections?create=1")}>新建连接</Button>
					</Space>
				</div>
				<div className="grid gap-4 md:grid-cols-2">
					<Form.Item name="name" label="任务名称" rules={[{ required: true, message: "请输入任务名称" }]}>
						<Input placeholder="例如：CRM 客户主数据入湖" />
					</Form.Item>
					<Form.Item name="sourceDataSourceId" label="源连接" rules={[{ required: true, message: "请选择数据库连接" }]}>
						<Select
							showSearch
							optionFilterProp="label"
							placeholder="选择已验证连接"
							onChange={() => onDiscoveryInputChange({ clearSelection: true })}
							options={dataSources.map((item) => ({ label: `${item.name} · ${item.type}`, value: item.id }))}
						/>
					</Form.Item>
				</div>
				<Form.Item name="description" label="用途说明">
					<Input.TextArea rows={2} placeholder="可选，说明数据用途和范围" />
				</Form.Item>
			</div>
		);
	}

	return (
		<div className="space-y-5">
			<Typography.Title level={4} className="!mb-0">
				定义入湖资源
			</Typography.Title>
			<div className="grid gap-4 md:grid-cols-3">
				<Form.Item name="sourceSystem" label="来源系统标识">
					<Input placeholder="例如：CRM" />
				</Form.Item>
				<Form.Item name="readerSchema" label="Schema">
					<Input
						placeholder="可选，例如：crm"
						onChange={() => onDiscoveryInputChange({ clearSelection: false })}
					/>
				</Form.Item>
				<Form.Item name="readerTablePattern" label="表名筛选">
					<Input
						placeholder="可选，例如：customer%"
						onChange={() => onDiscoveryInputChange({ clearSelection: false })}
					/>
				</Form.Item>
			</div>
			<div>
				<Button
					type="primary"
					ghost
					loading={discovering}
					onClick={() => {
						setShowSelectedOnly(false);
						setPagination((previous) => ({ ...previous, current: 1 }));
						onDiscover();
					}}
				>
					发现源表
				</Button>
			</div>
			{discoverError ? <Alert type="warning" showIcon message={discoverError} /> : null}
			<Form.Item name="tableSelectionMode" label="资源范围">
				<Radio.Group
					onChange={(event) => {
						if (event.target.value !== "manual") setShowSelectedOnly(false);
					}}
				>
					<Radio.Button value="all">全部表</Radio.Button>
					<Radio.Button value="manual">手动选择</Radio.Button>
				</Radio.Group>
			</Form.Item>
			{selectionMode === "manual" && selectedTables.length > 0 ? (
				<div className="flex flex-wrap items-center justify-between gap-2">
					<Space wrap size={[8, 4]}>
						<Tag color="blue">已选 {selectedTables.length} 张源表</Tag>
						{discoveredTables.length === 0 ? (
							<Typography.Text type="secondary">
								{discovering
									? "已保留上次选择的源表，正在从源库加载完整表列表…"
									: "当前展示任务已保存的源表；点击“发现源表”可从源库刷新完整表列表并保留已选记录。"}
							</Typography.Text>
						) : hasFilter && hiddenSelectedCount > 0 && !showSelectedOnly ? (
							<Typography.Text type="secondary">
								当前筛选结果外另有 {hiddenSelectedCount} 张已选表已保留
							</Typography.Text>
						) : null}
					</Space>
					<Space wrap size={12}>
						{discoveredTables.length > 0 ? (
							<Button
								type="link"
								size="small"
								className="h-auto p-0"
								onClick={() => {
									setShowSelectedOnly((previous) => !previous);
									setPagination((previous) => ({ ...previous, current: 1 }));
								}}
							>
								{showSelectedOnly ? "查看全部发现表" : `仅看已选（${selectedTables.length}）`}
							</Button>
						) : null}
						<Button
							type="link"
							size="small"
							danger
							className="h-auto p-0"
							onClick={() => {
								setShowSelectedOnly(false);
								form.setFieldValue("selectedTables", []);
							}}
						>
							清空已选
						</Button>
					</Space>
				</div>
			) : null}
			{tableRows.length ? (
				<CompactTable
					className={styles.sourceTable}
					size="small"
					loading={discovering}
					rowKey={tableKey}
					dataSource={tableRows}
					pagination={{
						...pagination,
						onChange: (current, pageSize) =>
							setPagination((previous) => ({ current: previous.pageSize === pageSize ? current : 1, pageSize })),
					}}
					rowSelection={
						selectionMode === "manual"
							? {
									selectedRowKeys: selectedTables,
									preserveSelectedRowKeys: true,
									onChange: (keys) => form.setFieldValue("selectedTables", keys.map(String)),
								}
							: undefined
					}
					columns={[
						{
							title: "Schema",
							dataIndex: "schema",
							key: "schema",
							sorter: (a, b) => compareCell(a.schema, b.schema),
							render: (value) => value || "-",
						},
						{
							title: "表",
							dataIndex: "name",
							key: "name",
							sorter: (a, b) => compareCell(a.name, b.name),
							render: (_value, row) => {
								const key = tableKey(row);
								const isSavedOnly = savedOnlyKeys.has(key);
								return (
									<Space wrap>
										<span style={{ overflowWrap: "anywhere" }}>{key}</span>
										<Tag>{row.type || "TABLE"}</Tag>
										{isSavedOnly ? (
											<Tag color={discoveredTables.length > 0 ? "orange" : "blue"}>
												{discoveredTables.length > 0 ? "已保存（未在当前发现结果中）" : "已保存"}
											</Tag>
										) : null}
									</Space>
								);
							},
						},
						{
							title: "目标表名预览",
							key: "targetPreview",
							render: (_value, row) => (
								<Typography.Text code style={{ overflowWrap: "anywhere" }}>
									{applyPrefixToTables([tableKey(row)], syncPrefix)[0] || row.name}
								</Typography.Text>
							),
						},
						{
							title: "表别名（源表注释）",
							dataIndex: "comment",
							key: "comment",
							width: "32%",
							sorter: (a, b) => compareCell(a.comment, b.comment),
							render: (value: string | null | undefined) => (
								<span style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{value?.trim() || "—"}</span>
							),
						},
					]}
				/>
			) : (
				<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="尚未发现源表" />
			)}
			<Form.Item name="syncPrefix" label="ODS 表前缀" extra="前缀和源表名组成目标表名，字段按源字段名同步。">
				<Input placeholder="例如：ods_crm_" />
			</Form.Item>
			{previewTargetTables.length > 0 ? (
				<Alert
					type="info"
					showIcon
					message={`目标表名预览（共 ${previewTargetTables.length} 张）`}
					description={
						<Space wrap size={[6, 6]}>
							{previewTargetTables.slice(0, 8).map((target) => (
								<Tag key={target} color="blue">
									{target}
								</Tag>
							))}
							{previewTargetTables.length > 8 ? (
								<Typography.Text type="secondary">等 {previewTargetTables.length} 张表</Typography.Text>
							) : null}
						</Space>
					}
				/>
			) : null}
		</div>
	);
}
