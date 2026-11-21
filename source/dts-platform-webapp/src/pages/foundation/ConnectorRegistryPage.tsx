import { AppstoreOutlined } from "@ant-design/icons";
import type { TableProps } from "antd";
import { Button, Card, Descriptions, Drawer, message, Select, Space, Tag, Tooltip, Typography } from "antd";
import { useCallback, useEffect, useMemo, useState } from "react";
import connectorsService, { type InfraConnector } from "@/api/services/connectorsService";
import { PageHeader } from "@/components/page-header";
import { actionColumn, CompactTable } from "@/components/table";
import { useRouter } from "@/routes/hooks";
import { formatTime } from "@/utils/textUtils";
import { JsonView } from "./access/JsonView";

const { Text } = Typography;

const INCREMENTAL_COLUMN_WIDTH = 140;
const CONNECTOR_ACTION_COLUMN_WIDTH = 220;
const CONNECTOR_TABLE_SCROLL_X = 1215;

type ConnectorDrawerMode = "detail" | "config";

const CATEGORY_OPTIONS = [
	{ label: "全部", value: "" },
	{ label: "数据库", value: "DATABASE" },
	{ label: "文件", value: "FILE" },
	{ label: "API", value: "API" },
	{ label: "流式", value: "STREAM" },
];

const CAPABILITY_LABELS: Record<string, string> = {
	connectionTest: "连接测试",
	schemaDiscover: "结构发现",
	samplePreview: "数据采样",
	fullRefresh: "全量同步",
	append: "追加写入",
	timestampIncremental: "时间戳增量",
	primaryKeyIncremental: "主键增量",
	cdc: "CDC 变更捕获",
	odsGeneration: "生成 ODS",
	dbtSourceGeneration: "生成 dbt source",
};

const CATEGORY_LABELS: Record<string, string> = {
	DATABASE: "数据库",
	FILE: "文件",
	API: "API",
	STREAM: "流式",
};

const ENGINE_LABELS: Record<string, string> = {
	ADDAX: "Addax",
	API_RUNTIME: "API 运行时",
	FILE: "文件",
	FUTURE: "规划中",
};

/** 增量方式按 ELT 抽取语义排列：时间戳 → 主键 → CDC。 */
const INCREMENTAL_MODES = [
	{ key: "timestampIncremental", label: "时间戳", color: "blue" },
	{ key: "primaryKeyIncremental", label: "主键", color: "geekblue" },
	{ key: "cdc", label: "CDC", color: "orange" },
] as const;

const INCREMENTAL_HELP =
	"时间戳：按更新时间字段抽取新增和变更；主键：按递增主键抽取新增行；CDC：读取数据库变更日志；仅全量：每次整表或整文件重载 / 追加。";

const CATEGORY_COLORS: Record<string, string> = {
	DATABASE: "blue",
	FILE: "cyan",
	API: "purple",
	STREAM: "orange",
};

const ENGINE_COLORS: Record<string, string> = {
	ADDAX: "green",
	API_RUNTIME: "purple",
	FILE: "cyan",
	FUTURE: "default",
};

const CONNECTOR_STATUS_LABELS: Record<string, string> = {
	ACTIVE: "可选用",
	INACTIVE: "已停用",
};

/** 仅登记了能力声明、还不能落地 ODS 的连接器（如 SFTP / MinIO / Kafka）。 */
const isReservedConnector = (connector: InfraConnector) => connector.compatibility?.status === "reserved";

const DRIVER_STATUS_LABELS: Record<string, string> = {
	READY: "驱动就绪",
	MISSING: "缺少驱动",
	CUSTOM_REQUIRED: "自定义驱动",
	NOT_REQUIRED: "无需驱动",
};

const DRIVER_POLICY_LABELS: Record<string, string> = {
	BUNDLED: "随连接器内置",
	ADMIN_PROVIDED: "管理员补充",
	CUSTOM: "自定义",
	NOT_REQUIRED: "无需驱动",
};

const toArray = (value: unknown): string[] => {
	if (Array.isArray(value)) {
		return value.map((item) => String(item));
	}
	if (typeof value === "string" && value.trim()) {
		return [value.trim()];
	}
	return [];
};

const renderFieldTags = (value: unknown, color?: string) => {
	const fields = toArray(value);
	if (!fields.length) return "-";
	return (
		<Space size={[4, 4]} wrap>
			{fields.map((field) => (
				<Tag key={field} color={color}>
					{field}
				</Tag>
			))}
		</Space>
	);
};

