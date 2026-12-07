import { type UseQueryResult, useQuery } from "@tanstack/react-query";
import { Alert, Button, Card, Input, Tabs, Tag } from "antd";
import { isAxiosError } from "axios";
import { useMemo, useState } from "react";
import { useSearchParams } from "react-router";
import {
	listMasterDataOrganizations,
	listMasterDataPeople,
	type MasterDataOrganization,
	type MasterDataPerson,
} from "@/api/services/masterDataService";
import { PageHeader } from "@/components/page-header";
import { type CompactColumns, CompactTable } from "@/components/table";
import { useActiveDept } from "@/store/contextStore";
import { useUserInfo } from "@/store/userStore";
import { BusinessMasterDataWorkspace } from "./BusinessMasterDataWorkspace";
import { DataDomainsPanel } from "./DataDomainsPanel";
import { ErpSourcesPanel } from "./ErpSourcesPanel";

type OrganizationRow = MasterDataOrganization & { parentName?: string; children?: OrganizationRow[] };

const useMasterDataQueryKey = () => {
	const user = useUserInfo();
	const activeDept = useActiveDept();
	return ["master-data", user.id, activeDept] as const;
};

const displayText = (value: string | null | undefined) => value || "—";
const directoryStatus = (enabled: boolean) => (
	<Tag color={enabled ? "green" : "default"}>{enabled ? "启用" : "停用"}</Tag>
);

function DirectoryError({ error, name, onRetry }: { error: Error; name: string; onRetry: () => void }) {
	const forbidden = isAxiosError(error) && error.response?.status === 403;
	return (
		<Alert
			showIcon
			type={forbidden ? "warning" : "error"}
			message={forbidden ? `当前账号无权查看${name}，请联系管理员。` : `${name}加载失败，请重试。`}
			action={forbidden ? undefined : <Button onClick={onRetry}>重试</Button>}
		/>
	);
}

function organizationRows(organizations: MasterDataOrganization[], keyword: string): OrganizationRow[] {
	const organizationById = new Map(organizations.map((item) => [item.id, item]));
	const rows: OrganizationRow[] = organizations.map((item) => ({
		...item,
		parentName: item.parentId ? organizationById.get(item.parentId)?.name : undefined,
	}));
	if (keyword) {
		return rows.filter((row) => row.name.toLowerCase().includes(keyword) || row.code?.toLowerCase().includes(keyword));
	}
	const rowById = new Map(rows.map((row) => [row.id, row]));
	const roots: OrganizationRow[] = [];
	for (const row of rows) {
		const parent = row.parentId ? rowById.get(row.parentId) : undefined;
		if (parent) {
			parent.children ??= [];
			parent.children.push(row);
		} else {
			roots.push(row);
		}
	}
	return roots;
}

function OrganizationDirectory({
	query,
	onViewPeople,
}: {
	query: UseQueryResult<MasterDataOrganization[]>;
	onViewPeople: (organizationId: string) => void;
}) {
	const [keyword, setKeyword] = useState("");
	const rows = useMemo(() => organizationRows(query.data ?? [], keyword), [query.data, keyword]);
	const columns: CompactColumns<OrganizationRow> = [
		{ title: "组织名称", dataIndex: "name", width: 250 },
		{ title: "组织编码", dataIndex: "code", width: 140, render: displayText },
		{ title: "上级组织", dataIndex: "parentName", width: 190, render: displayText },
		{ title: "状态", dataIndex: "enabled", width: 90, render: directoryStatus },
		{
			title: "操作",
			key: "people",
			width: 100,
			render: (_, { id, name }) => (
				<Button type="link" size="small" aria-label={`查看${name}的人员`} onClick={() => onViewPeople(id)}>
					查看人员
				</Button>
			),
		},
	];
	return (
		<div className="space-y-4">
			<Input.Search
				allowClear
				aria-label="搜索组织"
				placeholder="按组织名称或编码搜索"
				className="w-80 max-w-full"
				onSearch={(value) => setKeyword(value.trim().toLowerCase())}
			/>
			{query.isError ? (
				<DirectoryError name="组织主数据" error={query.error} onRetry={() => void query.refetch()} />
			) : (
				<CompactTable
					rowKey="id"
					columns={columns}
					dataSource={rows}
					autoSort={false}
					scroll={{ x: 770 }}
					loading={query.isFetching}
					pagination={keyword ? { defaultPageSize: 10 } : false}
					locale={{ emptyText: query.isPending ? null : "暂无符合条件的组织" }}
				/>
			)}
		</div>
	);
}

const peopleColumns: CompactColumns<MasterDataPerson> = [
	{ title: "人员姓名", dataIndex: "name", width: 170, render: displayText },
	{ title: "人员编码", dataIndex: "personCode", width: 160 },
	{ title: "所属组织", dataIndex: "organizationName", width: 180, render: displayText },
	{ title: "组织编码", dataIndex: "deptCode", width: 140, render: displayText },
	{ title: "状态", dataIndex: "enabled", width: 90, render: directoryStatus },
];

