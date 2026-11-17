import {
	Alert,
	Button,
	Card,
	Col,
	Empty,
	Form,
	Input,
	InputNumber,
	Modal,
	Row,
	Select,
	Space,
	Tag,
	Typography,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import { type ReactNode, useCallback, useEffect, useState } from "react";
import { toast } from "sonner";
import { actionColumn, CompactTable } from "@/components/table";
import { ExternalAppDetailDrawer } from "./ExternalAppDetailDrawer";
import {
	type AppCreateInput,
	type ExternalAppListItem,
	type ExternalAppsApiError,
	externalAppsApi,
	type PageResult,
} from "./externalAppsApi";
import { apiLabel, DATA_LEVEL_OPTIONS, levelLabel, statusTag } from "./labels";

const { Text } = Typography;

export const APP_CODE_PATTERN = /^[A-Za-z0-9][A-Za-z0-9_-]{1,63}$/;
const DEFAULT_PAGE_SIZE = 10;

type LoadState =
	| { phase: "loading" }
	| { phase: "error"; error: ExternalAppsApiError }
	| { phase: "ready"; page: PageResult<ExternalAppListItem> };

/** 数据服务中心 → 共享交换 → 外部应用 (Sprint110 F3/T04). Visible to institute-level administrators only. */
export function ExternalAppsPanel() {
	const [state, setState] = useState<LoadState>({ phase: "loading" });
	const [keyword, setKeyword] = useState("");
	const [status, setStatus] = useState<string | undefined>(undefined);
	const [page, setPage] = useState(0);
	const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
	const [createOpen, setCreateOpen] = useState(false);
	const [detailId, setDetailId] = useState<string | null>(null);

	const load = useCallback(async () => {
		setState((prev) => (prev.phase === "ready" ? prev : { phase: "loading" }));
		try {
			const result = await externalAppsApi.list({
				keyword: keyword.trim() || undefined,
				status,
				page,
				size: pageSize,
			});
			setState({ phase: "ready", page: result });
		} catch (error) {
			setState({ phase: "error", error: error as ExternalAppsApiError });
		}
	}, [keyword, status, page, pageSize]);

	useEffect(() => {
		void load();
	}, [load]);

	const toggleStatus = (record: ExternalAppListItem) => {
		const next = record.status === "ACTIVE" ? "DISABLED" : "ACTIVE";
		Modal.confirm({
			title: next === "DISABLED" ? `停用「${record.appName}」？` : `启用「${record.appName}」？`,
			content:
				next === "DISABLED"
					? "停用后该应用的所有令牌立即无法调用接口（约 1 分钟内生效），令牌本身不会被作废。"
					: "启用后该应用未过期、未作废的令牌可以重新调用已授权接口。",
			okText: next === "DISABLED" ? "停用" : "启用",
			okButtonProps: { danger: next === "DISABLED" },
			onOk: async () => {
				try {
					await externalAppsApi.update(record.id, {
						appName: record.appName,
						ownerUnit: record.ownerUnit ?? undefined,
						contact: record.contact ?? undefined,
						qpsLimit: record.qpsLimit ?? null,
						maxLevel: record.maxLevel ?? null,
						status: next,
					});
					toast.success(next === "DISABLED" ? "已停用" : "已启用");
					await load();
				} catch (error) {
					toast.error((error as ExternalAppsApiError).message);
				}
			},
		});
	};

	const columns: ColumnsType<ExternalAppListItem> = [
		{ title: "应用编码", dataIndex: "appCode", width: 140 },
		{ title: "应用名称", dataIndex: "appName" },
		{ title: "所属单位", dataIndex: "ownerUnit", render: (v) => v || "-" },
		{ title: "状态", dataIndex: "status", width: 80, render: (v) => statusTag(v) },
		{
			title: "已授权接口",
			dataIndex: "grants",
			render: (grants: string[]) =>
				grants?.length ? (
					grants.map((code) => <Tag key={code}>{apiLabel(code)}</Tag>)
				) : (
					<Text type="secondary">未授权</Text>
				),
		},
		{ title: "最高密级", dataIndex: "maxLevel", width: 90, render: (v?: string | null) => levelLabel(v) },
		{ title: "有效令牌", dataIndex: "activeTokenCount", width: 90 },
		{
			title: "IP 白名单",
			dataIndex: "ipCount",
			width: 100,
			render: (v: number) => (v > 0 ? `${v} 条` : <Text type="warning">未配置</Text>),
		},
		{ title: "今日调用", dataIndex: "todayCalls", width: 90 },
		actionColumn<ExternalAppListItem>(
			(record) => [
				{ key: "detail", label: "详情", onClick: () => setDetailId(record.id) },
				{
					key: "toggle",
					label: record.status === "ACTIVE" ? "停用" : "启用",
					danger: record.status === "ACTIVE",
					onClick: () => toggleStatus(record),
				},
			],
			{ width: 140 },
		),
	];

	const toolbar = (
		<Space wrap>
			<Input.Search
				allowClear
				placeholder="应用编码或名称"
				style={{ width: 220 }}
				onSearch={(value) => {
					setPage(0);
					setKeyword(value);
				}}
			/>
			<Select
				allowClear
				placeholder="全部状态"
				style={{ width: 120 }}
				value={status}
				options={[
					{ value: "ACTIVE", label: "启用" },
					{ value: "DISABLED", label: "停用" },
				]}
				onChange={(value) => {
					setPage(0);
					setStatus(value);
				}}
			/>
			<Button type="primary" onClick={() => setCreateOpen(true)}>
				新建外部应用
			</Button>
		</Space>
	);

	let body: ReactNode;
	if (state.phase === "error") {
		body = (
			<Alert
				type={state.error.kind === "forbidden" ? "warning" : "error"}
				showIcon
				message={state.error.kind === "unavailable" ? "数据服务暂不可用" : "外部应用加载失败"}
				description={state.error.message}
				action={
					state.error.kind === "forbidden" ? undefined : (
						<Button size="small" onClick={() => void load()}>
							重试
						</Button>
					)
				}
			/>
		);
	} else if (state.phase === "ready" && state.page.total === 0 && !keyword && !status) {
		body = (
			<Empty description="还没有外部应用。新建应用后发放令牌、授权接口并配置 IP 白名单，第三方系统即可调用主数据和数据接口。">
				<Button type="primary" onClick={() => setCreateOpen(true)}>
					新建外部应用
				</Button>
			</Empty>
		);
	} else {
		body = (
			<CompactTable
				rowKey={(record) => record.id}
				columns={columns}
				loading={state.phase === "loading"}
				dataSource={state.phase === "ready" ? state.page.items : []}
				locale={{ emptyText: "没有符合条件的外部应用" }}
				pagination={{
					current: page + 1,
					pageSize,
					total: state.phase === "ready" ? state.page.total : 0,
					onChange: (next, size) => {
						if (size !== pageSize) {
							setPageSize(size);
							setPage(0);
						} else {
							setPage(next - 1);
						}
					},
				}}
			/>
		);
	}

	return (
		<div className="space-y-4">
			<Card extra={toolbar} title="外部应用">
				{body}
			</Card>
			<CreateAppModal
				open={createOpen}
				onClose={() => setCreateOpen(false)}
				onCreated={(id) => {
					setCreateOpen(false);
					void load();
					setDetailId(id);
				}}
			/>
			<ExternalAppDetailDrawer appId={detailId} onClose={() => setDetailId(null)} onChanged={() => void load()} />
		</div>
	);
}

function CreateAppModal({
	open,
	onClose,
	onCreated,
}: {
	open: boolean;
	onClose: () => void;
	onCreated: (id: string) => void;
}) {
	const [form] = Form.useForm<AppCreateInput>();
	const [saving, setSaving] = useState(false);

	const submit = async () => {
		const values = await form.validateFields();
		setSaving(true);
		try {
			const created = await externalAppsApi.create({
				...values,
				appCode: values.appCode.trim(),
				appName: values.appName.trim(),
				qpsLimit: values.qpsLimit ?? null,
				maxLevel: values.maxLevel ?? null,
			});
			toast.success("外部应用已创建，下一步请发放令牌、授权接口并配置 IP 白名单");
			form.resetFields();
			onCreated(created.id);
		} catch (error) {
			toast.error((error as ExternalAppsApiError).message);
		} finally {
			setSaving(false);
		}
	};

	return (
		<Modal
			open={open}
			title="新建外部应用"
			onCancel={onClose}
			onOk={() => void submit()}
			confirmLoading={saving}
			destroyOnClose
			width={640}
		>
			<Form form={form} layout="vertical" preserve={false}>
				<Row gutter={16}>
					<Col span={12}>
						<Form.Item
							name="appCode"
							label="应用编码"
							tooltip="字母或数字开头，可含下划线和短横线，2～64 位，创建后不能修改"
							rules={[
								{ required: true, message: "请输入应用编码" },
								{ pattern: APP_CODE_PATTERN, message: "格式不正确：字母或数字开头，2～64 位" },
							]}
						>
							<Input placeholder="例如 oa" maxLength={64} />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item
							name="appName"
							label="应用名称"
							rules={[{ required: true, whitespace: true, message: "请输入应用名称" }]}
						>
							<Input placeholder="例如 办公系统" maxLength={128} />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item name="ownerUnit" label="所属单位">
							<Input maxLength={128} />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item name="contact" label="联系人">
							<Input maxLength={128} />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item name="qpsLimit" label="每秒调用上限">
							<InputNumber min={1} max={10000} precision={0} placeholder="不填表示不限制" style={{ width: "100%" }} />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item
							name="maxLevel"
							label="最高密级"
							tooltip="设置后，密级高于此级别的数据接口不能授权，调用时只返回不高于此级别的数据"
						>
							<Select allowClear placeholder="不填表示不限制" options={DATA_LEVEL_OPTIONS} />
						</Form.Item>
					</Col>
					<Col span={24}>
						<Form.Item name="remark" label="备注">
							<Input.TextArea rows={2} maxLength={500} />
						</Form.Item>
					</Col>
				</Row>
			</Form>
		</Modal>
	);
}
