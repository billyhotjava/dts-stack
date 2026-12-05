import { Alert, Button, Card, Descriptions, Empty, Space, Spin, Tabs, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useEffect, useState } from "react";
import {
	type DataProductApi,
	type DataProductAssetMember,
	type DataProductDetail,
	type DataProductIndicatorMember,
	getDataProduct,
} from "@/api/platformApi";
import { CompactTable } from "@/components/table";
import {
	type ApiUsage,
	type ExternalAppsApiError,
	externalAppsApi,
} from "@/pages/services/external-apps/externalAppsApi";
import { useRouter } from "@/routes/hooks";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { formatDateTime } from "@/utils/format";
import { levelText, productStatusTag } from "./labels";

const { Text } = Typography;

type Props = {
	productId: string | null;
	/** Bumped by the page after an edit or status change so the drawer reloads. */
	version: number;
	deptName: (code?: string | null) => string;
	onClose: () => void;
};

export function DataProductDetailDrawer({ productId, version, deptName, onClose }: Props) {
	const [detail, setDetail] = useState<DataProductDetail | null>(null);
	const [failed, setFailed] = useState(false);

	// biome-ignore lint/correctness/useExhaustiveDependencies: a new version means the product changed and must be reloaded.
	useEffect(() => {
		if (!productId) return;
		let cancelled = false;
		setDetail(null);
		setFailed(false);
		getDataProduct(productId)
			.then((next) => {
				if (!cancelled) setDetail(next);
			})
			.catch(() => {
				if (!cancelled) setFailed(true);
			});
		return () => {
			cancelled = true;
		};
	}, [productId, version]);

	const product = detail?.product;
	if (productId == null) return null;
	return (
		<Card
			className="mt-4"
			data-testid="data-product-detail-panel"
			title={product ? `${product.name}${product.code ? `（${product.code}）` : ""}` : "数据产品详情"}
			extra={
				<Space>
					{product ? productStatusTag(product.status) : null}
					<Button onClick={onClose}>返回产品列表</Button>
				</Space>
			}
		>
			{failed ? (
				<Alert type="error" showIcon message="详情加载失败" />
			) : !detail || !product ? (
				<div className="flex justify-center py-12">
					<Spin />
				</div>
			) : (
				<Tabs
					items={[
						{
							key: "basic",
							label: "基本信息",
							children: (
								<Descriptions size="small" column={2} bordered>
									<Descriptions.Item label="产品编码">{product.code || "-"}</Descriptions.Item>
									<Descriptions.Item label="状态">{productStatusTag(product.status)}</Descriptions.Item>
									<Descriptions.Item label="负责部门">{deptName(product.ownerDept)}</Descriptions.Item>
									<Descriptions.Item label="产品密级">{levelText(product.classification)}</Descriptions.Item>
									<Descriptions.Item label="成员最高密级" span={1}>
										{detail.memberMaxLevel ? levelText(detail.memberMaxLevel) : "-"}
									</Descriptions.Item>
									<Descriptions.Item label="刷新 SLA">{product.freshnessSla || "-"}</Descriptions.Item>
									<Descriptions.Item label="成员">
										{`资产 ${detail.assets.length} 个，指标 ${detail.indicators.length} 个`}
									</Descriptions.Item>
									<Descriptions.Item label="更新时间">{formatDateTime(product.lastModifiedDate)}</Descriptions.Item>
									<Descriptions.Item label="描述" span={2}>
										{product.description || "-"}
									</Descriptions.Item>
								</Descriptions>
							),
						},
						{
							key: "members",
							label: `成员（${detail.assets.length + detail.indicators.length}）`,
							children: <MembersTab detail={detail} deptName={deptName} />,
						},
						{
							key: "apis",
							label: `对外接口（${detail.apis.length}）`,
							children: <ApisTab apis={detail.apis} />,
						},
					]}
				/>
			)}
		</Card>
	);
}

function MembersTab({ detail, deptName }: { detail: DataProductDetail; deptName: (code?: string | null) => string }) {
	const router = useRouter();
	const assetColumns: ColumnsType<DataProductAssetMember> = [
		{
			title: "资产名称",
			dataIndex: "name",
			render: (_, row) =>
				row.available ? (
					<Button type="link" size="small" className="px-0" onClick={() => router.push(`/catalog/datasets/${row.id}`)}>
						{row.name || row.id}
					</Button>
				) : (
					<Text type="secondary">已删除或无权查看的资产</Text>
				),
		},
		{ title: "分层", dataIndex: "warehouseLayer", width: 90, render: (v) => v || "-" },
		{ title: "密级", dataIndex: "classification", width: 90, render: (v) => levelText(v) },
		{ title: "负责部门", dataIndex: "ownerDept", width: 160, render: (v) => deptName(v) },
	];
	const indicatorColumns: ColumnsType<DataProductIndicatorMember> = [
		{
			title: "指标名称",
			dataIndex: "name",
			render: (v, row) => (row.available ? v || "-" : <Text type="secondary">已删除的指标</Text>),
		},
		{ title: "指标编码", dataIndex: "code", width: 180, render: (v) => v || "-" },
		{ title: "密级", dataIndex: "classification", width: 90, render: (v) => levelText(v) },
		{ title: "状态", dataIndex: "status", width: 100, render: (v) => (v ? statusLabel(v, v) : "-") },
	];
	return (
		<div className="space-y-4">
			<div>
				<div className="mb-2 text-sm font-medium">成员资产</div>
				<CompactTable
					rowKey={(row) => row.id}
					columns={assetColumns}
					dataSource={detail.assets}
					pagination={false}
					locale={{ emptyText: "未添加成员资产，发布前至少需要一个" }}
				/>
			</div>
			<div>
				<div className="mb-2 text-sm font-medium">核心指标</div>
				<CompactTable
					rowKey={(row) => row.id}
					columns={indicatorColumns}
					dataSource={detail.indicators}
					pagination={false}
					locale={{ emptyText: "未添加核心指标" }}
				/>
			</div>
		</div>
	);
}

