import { useQuery } from "@tanstack/react-query";
import { Alert, Button, Input } from "antd";
import { isAxiosError } from "axios";
import { useMemo, useState } from "react";
import { Link } from "react-router";
import { getDomainTree } from "@/api/platformApi";
import { type CompactColumns, CompactTable } from "@/components/table";
import { useMenuRouteAccess } from "@/hooks/useMenuRouteAccess";
import { useActiveDept } from "@/store/contextStore";
import { useUserInfo } from "@/store/userStore";

interface DataDomainNode {
	id: string;
	name: string;
	code: string | null;
	children: DataDomainNode[];
}

type DataDomainRow = Pick<DataDomainNode, "id" | "name" | "code"> & { parentName?: string };

function flattenDomains(nodes: DataDomainNode[], parentName?: string): DataDomainRow[] {
	return nodes.flatMap(({ id, name, code, children }) => [
		{ id, name, code, parentName },
		...flattenDomains(children, name),
	]);
}

const displayText = (value?: string | null) => value?.trim() || "—";

const ASSET_DIRECTORY_ROUTE = "/catalog/search";

const domainColumns: CompactColumns<DataDomainRow> = [
	{ title: "数据域名称", dataIndex: "name", width: 200 },
	{ title: "数据域编码", dataIndex: "code", width: 140, render: displayText },
	{ title: "上级数据域", dataIndex: "parentName", width: 180, render: displayText },
];

const domainColumnsWithAssets: CompactColumns<DataDomainRow> = [
	...domainColumns,
	{
		title: "资产",
		key: "assets",
		width: 120,
		render: (_, { id, name }) => (
			<Link
				to={`${ASSET_DIRECTORY_ROUTE}?${new URLSearchParams({ view: "table", domain: id })}`}
				aria-label={`查看${name}的域内资产`}
				className="text-primary hover:underline"
			>
				查看域内资产
			</Link>
		),
	},
];

export function DataDomainsPanel() {
	const user = useUserInfo();
	const activeDept = useActiveDept();
	const canAccessRoute = useMenuRouteAccess();
	const canViewAssets = canAccessRoute(ASSET_DIRECTORY_ROUTE);
	const [keyword, setKeyword] = useState("");
	const query = useQuery({
		queryKey: ["master-data", user.id, activeDept, "domains"],
		queryFn: async () => {
			const tree = await getDomainTree();
			if (!Array.isArray(tree)) throw new Error("数据域目录返回格式不正确");
			return flattenDomains(tree as DataDomainNode[]);
		},
		gcTime: 0,
		retry: false,
	});
	const rows = useMemo(
		() =>
			(query.data ?? []).filter(
				(row) => row.name.toLowerCase().includes(keyword) || row.code?.toLowerCase().includes(keyword),
			),
		[query.data, keyword],
	);
	const forbidden = isAxiosError(query.error) && query.error.response?.status === 403;
	return (
		<div className="space-y-4">
			<Input.Search
				allowClear
				aria-label="搜索数据域"
				placeholder="按数据域名称或编码搜索"
				className="w-80 max-w-full"
				onSearch={(value) => setKeyword(value.trim().toLowerCase())}
			/>
			{query.isError ? (
				<Alert
					showIcon
					type={forbidden ? "warning" : "error"}
					message={forbidden ? "当前账号无权查看数据域，请联系管理员。" : "数据域加载失败，请重试。"}
					action={forbidden ? undefined : <Button onClick={() => void query.refetch()}>重试</Button>}
				/>
			) : (
				<CompactTable
					rowKey="id"
					columns={canViewAssets ? domainColumnsWithAssets : domainColumns}
					dataSource={rows}
					scroll={{ x: 640 }}
					loading={query.isFetching}
					pagination={{ defaultPageSize: 10 }}
					locale={{ emptyText: query.isPending ? null : "暂无符合条件的数据域" }}
				/>
			)}
		</div>
	);
}
