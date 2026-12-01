import {
	Button,
	Card,
	Checkbox,
	Form,
	Input,
	Modal,
	Select,
	Space,
	Tag,
	Typography,
	message,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useState } from "react";
import apiClient from "@/api/apiClient";
import { actionColumn, CompactTable } from "@/components/table";
import { useUserInfo, useUserRoles } from "@/store/userStore";
import { formatTime } from "@/utils/textUtils";

type RequirementFeedbackItem = {
	id: string;
	title: string;
	category: string;
	description?: string | null;
	status: string;
	submitterLogin: string;
	submitterDept?: string | null;
	replyComment?: string | null;
	handledBy?: string | null;
	createdAt?: string;
	updatedAt?: string;
};

type CreateRequirementForm = {
	title: string;
	category: string;
	description?: string;
};

type HandleRequirementForm = {
	status: string;
	replyComment?: string;
};

const CATEGORY_OPTIONS = [
	{ label: "数据需求", value: "DATA_DEMAND" },
	{ label: "功能建议", value: "FEATURE" },
	{ label: "问题缺陷", value: "BUG" },
	{ label: "数据质量", value: "QUALITY" },
	{ label: "其他", value: "OTHER" },
];

const CATEGORY_META: Record<string, { label: string; color: string }> = {
	DATA_DEMAND: { label: "数据需求", color: "blue" },
	FEATURE: { label: "功能建议", color: "cyan" },
	BUG: { label: "问题缺陷", color: "red" },
	QUALITY: { label: "数据质量", color: "orange" },
	OTHER: { label: "其他", color: "default" },
};

const STATUS_OPTIONS = [
	{ label: "已提交", value: "SUBMITTED" },
	{ label: "处理中", value: "IN_PROGRESS" },
	{ label: "已解决", value: "RESOLVED" },
	{ label: "已驳回", value: "REJECTED" },
];

const HANDLE_STATUS_OPTIONS = [
	{ label: "处理中", value: "IN_PROGRESS" },
	{ label: "已解决", value: "RESOLVED" },
	{ label: "已驳回", value: "REJECTED" },
];

const STATUS_META: Record<string, { label: string; color: string }> = {
	SUBMITTED: { label: "已提交", color: "default" },
	IN_PROGRESS: { label: "处理中", color: "processing" },
	RESOLVED: { label: "已解决", color: "success" },
	REJECTED: { label: "已驳回", color: "error" },
};

const MAINTAINER_ROLES = new Set([
	"ROLE_ADMIN",
	"ADMIN",
	"ROLE_OP_ADMIN",
	"OP_ADMIN",
	"OPADMIN",
	"ROLE_INST_DATA_OWNER",
	"INST_DATA_OWNER",
	"ROLE_DEPT_DATA_OWNER",
	"DEPT_DATA_OWNER",
	"ROLE_INST_LEADER",
	"INST_LEADER",
	"ROLE_DEPT_LEADER",
	"DEPT_LEADER",
]);