function PeopleDirectory({
	orgId,
	organizationName,
	onClearOrganization,
}: {
	orgId?: string;
	organizationName?: string;
	onClearOrganization: () => void;
}) {
	const queryKey = useMasterDataQueryKey();
	const [keyword, setKeyword] = useState("");
	const [page, setPage] = useState(1);
	const [size, setSize] = useState(10);
	const query = useQuery({
		queryKey: [...queryKey, "people", keyword, orgId, page, size],
		queryFn: ({ signal }) =>
			listMasterDataPeople({ keyword: keyword || undefined, orgId, page: page - 1, size }, signal),
		gcTime: 0,
		retry: false,
	});
	return (
		<div className="space-y-4">
			<div className="flex flex-wrap items-center gap-3">
				<Input.Search
					allowClear
					aria-label="搜索人员"
					maxLength={128}
					placeholder="按人员姓名或编码搜索"
					className="w-80 max-w-full"
					onSearch={(value) => {
						setKeyword(value.trim());
						setPage(1);
					}}
				/>
				{orgId && (
					<div className="flex flex-wrap items-center gap-2">
						<Tag>{organizationName || "已按组织筛选"}</Tag>
						<Button size="small" onClick={onClearOrganization}>
							清除组织筛选
						</Button>
					</div>
				)}
			</div>
			{query.isError ? (
				<DirectoryError name="人员主数据" error={query.error} onRetry={() => void query.refetch()} />
			) : (
				<CompactTable
					rowKey="id"
					columns={peopleColumns}
					dataSource={query.data?.items ?? []}
					scroll={{ x: 740 }}
					loading={query.isFetching}
					pagination={{
						current: page,
						pageSize: size,
						total: query.data?.total ?? 0,
						onChange(nextPage, nextSize) {
							setPage(nextSize === size ? nextPage : 1);
							setSize(nextSize);
						},
					}}
					locale={{ emptyText: query.isPending ? null : "暂无符合条件的人员" }}
				/>
			)}
		</div>
	);
}

export default function MasterDataPage() {
	const [searchParams, setSearchParams] = useSearchParams();
	const queryKey = useMasterDataQueryKey();
	const requestedTab = searchParams.get("tab");
	const tab =
		requestedTab === "organizations" ||
		requestedTab === "people" ||
		requestedTab === "domains" ||
		requestedTab === "erp" ||
		requestedTab === "objects"
			? requestedTab
			: "records";
	const orgId = searchParams.get("orgId")?.trim() || undefined;
	const organizations = useQuery({
		queryKey: [...queryKey, "organizations"],
		queryFn: ({ signal }) => listMasterDataOrganizations(signal),
		enabled: tab === "organizations" || (tab === "people" && Boolean(orgId)),
		gcTime: 0,
		retry: false,
	});
	const organizationName = organizations.data?.find((organization) => organization.id === orgId)?.name;
	const viewPeople = (organizationId?: string) => {
		const next = new URLSearchParams(searchParams);
		next.set("tab", "people");
		if (organizationId) next.set("orgId", organizationId);
		else next.delete("orgId");
		setSearchParams(next);
	};
	return (
		<div className="space-y-4 p-4">
			<PageHeader title="主数据管理" />
			<Card className="min-w-0">
				<Tabs
					activeKey={tab}
					onChange={(key) => {
						const next = new URLSearchParams(searchParams);
						if (key === "records") next.delete("tab");
						else next.set("tab", key);
						setSearchParams(next);
					}}
					items={[
						{
							key: "records",
							label: "业务记录",
							children: tab === "records" && (
								<BusinessMasterDataWorkspace key={JSON.stringify(queryKey)} queryKey={queryKey} mode="records" />
							),
						},
						{
							key: "objects",
							label: "业务对象",
							children: tab === "objects" && (
								<BusinessMasterDataWorkspace key={JSON.stringify(queryKey)} queryKey={queryKey} mode="objects" />
							),
						},
						{
							key: "organizations",
							label: "组织机构",
							children: (
								<div className="space-y-3">
									<p className="m-0 text-sm text-gray-500">组织机构由管理后台维护。</p>
									<OrganizationDirectory query={organizations} onViewPeople={viewPeople} />
								</div>
							),
						},
						{
							key: "people",
							label: "人员目录",
							children: (
								<div className="space-y-3">
									<p className="m-0 text-sm text-gray-500">人员由管理后台维护。</p>
									<PeopleDirectory
										key={orgId}
										orgId={orgId}
										organizationName={organizationName}
										onClearOrganization={() => viewPeople()}
									/>
								</div>
							),
						},
						{ key: "domains", label: "数据域", children: <DataDomainsPanel /> },
						{ key: "erp", label: "ERP 来源", children: <ErpSourcesPanel /> },
					]}
				/>
			</Card>
		</div>
	);
}
