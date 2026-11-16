import { useEffect, useMemo, useState } from "react";
import { toast } from "sonner";
import { Button, Card, Modal, Tabs, Tag, Typography } from "antd";
import { actionColumn, CompactTable } from "@/components/table";
import type { ColumnsType } from "antd/es/table";
import {} from "@ant-design/icons";
import { PageHeader } from "@/components/page-header";
import { writeTextToClipboard } from "@/utils/clipboard";
import { createToken, deleteToken, listMyTokens } from "@/api/platformApi";
import { useUserRoles } from "@/store/userStore";
import { ExternalAppsPanel } from "./external-apps/ExternalAppsPanel";
import { hasOpAdminRole } from "./external-apps/labels";

const { Text } = Typography;

type TokenInfo = {
	id: string;
	tokenHint?: string;
	scope?: string;
	expiresAt?: string;
	revoked?: boolean;
	createdAt?: string;
};

const formatDate = (value?: string) => {
	if (!value) return "-";
	const date = new Date(value);
	return Number.isNaN(date.valueOf()) ? value : date.toLocaleString();
};

export default function Page() {
	const roles = useUserRoles();
	const isOpAdmin = useMemo(() => hasOpAdminRole(roles as unknown[]), [roles]);
	const [activeTab, setActiveTab] = useState("mine");
	const [tokens, setTokens] = useState<TokenInfo[]>([]);
	const [loading, setLoading] = useState(false);
	const [tokenModal, setTokenModal] = useState<{ open: boolean; token?: string }>({ open: false });

	const loadTokens = async () => {
		setLoading(true);
		try {
			const list = await listMyTokens();
			setTokens(Array.isArray(list) ? (list as TokenInfo[]) : []);
		} catch {
			// global interceptor handles the error toast
		} finally {
			setLoading(false);
		}
	};

	useEffect(() => {
		void loadTokens();
	}, []);

	const handleCreate = async () => {
		try {
			const resp: any = await createToken();
			setTokenModal({ open: true, token: resp?.token });
			toast.success("令牌已创建");
			await loadTokens();
		} catch {
			// global interceptor handles the error toast
		}
	};

	const handleDelete = async (id?: string) => {
		if (!id) return;
		try {
			await deleteToken(id);
			toast.success("令牌已撤销");
			await loadTokens();
		} catch {
			// global interceptor handles the error toast
		}
	};

	const copyToken = async () => {
		if (!tokenModal.token) return;
		const copied = await writeTextToClipboard(tokenModal.token);
		if (copied) {
			toast.success("令牌已复制");
		} else {
			toast.error("复制失败，请手动复制令牌");
		}
	};

	const columns: ColumnsType<TokenInfo> = [
		{ title: "令牌提示", dataIndex: "tokenHint", render: (v) => v || "-" },
		{ title: "作用域", dataIndex: "scope", width: 140, render: (v) => v || "当前用户" },
		{
			title: "创建时间",
			dataIndex: "createdAt",
			render: (v) => formatDate(v),
			sorter: (a, b) => {
				const ta = a.createdAt ? new Date(a.createdAt as any).getTime() : 0;
				const tb = b.createdAt ? new Date(b.createdAt as any).getTime() : 0;
				return ta - tb;
			},
		},
		{
			title: "有效期",
			dataIndex: "expiresAt",
			render: (v) => formatDate(v),
			sorter: (a, b) => {
				const ta = a.expiresAt ? new Date(a.expiresAt as any).getTime() : 0;
				const tb = b.expiresAt ? new Date(b.expiresAt as any).getTime() : 0;
				return ta - tb;
			},
		},
		{
			title: "状态",
			dataIndex: "revoked",
			render: (v) => <Tag color={v ? "default" : "green"}>{v ? "已撤销" : "有效"}</Tag>,
		},
		actionColumn<TokenInfo>(
			(record) => [
				{
					key: "audit",
					label: "查看审计",
					disabled: true,
					tooltip: "审计流水接口尚未接入，先通过令牌创建时间和状态追溯",
				},
				{ key: "revoke", label: "撤销", danger: true, onClick: () => handleDelete(record.id) },
			],
			{ width: 180 },
		),
	];

	return (
		<div className="space-y-6">
			<PageHeader
				title="数据服务中心 / 共享交换"
				actions={
					activeTab === "mine" ? (
						<Button type="primary" onClick={handleCreate}>
							生成令牌
						</Button>
					) : null
				}
			/>
			<Tabs
				activeKey={activeTab}
				onChange={setActiveTab}
				items={[
					{
						key: "mine",
						label: "我的令牌",
						children: (
							<Card>
								<CompactTable rowKey={(record) => record.id} columns={columns} dataSource={tokens} loading={loading} />
							</Card>
						),
					},
					...(isOpAdmin
						? [{ key: "external-apps", label: "外部应用", children: <ExternalAppsPanel /> }]
						: []),
				]}
			/>

			<Modal
				open={tokenModal.open}
				onCancel={() => setTokenModal({ open: false })}
				footer={null}
				title="新令牌"
				destroyOnClose
			>
				<Text>该令牌只展示一次，关闭后无法再次查看：</Text>
				<pre className="mt-3 whitespace-pre-wrap rounded bg-muted p-3 text-xs">{tokenModal.token || "-"}</pre>
				<Button className="mt-3" type="primary" onClick={copyToken}>
					复制令牌
				</Button>
			</Modal>
		</div>
	);
}
