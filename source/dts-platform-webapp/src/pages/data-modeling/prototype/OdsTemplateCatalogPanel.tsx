import { Alert, Button, Card, Descriptions, Input, Select, Space, Spin, Tag, Typography } from "antd";
import { useCallback, useEffect, useState } from "react";
import { useNavigate } from "react-router";
import {
	getOdsTemplate,
	listOdsTemplates,
	type OdsTemplate,
	type OdsTemplateColumn,
	odsTemplateQualifiedTableName,
} from "@/api/odsTemplateApi";
import type { CatalogDomain } from "@/api/services/catalogDomainService";
import { actionColumn, type CompactColumns, CompactTable } from "@/components/table";
import { formatDateTime } from "@/utils/format";

type Props = {
	domains: CatalogDomain[];
	onCreateRes?: () => void;
	createDisabled?: boolean;
};

const formatColumnType = (column: OdsTemplateColumn) => {
	const raw = column.dataType || "text";
	if (raw.includes("(")) return raw;
	const lower = raw.toLowerCase();
	if ((lower === "varchar" || lower === "char") && column.length) return `${raw}(${column.length})`;
	if ((lower === "numeric" || lower === "decimal") && column.precision) {
		return column.scale != null ? `${raw}(${column.precision},${column.scale})` : `${raw}(${column.precision})`;
	}
	return raw;
};