const renderJson = (value: Record<string, any> | undefined, title: string) => (
	<JsonView value={value} title={title} emptyText="-" />
);

const capabilityEnabled = (connector: InfraConnector, key: string) => connector.capabilities?.[key] === true;

const getDrawerTitle = (connector: InfraConnector | null, mode: ConnectorDrawerMode) => {
	if (!connector) {
		return "连接器详情";
	}
	const base = connector.name || connector.connectorKey;
	if (mode === "config") {
		return `${base} / 配置要求`;
	}
	return `${base} / 连接器定义`;
};

/** 能力矩阵：列出全部能力，支持的高亮，不支持的置灰。 */
function CapabilityMatrix({ connector }: { connector: InfraConnector }) {
	return (
		<Space size={[4, 8]} wrap>
			{Object.keys(CAPABILITY_LABELS).map((key) =>
				capabilityEnabled(connector, key) ? (
					<Tag key={key} color={key === "cdc" ? "orange" : "processing"}>
						{CAPABILITY_LABELS[key]}
					</Tag>
				) : (
					<Tag key={key}>
						<Text type="secondary" delete>
							{CAPABILITY_LABELS[key]}
						</Text>
					</Tag>
				),
			)}
		</Space>
	);
}

function IncrementalModes({ connector }: { connector: InfraConnector }) {
	const modes = INCREMENTAL_MODES.filter((mode) => capabilityEnabled(connector, mode.key));
	if (!modes.length) return <Text type="secondary">仅全量</Text>;
	return (
		<Space size={4}>
			{modes.map((mode) => (
				<Tag key={mode.key} color={mode.color}>
					{mode.label}
				</Tag>
			))}
		</Space>
	);
}

function DriverStatusTag({ connector }: { connector: InfraConnector }) {
	const status = connector.driver?.status;
	const color =
		status === "READY"
			? "success"
			: status === "MISSING"
				? "error"
				: status === "CUSTOM_REQUIRED"
					? "processing"
					: "default";
	return <Tag color={color}>{DRIVER_STATUS_LABELS[status || ""] || "未检测"}</Tag>;
}