type UsageState =
	| { phase: "loading" }
	| { phase: "ready"; days: number; byCode: Record<string, ApiUsage> }
	| { phase: "error"; error: ExternalAppsApiError };

/** Grants and calls come from dts-dataservice and are visible to institute-level administrators only. */
function ApisTab({ apis }: { apis: DataProductApi[] }) {
	const router = useRouter();
	const [usage, setUsage] = useState<UsageState>({ phase: "loading" });

	useEffect(() => {
		if (!apis.length) return;
		let cancelled = false;
		setUsage({ phase: "loading" });
		Promise.all(
			Array.from({ length: Math.ceil(apis.length / 100) }, (_, i) =>
				externalAppsApi.apiUsage(apis.slice(i * 100, (i + 1) * 100).map((api) => `data.${api.code}`)),
			),
		)
			.then((views) => {
				if (cancelled) return;
				setUsage({
					phase: "ready",
					days: views[0].days,
					byCode: Object.fromEntries(views.flatMap((view) => view.items).map((i) => [i.apiCode, i])),
				});
			})
			.catch((error: ExternalAppsApiError) => {
				if (!cancelled) setUsage({ phase: "error", error });
			});
		return () => {
			cancelled = true;
		};
	}, [apis]);

	if (!apis.length) {
		return (
			<Empty description="成员资产还没有数据 API">
				<Button onClick={() => router.push("/services/apis")}>去数据 API 管理</Button>
			</Empty>
		);
	}

	const usageOf = (api: DataProductApi) => (usage.phase === "ready" ? usage.byCode[`data.${api.code}`] : undefined);
	const columns: ColumnsType<DataProductApi> = [
		{
			title: "接口",
			dataIndex: "name",
			render: (_, api) => (
				<div>
					<div>
						{api.name}
						{api.sharedByProduct && <Tag color="blue">随产品授权</Tag>}
					</div>
					<Text type="secondary" className="text-xs">
						{api.code}
					</Text>
				</div>
			),
		},
		{ title: "状态", dataIndex: "status", width: 90, render: (v) => statusLabel(v, "-") },
		{ title: "密级", dataIndex: "classification", width: 80, render: (v) => levelText(v) },
		{
			title: "对外地址",
			dataIndex: "externalPath",
			render: (v: string, api) =>
				api.status === "PUBLISHED" ? (
					<Text code copyable>
						{v}
					</Text>
				) : (
					<Text type="secondary">发布后可调用</Text>
				),
		},
		{ title: "来源资产", dataIndex: "datasetName", width: 140, render: (v) => v || "-" },
		{
			title: "已授权应用",
			key: "apps",
			width: 180,
			render: (_, api) => {
				if (usage.phase !== "ready") return "-";
				const apps = usageOf(api)?.apps ?? [];
				return apps.length ? (
					<Space size={[4, 4]} wrap>
						{apps.map((app) => (
							<Tag key={app.id} color={app.status === "ACTIVE" ? "blue" : "default"}>
								{app.appName}
							</Tag>
						))}
					</Space>
				) : (
					<Text type="secondary">未授权</Text>
				);
			},
		},
		{
			title: usage.phase === "ready" ? `近 ${usage.days} 天调用` : "近期调用",
			key: "calls",
			width: 110,
			render: (_, api) => (usage.phase === "ready" ? (usageOf(api)?.calls ?? 0) : "-"),
		},
	];

	return (
		<div className="space-y-3">
			{usage.phase === "error" ? (
				<Alert
					type={usage.error.kind === "forbidden" ? "info" : "warning"}
					showIcon
					message={usage.error.kind === "forbidden" ? "授权和调用情况仅所级管理员可见" : "授权和调用情况暂时无法获取"}
					description={usage.error.kind === "forbidden" ? undefined : usage.error.message}
				/>
			) : null}
			<CompactTable rowKey={(api) => api.id} columns={columns} dataSource={apis} pagination={false} />
		</div>
	);
}
