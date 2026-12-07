import { useQuery } from "@tanstack/react-query";
import { Empty, Select, Spin } from "antd";
import type { ReactNode } from "react";
import {
	type BusinessDomain,
	listMasterDataBusinessDomains,
	listMasterDataBusinessObjects,
} from "@/api/services/masterDataBusinessService";
import { useActiveDept } from "@/store/contextStore";
import { useUserInfo } from "@/store/userStore";
import { BusinessActionError } from "./BusinessActionError";

export const useMasterDataQueryKey = () => {
	const user = useUserInfo();
	const activeDept = useActiveDept();
	return ["master-data", user.id, activeDept] as const;
};

export const useBusinessDomains = (queryKey: readonly unknown[]) =>
	useQuery({
		queryKey: [...queryKey, "business-domains"],
		queryFn: ({ signal }) => listMasterDataBusinessDomains(signal),
		gcTime: 0,
		retry: false,
	});

export const useBusinessObjects = (queryKey: readonly unknown[], domainId?: string) =>
	useQuery({
		queryKey: [...queryKey, "business-objects", domainId],
		queryFn: ({ signal }) => listMasterDataBusinessObjects(domainId ?? "", signal),
		enabled: Boolean(domainId),
		gcTime: 0,
		retry: false,
	});

/** Renders the domain list state; `children` only runs once at least one domain is available. */
export function DomainsGate({
	domains,
	empty = "暂无可访问的业务数据域",
	children,
}: {
	domains: ReturnType<typeof useBusinessDomains>;
	empty?: string;
	children: (domains: BusinessDomain[]) => ReactNode;
}) {
	if (domains.isError) {
		return (
			<BusinessActionError error={domains.error} operation="业务数据域加载" onRetry={() => void domains.refetch()} />
		);
	}
	if (domains.isPending) return <Spin />;
	if (!domains.data.length) return <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={empty} />;
	return <>{children(domains.data)}</>;
}

export function DomainSelect({
	domains,
	value,
	onChange,
}: {
	domains: BusinessDomain[];
	value: string;
	onChange: (domainId: string) => void;
}) {
	const names = new Map<string, number>();
	for (const { name } of domains) names.set(name, (names.get(name) ?? 0) + 1);
	return (
		<Select
			aria-label="业务数据域"
			className="w-full min-w-40 sm:w-auto"
			value={value}
			showSearch
			optionFilterProp="label"
			options={domains.map(({ id, name, code }) => ({
				value: id,
				label: (names.get(name) ?? 0) > 1 ? `${name}（${code ?? id.slice(-8)}）` : name,
			}))}
			onChange={onChange}
		/>
	);
}