export function RequirementFeedbackPanel() {
	const userInfo = useUserInfo();
	const rawRoles = useUserRoles();

	const currentLogin = useMemo(() => {
		const bag = (userInfo || {}) as Record<string, unknown>;
		const candidate = userInfo?.username || bag.preferredUsername || bag.preferred_username || "";
		return String(candidate).trim().toLowerCase();
	}, [userInfo]);

	const isMaintainer = useMemo(() => {
		if (currentLogin === "opadmin") return true;
		const list = Array.isArray(rawRoles) ? rawRoles : [];
		return list.some((role) => MAINTAINER_ROLES.has(String(role || "").trim().toUpperCase()));
	}, [currentLogin, rawRoles]);

	const [items, setItems] = useState<RequirementFeedbackItem[]>([]);
	const [loading, setLoading] = useState(false);
	const [mineOnly, setMineOnly] = useState(false);
	const [statusFilter, setStatusFilter] = useState<string | undefined>(undefined);
	const [categoryFilter, setCategoryFilter] = useState<string | undefined>(undefined);
	const [keywordInput, setKeywordInput] = useState("");
	const [keyword, setKeyword] = useState("");

	const [createModalOpen, setCreateModalOpen] = useState(false);
	const [creating, setCreating] = useState(false);
	const [createForm] = Form.useForm<CreateRequirementForm>();

	const [handleTarget, setHandleTarget] = useState<RequirementFeedbackItem | null>(null);
	const [handling, setHandling] = useState(false);
	const [handleForm] = Form.useForm<HandleRequirementForm>();

	const loadItems = useCallback(async () => {
		setLoading(true);
		try {
			const list = await apiClient.get<RequirementFeedbackItem[]>({
				url: "/workbench/requirements",
				params: {
					mineOnly: isMaintainer ? mineOnly : true,
					status: statusFilter || undefined,
					category: categoryFilter || undefined,
					keyword: keyword.trim() || undefined,
					limit: 50,
				},
				_skipErrorToast: true,
			} as any);
			setItems(Array.isArray(list) ? list : []);
		} catch {
			setItems([]);
		} finally {
			setLoading(false);
		}
	}, [categoryFilter, isMaintainer, keyword, mineOnly, statusFilter]);

	useEffect(() => {
		void loadItems();
	}, [loadItems]);

	const handleCreate = async () => {
		try {
			const values = await createForm.validateFields();
			setCreating(true);
			await apiClient.post<RequirementFeedbackItem>({
				url: "/workbench/requirements",
				data: {
					title: values.title.trim(),
					category: values.category,
					description: values.description?.trim() || undefined,
				},
			});
			message.success("需求反馈已提交");
			setCreateModalOpen(false);
			createForm.resetFields();
			void loadItems();
		} catch {
			// validation error or handled by interceptor
		} finally {
			setCreating(false);
		}
	};

	const openHandleModal = useCallback(
		(record: RequirementFeedbackItem) => {
			setHandleTarget(record);
			const nextDefaultStatus =
				record.status === "RESOLVED" || record.status === "REJECTED" ? record.status : "IN_PROGRESS";
			handleForm.setFieldsValue({
				status: nextDefaultStatus,
				replyComment: record.replyComment || "",
			});
		},
		[handleForm],
	);

	const handleSubmitReply = async () => {
		if (!handleTarget) return;
		try {
			const values = await handleForm.validateFields();
			setHandling(true);
			await apiClient.post<RequirementFeedbackItem>({
				url: `/workbench/requirements/${encodeURIComponent(handleTarget.id)}/status`,
				data: {
					status: values.status,
					replyComment: values.replyComment?.trim() || undefined,
				},
			});
			message.success("处理状态与回复已更新");
			setHandleTarget(null);
			handleForm.resetFields();
			void loadItems();
		} catch {
			// validation error or handled by interceptor
		} finally {
			setHandling(false);
		}
	};

	const handleDelete = useCallback(
		async (record: RequirementFeedbackItem) => {
			try {
				await apiClient.delete<boolean>({
					url: `/workbench/requirements/${encodeURIComponent(record.id)}`,
				});
				message.success("需求反馈已删除");
				void loadItems();
			} catch {
				// handled by interceptor
			}
		},
		[loadItems],
	);

	const columns: ColumnsType<RequirementFeedbackItem> = useMemo(
		() => [
			{
				title: "需求标题",
				dataIndex: "title",
				width: 240,
				render: (v, record) => (
					<div>
						<div className="font-medium">{v}</div>
						{record.description ? (
							<Typography.Text type="secondary" style={{ fontSize: 12 }}>
								{record.description}
							</Typography.Text>
						) : null}
					</div>
				),
			},
			{
				title: "分类",
				dataIndex: "category",
				width: 110,
				render: (v: string) => {
					const meta = CATEGORY_META[String(v || "").toUpperCase()] ?? { label: v || "其他", color: "default" };
					return <Tag color={meta.color}>{meta.label}</Tag>;
				},
			},
			{
				title: "状态",
				dataIndex: "status",
				width: 100,
				render: (v: string) => {
					const meta = STATUS_META[String(v || "").toUpperCase()] ?? { label: v || "-", color: "default" };
					return <Tag color={meta.color}>{meta.label}</Tag>;
				},
			},
			{
				title: "提交人",
				dataIndex: "submitterLogin",
				width: 130,
				render: (v, record) => (
					<span>
						{v || "-"}
						{record.submitterDept ? (
							<Typography.Text type="secondary" style={{ fontSize: 12 }}>
								{" "}
								({record.submitterDept})
							</Typography.Text>
						) : null}
					</span>
				),
			},
			{
				title: "处理回复",
				dataIndex: "replyComment",
				render: (v, record) =>
					v || record.handledBy ? (
						<div>
							<div>{v || "-"}</div>
							{record.handledBy ? (
								<Typography.Text type="secondary" style={{ fontSize: 12 }}>
									处理人：{record.handledBy}
								</Typography.Text>
							) : null}
						</div>
					) : (
						<Typography.Text type="secondary">待处理</Typography.Text>
					),
			},
			{
				title: "更新时间",
				dataIndex: "updatedAt",
				width: 170,
				render: (v) => formatTime(v),
			},
			actionColumn<RequirementFeedbackItem>(
				(record) => {
					const isOwner = Boolean(currentLogin && record.submitterLogin?.toLowerCase() === currentLogin);
					return [
						{
							key: "handle",
							label: "处理回复",
							hidden: !isMaintainer,
							onClick: () => openHandleModal(record),
						},
						{
							key: "delete",
							label: "删除",
							danger: true,
							hidden: !(isMaintainer || isOwner),
							confirm: `确认删除需求「${record.title}」？`,
							onClick: () => void handleDelete(record),
						},
					];
				},
				{ width: 160, fixed: false },
			),
		],
		[currentLogin, handleDelete, isMaintainer, openHandleModal],
	);

	return (
		<div style={{ padding: "0 16px 16px" }}>
			<Card
				size="small"
				title="需求反馈"
				data-testid="workbench-requirement-feedback-card"
				extra={
					<Space wrap>
						<Button size="small" loading={loading} onClick={() => void loadItems()}>
							刷新
						</Button>
						<Button
							type="primary"
							size="small"
							data-testid="workbench-requirement-submit-btn"
							onClick={() => {
								createForm.setFieldsValue({ category: "DATA_DEMAND" });
								setCreateModalOpen(true);
							}}
						>
							提交需求
						</Button>
					</Space>
				}
			>
				<div className="mb-3 flex flex-wrap items-center gap-2">
					<Select
						allowClear
						size="small"
						placeholder="按状态筛选"
						style={{ width: 130 }}
						value={statusFilter}
						options={STATUS_OPTIONS}
						onChange={(val) => setStatusFilter(val || undefined)}
					/>
					<Select
						allowClear
						size="small"
						placeholder="按分类筛选"
						style={{ width: 130 }}
						value={categoryFilter}
						options={CATEGORY_OPTIONS}
						onChange={(val) => setCategoryFilter(val || undefined)}
					/>
					<Input.Search
						size="small"
						allowClear
						placeholder="搜索标题或说明"
						style={{ width: 220 }}
						value={keywordInput}
						onChange={(event) => {
							setKeywordInput(event.target.value);
							if (!event.target.value) setKeyword("");
						}}
						onSearch={(val) => setKeyword(val)}
					/>
					{isMaintainer ? (
						<Checkbox checked={mineOnly} onChange={(event) => setMineOnly(event.target.checked)}>
							仅看我提交的
						</Checkbox>
					) : null}
				</div>

				<CompactTable<RequirementFeedbackItem>
					size="small"
					rowKey="id"
					columns={columns}
					dataSource={items}
					loading={loading}
					pagination={{ pageSize: 5, hideOnSinglePage: true }}
					scroll={{ x: 960 }}
				/>
			</Card>

			<Modal
				title="提交需求反馈"
				open={createModalOpen}
				onCancel={() => {
					setCreateModalOpen(false);
					createForm.resetFields();
				}}
				onOk={() => void handleCreate()}
				confirmLoading={creating}
				okText="提交"
				cancelText="取消"
				destroyOnClose
			>
				<Form form={createForm} layout="vertical">
					<Form.Item name="title" label="需求标题" rules={[{ required: true, message: "请输入需求标题" }]}>
						<Input placeholder="简明描述您的需求或问题" maxLength={200} />
					</Form.Item>
					<Form.Item name="category" label="需求分类" rules={[{ required: true, message: "请选择需求分类" }]}>
						<Select options={CATEGORY_OPTIONS} />
					</Form.Item>
					<Form.Item name="description" label="详细说明">
						<Input.TextArea rows={4} placeholder="补充业务背景、涉及的数据表或期望效果（可选）" maxLength={2000} />
					</Form.Item>
				</Form>
			</Modal>

			<Modal
				title="处理需求反馈"
				open={handleTarget !== null}
				onCancel={() => {
					setHandleTarget(null);
					handleForm.resetFields();
				}}
				onOk={() => void handleSubmitReply()}
				confirmLoading={handling}
				okText="保存处理结果"
				cancelText="取消"
				destroyOnClose
			>
				{handleTarget ? (
					<div className="mb-4 rounded-md bg-muted/40 p-3 text-sm">
						<div className="font-medium">{handleTarget.title}</div>
						{handleTarget.description ? (
							<Typography.Paragraph type="secondary" style={{ marginBottom: 0, marginTop: 4 }}>
								{handleTarget.description}
							</Typography.Paragraph>
						) : null}
					</div>
				) : null}
				<Form form={handleForm} layout="vertical">
					<Form.Item name="status" label="处理状态" rules={[{ required: true, message: "请选择处理状态" }]}>
						<Select options={HANDLE_STATUS_OPTIONS} />
					</Form.Item>
					<Form.Item name="replyComment" label="处理回复">
						<Input.TextArea rows={3} placeholder="填写进展说明、解决方案或驳回原因" maxLength={1000} />
					</Form.Item>
				</Form>
			</Modal>
		</div>
	);
}

export default RequirementFeedbackPanel;