export function OdsTemplateCatalogPanel({ domains, onCreateRes, createDisabled }: Props) {
	const navigate = useNavigate();
	const [keyword, setKeyword] = useState("");
	const [domainId, setDomainId] = useState<string>("");
	const [templates, setTemplates] = useState<OdsTemplate[]>([]);
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState("");
	const [activeTemplate, setActiveTemplate] = useState<OdsTemplate | null>(null);
	const [drawerOpen, setDrawerOpen] = useState(false);
	const [detailLoading, setDetailLoading] = useState(false);

	const domainById = new Map(domains.map((item) => [item.id, item.name]));

	const loadTemplates = useCallback(async () => {
		setLoading(true);
		setError("");
		try {
			const list = await listOdsTemplates({
				keyword: keyword.trim() || undefined,
				domainId: domainId || undefined,
			});
			setTemplates(Array.isArray(list) ? list : []);
		} catch {
			setTemplates([]);
			setError("ODS 模板列表加载失败，请稍后重试。");
		} finally {
			setLoading(false);
		}
	}, [domainId, keyword]);

	useEffect(() => {
		void loadTemplates();
	}, [loadTemplates]);

	const openDetail = async (row: OdsTemplate) => {
		setActiveTemplate(row);
		setDrawerOpen(true);
		if (row.columns?.length) return;
		setDetailLoading(true);
		try {
			const detail = await getOdsTemplate(row.id);
			setActiveTemplate(detail);
		} catch {
			// Keep list snapshot when detail fetch fails
		} finally {
			setDetailLoading(false);
		}
	};

	const openIngestionWithTemplate = (template: OdsTemplate) => {
		navigate(`/foundation/data-sources/access/new?kind=file&templateId=${encodeURIComponent(template.id)}`);
	};

	const columns: CompactColumns<OdsTemplate> = [
		{
			title: "模板名称",
			key: "displayName",
			width: 200,
			render: (_, row) => (
				<Button type="link" className="h-auto p-0 text-left" onClick={() => void openDetail(row)}>
					{row.displayName || row.code}
				</Button>
			),
		},
		{
			title: "模板编码",
			dataIndex: "code",
			key: "code",
			width: 180,
			render: (value: string) => <Typography.Text code>{value}</Typography.Text>,
		},
		{
			title: "目标物理表",
			key: "tableName",
			width: 200,
			render: (_, row) => <Typography.Text code>{odsTemplateQualifiedTableName(row)}</Typography.Text>,
		},
		{
			title: "来源包",
			dataIndex: "packageKey",
			key: "packageKey",
			width: 140,
			render: (value?: string | null) => value || "—",
		},
		{
			title: "版本",
			dataIndex: "revision",
			key: "revision",
			width: 84,
			render: (value: number) => <Tag color="blue">V{value || 1}</Tag>,
		},
		{
			title: "字段数",
			key: "columnCount",
			width: 84,
			render: (_, row) => row.columns?.length ?? 0,
		},
		{
			title: "更新时间",
			dataIndex: "updatedAt",
			key: "updatedAt",
			width: 165,
			render: (value?: string | null) => (value ? formatDateTime(value) : "—"),
		},
		actionColumn<OdsTemplate>(
			(row) => [
				{
					key: "detail",
					label: "查看",
					onClick: () => void openDetail(row),
				},
				{
					key: "ingest",
					label: "按模板创建接入",
					onClick: () => openIngestionWithTemplate(row),
				},
			],
			{ maxActions: 2 },
		),
	];

	const detailFieldColumns: CompactColumns<OdsTemplateColumn> = [
		{
			title: "字段名",
			dataIndex: "name",
			key: "name",
			width: 180,
			render: (value: string, row) => (
				<Space size={4}>
					<Typography.Text code>{value}</Typography.Text>
					{row.primaryKey ? <Tag color="gold">主键</Tag> : null}
				</Space>
			),
		},
		{
			title: "中文名",
			dataIndex: "label",
			key: "label",
			width: 150,
			render: (value?: string | null) => value || "—",
		},
		{
			title: "类型",
			key: "dataType",
			width: 140,
			render: (_, row) => <Typography.Text code>{formatColumnType(row)}</Typography.Text>,
		},
		{
			title: "可空",
			dataIndex: "nullable",
			key: "nullable",
			width: 72,
			render: (value?: boolean) => (value === false ? <Tag color="orange">必填</Tag> : <Tag>可空</Tag>),
		},
		{
			title: "默认值",
			dataIndex: "defaultValue",
			key: "defaultValue",
			width: 120,
			render: (value?: string | null) => value || "—",
		},
		{
			title: "说明",
			dataIndex: "description",
			key: "description",
			render: (value?: string | null) => value || "—",
		},
	];

	return (
		<section className="space-y-4" aria-label="ODS 模板列表">
			{onCreateRes && (
				<Alert
					type="info"
					message="RES-01 · 海上风电仿真数据"
					description="关联已有专用表或按模板建表，保存源模型后即可接入 RES 文件。"
					action={
						<Button type="primary" disabled={createDisabled} onClick={onCreateRes}>
							创建 RES-01 源模型
						</Button>
					}
				/>
			)}
			<Alert
				type="info"
				showIcon
				message="模型包导入的 ODS 模板仅供建表与字段对齐参考"
				description="以下模板为只读，数据集成负责创建和维护对应的物理表，下游模型可只读引用同名物理表。"
			/>
			<div className="flex flex-wrap items-center gap-3">
				<Input.Search
					allowClear
					style={{ width: 280 }}
					placeholder="搜索模板名称、编码或表名"
					value={keyword}
					onChange={(e) => setKeyword(e.target.value)}
					onSearch={() => void loadTemplates()}
				/>
				<Select
					allowClear
					style={{ width: 200 }}
					placeholder="全部数据域"
					value={domainId || undefined}
					options={domains.map((domain) => ({ value: domain.id, label: domain.name }))}
					onChange={(value) => setDomainId(value || "")}
				/>
				<Button loading={loading} onClick={() => void loadTemplates()}>
					刷新
				</Button>
			</div>
			{error ? <Alert type="error" showIcon message={error} /> : null}
			<CompactTable<OdsTemplate>
				rowKey="id"
				loading={loading}
				columns={columns}
				dataSource={templates}
				pagination={{ pageSize: 10 }}
				locale={{ emptyText: "暂无从模型包导入的 ODS 模板" }}
			/>
			{drawerOpen ? (
				<Card
					className="mt-4"
					size="small"
					data-testid="ods-template-detail-panel"
					title={activeTemplate ? `ODS 模板 · ${activeTemplate.displayName || activeTemplate.code}` : "ODS 模板详情"}
					extra={
						<Space>
							{activeTemplate ? (
								<Button type="primary" onClick={() => openIngestionWithTemplate(activeTemplate)}>
									按此模板创建接入任务
								</Button>
							) : null}
							<Button onClick={() => setDrawerOpen(false)}>返回模板列表</Button>
						</Space>
					}
				>
				{detailLoading ? (
					<div className="py-10 text-center">
						<Spin tip="正在读取模板字段定义" />
					</div>
				) : activeTemplate ? (
					<div className="space-y-4">
						<Descriptions bordered size="small" column={2}>
							<Descriptions.Item label="模板编码">
								<Typography.Text code>{activeTemplate.code}</Typography.Text>
							</Descriptions.Item>
							<Descriptions.Item label="模板版本">
								<Tag color="blue">V{activeTemplate.revision || 1}</Tag>
							</Descriptions.Item>
							<Descriptions.Item label="目标物理表">
								<Typography.Text code>{odsTemplateQualifiedTableName(activeTemplate)}</Typography.Text>
							</Descriptions.Item>
							<Descriptions.Item label="来源模型包">{activeTemplate.packageKey || "—"}</Descriptions.Item>
							<Descriptions.Item label="所属数据域">
								{activeTemplate.domainId ? domainById.get(activeTemplate.domainId) || activeTemplate.domainId : "—"}
							</Descriptions.Item>
							<Descriptions.Item label="更新时间">
								{activeTemplate.updatedAt ? formatDateTime(activeTemplate.updatedAt) : "—"}
							</Descriptions.Item>
							{activeTemplate.description ? (
								<Descriptions.Item label="说明" span={2}>
									{activeTemplate.description}
								</Descriptions.Item>
							) : null}
						</Descriptions>
						<div>
							<Typography.Title level={5} className="!mb-2">
								字段定义（{activeTemplate.columns?.length ?? 0} 个）
							</Typography.Title>
							<CompactTable<OdsTemplateColumn>
								size="small"
								rowKey="name"
								columns={detailFieldColumns}
								dataSource={activeTemplate.columns || []}
								pagination={false}
								locale={{ emptyText: "模板未声明字段" }}
							/>
						</div>
					</div>
				) : null}
				</Card>
			) : null}
		</section>
	);
}
