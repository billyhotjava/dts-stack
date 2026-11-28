import { Alert, Button, Empty, Form, Input, Radio, Select, Space, Tag, Typography } from "antd";
import type { FormInstance } from "antd/es/form";
import { useState } from "react";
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
	onDiscoveryInputChange: () => void;
};

const tableKey = (table: TableInfo) => (table.schema ? `${table.schema}.${table.name}` : table.name);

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
	const selectionMode = Form.useWatch("tableSelectionMode", form) || "all";
	const selectedTables = Form.useWatch("selectedTables", { form, preserve: true }) || [];
	const syncPrefix = Form.useWatch("syncPrefix", form) || "";
	const [pagination, setPagination] = useState({ current: 1, pageSize: 10 });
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
							onChange={onDiscoveryInputChange}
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
					<Input placeholder="可选，例如：crm" onChange={onDiscoveryInputChange} />
				</Form.Item>
				<Form.Item name="readerTablePattern" label="表名筛选">
					<Input placeholder="可选，例如：customer%" onChange={onDiscoveryInputChange} />
				</Form.Item>
			</div>
			<div>
				<Button
					type="primary"
					ghost
					loading={discovering}
					onClick={() => {
						setPagination((previous) => ({ ...previous, current: 1 }));
						onDiscover();
					}}
				>
					发现源表
				</Button>
			</div>
			{discoverError ? <Alert type="warning" showIcon message={discoverError} /> : null}
			<Form.Item name="tableSelectionMode" label="资源范围">
				<Radio.Group>
					<Radio.Button value="all">全部表</Radio.Button>
					<Radio.Button value="manual">手动选择</Radio.Button>
				</Radio.Group>
			</Form.Item>
			{discoveredTables.length ? (
				<CompactTable
					className={styles.sourceTable}
					size="small"
					rowKey={tableKey}
					dataSource={discoveredTables}
					pagination={{
						...pagination,
						onChange: (current, pageSize) =>
							setPagination((previous) => ({ current: previous.pageSize === pageSize ? current : 1, pageSize })),
					}}
					rowSelection={
						selectionMode === "manual"
							? {
									selectedRowKeys: selectedTables,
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
							render: (_value, row) => (
								<Space wrap>
									<span style={{ overflowWrap: "anywhere" }}>{tableKey(row)}</span>
									<Tag>{row.type || "TABLE"}</Tag>
								</Space>
							),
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