export default function ConnectorRegistryPage() {
	const router = useRouter();
	const [list, setList] = useState<InfraConnector[]>([]);
	const [loading, setLoading] = useState(false);
	const [category, setCategory] = useState("");
	const [selected, setSelected] = useState<InfraConnector | null>(null);
	const [drawerMode, setDrawerMode] = useState<ConnectorDrawerMode>("detail");
	const [seeding, setSeeding] = useState(false);

	const openConnectorDrawer = useCallback((connector: InfraConnector, mode: ConnectorDrawerMode) => {
		setSelected(connector);
		setDrawerMode(mode);
	}, []);

	const openDataSourceCreate = useCallback(
		(connectorKey?: string) => {
			const target = connectorKey
				? `/foundation/connections?create=1&connectorKey=${encodeURIComponent(connectorKey)}`
				: "/foundation/connections?create=1";
			router.push(target);
		},
		[router],
	);

	const loadList = useCallback(async () => {
		setLoading(true);
		try {
			const data = await connectorsService.list({
				category: category || undefined,
			});
			setList(Array.isArray(data) ? data : []);
		} catch {
			setList([]);
		} finally {
			setLoading(false);
		}
	}, [category]);

	useEffect(() => {
		void loadList();
	}, [loadList]);

	const handleSeed = async () => {
		setSeeding(true);
		try {
			const data = await connectorsService.seed();
			setList(Array.isArray(data) ? data : []);
			message.success("连接器目录已刷新");
		} catch {
			// handled by global interceptor
		} finally {
			setSeeding(false);
		}
	};

	const summary = useMemo(() => {
		const byCategory = new Map<string, number>();
		for (const item of list) {
			const key = item.category || "UNKNOWN";
			byCategory.set(key, (byCategory.get(key) || 0) + 1);
		}
		return {
			categories: Array.from(byCategory.entries()),
			missingDriver: list.filter((item) => item.driver?.status === "MISSING").length,
			reserved: list.filter(isReservedConnector).length,
		};
	}, [list]);

	const columns = useMemo<TableProps<InfraConnector>["columns"]>(
		() => [
			{
				title: "连接器",
				dataIndex: "name",
				sorter: (a, b) => (a.name || "").localeCompare(b.name || ""),
				key: "name",
				width: 160,
				// 连接器标识与「源类型」基本相同，列表只显示名称，标识在详情抽屉里查看。
				render: (_: string, record) => (
					<Button type="link" className="h-auto p-0" onClick={() => openConnectorDrawer(record, "detail")}>
						{record.name || record.connectorKey}
					</Button>
				),
			},
			{
				title: "分类",
				dataIndex: "category",
				key: "category",
				width: 90,
				render: (value: string) => (
					<Tag color={CATEGORY_COLORS[value] || "default"}>{CATEGORY_LABELS[value] || value || "-"}</Tag>
				),
			},
			{
				title: "源类型",
				dataIndex: "sourceType",
				key: "sourceType",
				width: 115,
				render: (value?: string) => (value ? value.toUpperCase() : "-"),
			},
			{
				title: "默认引擎",
				dataIndex: "defaultEngine",
				key: "defaultEngine",
				width: 110,
				render: (value: string) => (
					<Tag color={ENGINE_COLORS[value] || "default"}>{ENGINE_LABELS[value] || value || "-"}</Tag>
				),
			},
			{
				// 列表只看 ELT 抽取最关心的增量方式；完整能力矩阵在详情抽屉里。
				title: (
					<Tooltip title={INCREMENTAL_HELP}>
						<span>增量同步</span>
					</Tooltip>
				),
				key: "incremental",
				width: INCREMENTAL_COLUMN_WIDTH,
				render: (_: unknown, record) => <IncrementalModes connector={record} />,
			},
			{
				title: "驱动",
				key: "driver",
				width: 120,
				render: (_: unknown, record) => <DriverStatusTag connector={record} />,
			},
			{
				title: "目录状态",
				dataIndex: "status",
				key: "status",
				width: 100,
				render: (value: string, record) =>
					isReservedConnector(record) ? (
						<Tooltip title="仅登记能力声明，暂不支持接入落地 ODS">
							<Text type="secondary">预留</Text>
						</Tooltip>
					) : (
						<Text type={value === "ACTIVE" ? "success" : "secondary"}>
							{CONNECTOR_STATUS_LABELS[value] || value || "-"}
						</Text>
					),
			},
			{
				title: "更新时间",
				dataIndex: "lastUpdatedAt",
				sorter: (a, b) => {
					const ta = a.lastUpdatedAt ? new Date(a.lastUpdatedAt as any).getTime() : 0;
					const tb = b.lastUpdatedAt ? new Date(b.lastUpdatedAt as any).getTime() : 0;
					return ta - tb;
				},
				key: "lastUpdatedAt",
				width: 160,
				render: (value: string) => formatTime(value),
			},
			actionColumn<InfraConnector>(
				(record) => [
					{
						key: "create-source",
						label: "创建数据源",
						disabled: record.driver?.status === "MISSING",
						onClick: () => openDataSourceCreate(record.connectorKey),
					},
					{ key: "config", label: "配置要求", onClick: () => openConnectorDrawer(record, "config") },
				],
				{ width: CONNECTOR_ACTION_COLUMN_WIDTH },
			),
		],
		[openConnectorDrawer, openDataSourceCreate],
	);

	return (
		<div className="space-y-4">
			<PageHeader
				title="数据接入基础 / 连接器目录"
				actions={
					<Space wrap>
						<Button onClick={() => openDataSourceCreate()}>创建数据源</Button>
						<Button onClick={loadList} disabled={loading}>
							刷新
						</Button>
						<Button type="primary" onClick={handleSeed} loading={seeding}>
							同步内置
						</Button>
					</Space>
				}
			/>
			<Card
				title="连接器目录"
				extra={
					<Space wrap>
						<Select style={{ width: 120 }} value={category} options={CATEGORY_OPTIONS} onChange={setCategory} />
					</Space>
				}
			>
				<Space className="mb-3" size={[8, 8]} wrap>
					<Tag icon={<AppstoreOutlined />}>共 {list.length} 个</Tag>
					{summary.categories.map(([key, count]) => (
						<Tag key={key} color={CATEGORY_COLORS[key] || "default"}>
							{CATEGORY_LABELS[key] || key} {count}
						</Tag>
					))}
					{summary.missingDriver ? (
						<Tooltip title="数据库驱动未就绪的连接器不能创建数据源，请先补充驱动">
							<Tag color="error">缺少驱动 {summary.missingDriver}</Tag>
						</Tooltip>
					) : null}
					{summary.reserved ? <Tag>预留 {summary.reserved}</Tag> : null}
				</Space>

				<CompactTable
					rowKey="connectorKey"
					columns={columns}
					dataSource={list}
					loading={loading}
					className="connector-registry-table"
					scroll={{ x: CONNECTOR_TABLE_SCROLL_X }}
					tableLayout="fixed"
					pagination={{ defaultPageSize: 10 }}
				/>

				<Drawer
					title={getDrawerTitle(selected, drawerMode)}
					open={Boolean(selected)}
					onClose={() => setSelected(null)}
					width={720}
					destroyOnClose
					footer={
						selected ? (
							<Space className="w-full justify-end">
								<Button onClick={() => setSelected(null)}>关闭</Button>
								<Button
									type="primary"
									disabled={selected.driver?.status === "MISSING"}
									onClick={() => openDataSourceCreate(selected.connectorKey)}
								>
									创建数据源
								</Button>
							</Space>
						) : null
					}
				>
					{selected ? (
						<Space direction="vertical" size="large" className="w-full">
							{drawerMode === "detail" ? (
								<>
									<Descriptions size="small" column={2}>
										<Descriptions.Item label="连接器 Key">{selected.connectorKey}</Descriptions.Item>
										<Descriptions.Item label="目录状态">
											{isReservedConnector(selected)
												? "预留（暂不支持接入落地 ODS）"
												: selected.status
													? CONNECTOR_STATUS_LABELS[selected.status] || selected.status
													: "-"}
										</Descriptions.Item>
										<Descriptions.Item label="分类">
											{CATEGORY_LABELS[selected.category] || selected.category || "-"}
										</Descriptions.Item>
										<Descriptions.Item label="源类型">{selected.sourceType?.toUpperCase() || "-"}</Descriptions.Item>
										<Descriptions.Item label="默认引擎">
											{ENGINE_LABELS[selected.defaultEngine || ""] || selected.defaultEngine || "-"}
										</Descriptions.Item>
										<Descriptions.Item label="排序">{selected.displayOrder ?? "-"}</Descriptions.Item>
										<Descriptions.Item label="驱动状态">
											<DriverStatusTag connector={selected} />
										</Descriptions.Item>
										<Descriptions.Item label="驱动策略">
											{DRIVER_POLICY_LABELS[selected.driver?.policy || ""] || "-"}
										</Descriptions.Item>
										<Descriptions.Item label="驱动主类" span={2}>
											{selected.driver?.driverClass || "-"}
										</Descriptions.Item>
										<Descriptions.Item label="驱动文件" span={2}>
											{selected.driver?.fileName || selected.driver?.message || "-"}
										</Descriptions.Item>
										<Descriptions.Item label="更新时间" span={2}>
											{formatTime(selected.lastUpdatedAt)}
										</Descriptions.Item>
										<Descriptions.Item label="说明" span={2}>
											{selected.description || "-"}
										</Descriptions.Item>
									</Descriptions>

									<div>
										<Text strong>能力矩阵</Text>
										<div className="mt-2">
											<CapabilityMatrix connector={selected} />
										</div>
									</div>
								</>
							) : (
								<>
									<div>
										<Text strong>配置要求</Text>
										<div className="mt-2">
											<Descriptions size="small" column={1}>
												<Descriptions.Item label="必填字段">
													{renderFieldTags(selected.configSchema?.required, "blue")}
												</Descriptions.Item>
												<Descriptions.Item label="可选字段">
													{renderFieldTags(selected.configSchema?.optional)}
												</Descriptions.Item>
												<Descriptions.Item label="新建默认值">
													{renderJson(selected.configSchema?.defaults, "新建默认值")}
												</Descriptions.Item>
												<Descriptions.Item label="敏感字段">
													{renderFieldTags(selected.sensitiveFields, "red")}
												</Descriptions.Item>
											</Descriptions>
										</div>
									</div>

									<div>
										<Text strong>部署兼容性</Text>
										<div className="mt-2">{renderJson(selected.compatibility, "部署兼容性")}</div>
									</div>
								</>
							)}
						</Space>
					) : null}
				</Drawer>
			</Card>
		</div>
	);
}
