import { useEffect, useMemo, useState } from "react";
import { Spin, Tree } from "antd";
import { getDomainTree } from "@/api/platformApi";
import type { ScreenListItem } from "../../api/analyticsApi";

export const UNASSIGNED_DOMAIN_KEY = "__UNASSIGNED__";

type DomainNode = {
	id?: string;
	name?: string;
	code?: string;
	children?: DomainNode[];
};

export type DomainTreeItem = {
	key: string;
	title: string;
	children?: DomainTreeItem[];
};

function flattenDomainNodes(nodes: DomainNode[], acc: Array<{ label: string; value: string }> = []) {
	nodes.forEach((node) => {
		const id = String(node.id || "").trim();
		const label = String(node.name || node.code || "").trim();
		if (id && label) {
			acc.push({ label, value: id });
		}
		if (Array.isArray(node.children) && node.children.length > 0) {
			flattenDomainNodes(node.children, acc);
		}
	});
	return acc;
}

function collectDomainIds(nodes: DomainNode[], targetId: string): string[] {
	for (const node of nodes) {
		const id = String(node.id || "").trim();
		if (id === targetId) {
			return flattenDomainNodes([node]).map((item) => item.value);
		}
		const children = Array.isArray(node.children) ? node.children : [];
		const childIds = collectDomainIds(children, targetId);
		if (childIds.length > 0) {
			return childIds;
		}
	}
	return [];
}

function buildDomainTreeNodes(nodes: DomainNode[]): DomainTreeItem[] {
	return nodes.map((node, index) => {
		const id = String(node.id || "").trim() || `fallback-domain-${index}`;
		return {
			key: id,
			title: String(node.name || node.code || "未命名主题域"),
			children: node.children?.length ? buildDomainTreeNodes(node.children) : undefined,
		};
	});
}

export function useScreenDomainCatalog(revision = 0) {
	const [domainTree, setDomainTree] = useState<DomainNode[]>([]);
	const [domainTreeLoading, setDomainTreeLoading] = useState(true);
	const [domainError, setDomainError] = useState(false);
	useEffect(() => {
		let cancelled = false;
		setDomainError(false);
		setDomainTreeLoading(true);
		getDomainTree()
			.then((resp: unknown) => {
				if (cancelled) return;
				const data = Array.isArray(resp) ? resp : (resp as { data?: unknown })?.data;
				if (!Array.isArray(data)) throw new Error("数据域接口未返回列表");
				setDomainTree(data);
			})
			.catch((err) => {
				console.error("Failed to load screen domain tree:", err);
				if (!cancelled) {
					setDomainError(true);
				}
			})
			.finally(() => {
				if (!cancelled) {
					setDomainTreeLoading(false);
				}
			});
		return () => {
			cancelled = true;
		};
	}, [revision]);

	const domainOptions = useMemo(() => flattenDomainNodes(domainTree), [domainTree]);
	const domainMap = useMemo(() => new Map(domainOptions.map((item) => [item.value, item.label])), [domainOptions]);
	const screenDomainTreeData = useMemo(
		() => [
			{
				key: "ALL",
				title: "全部大屏",
				children: [{ key: UNASSIGNED_DOMAIN_KEY, title: "未归类" }, ...buildDomainTreeNodes(domainTree)],
			},
		],
		[domainTree],
	);
	return { domainTree, domainTreeLoading, domainError, domainOptions, domainMap, screenDomainTreeData };
}

export function useScreenDomains(
	selectedDomain: string | undefined,
	setSelectedDomain: (domain: string | undefined) => void,
	revision = 0,
) {
	const { domainTree, domainTreeLoading, domainError, domainOptions, domainMap, screenDomainTreeData } =
		useScreenDomainCatalog(revision);
	const selectedDomainIds = useMemo(() => {
		if (!selectedDomain || selectedDomain === UNASSIGNED_DOMAIN_KEY) {
			return [];
		}
		return collectDomainIds(domainTree, selectedDomain);
	}, [domainTree, selectedDomain]);
	return useMemo(
		() => ({
			domainTreeLoading,
			domainError,
			selectedDomain,
			setSelectedDomain,
			domainOptions,
			screenDomainTreeData,
			domainMap,
			selectedDomainIds,
		}),
		[
			domainTreeLoading,
			domainError,
			selectedDomain,
			setSelectedDomain,
			domainOptions,
			screenDomainTreeData,
			domainMap,
			selectedDomainIds,
		],
	);
}

type Controls = ReturnType<typeof useScreenDomains>;

export function ScreenDomainSidebar({
	domainTreeLoading,
	domainError,
	selectedDomain,
	setSelectedDomain,
	screenDomainTreeData,
}: Controls) {
	return (
		<aside className="hidden w-[240px] flex-none rounded-lg border border-border-default bg-surface-card p-3 2xl:block">
			<div className="mb-3 text-sm font-semibold text-text-primary">数据域</div>
			{domainError && <div role="alert">数据域加载失败</div>}
			<Spin spinning={domainTreeLoading}>
				{!domainTreeLoading && (
					<Tree
						blockNode
						defaultExpandAll
						selectedKeys={[selectedDomain || "ALL"]}
						treeData={screenDomainTreeData}
						onSelect={(keys) => {
							const key = String(keys[0] || "ALL");
							setSelectedDomain(key === "ALL" || key.startsWith("fallback-domain-") ? undefined : key);
						}}
					/>
				)}
			</Spin>
		</aside>
	);
}

export function ScreenDomainSelect({ domainError, selectedDomain, setSelectedDomain, domainOptions }: Controls) {
	return (
		<label className="2xl:hidden">
			<span className="sr-only">数据域</span>
			<select
				className="border border-border-default rounded-lg px-2.5 py-2 bg-surface-card text-text-primary text-[13px]"
				data-testid="analytics-screen-domain-select"
				value={selectedDomain || "ALL"}
				onChange={(event) => {
					const next = event.target.value;
					setSelectedDomain(next === "ALL" ? undefined : next);
				}}
			>
				<option value="ALL">全部数据域</option>
				<option value={UNASSIGNED_DOMAIN_KEY}>未归类</option>
				{domainOptions.map((option) => (
					<option key={option.value} value={option.value}>
						{option.label}
					</option>
				))}
			</select>
			{domainError && <span role="alert">数据域加载失败</span>}
		</label>
	);
}

export function compareScreensByDisplayOrder(a: ScreenListItem, b: ScreenListItem): number {
	if (a.displayOrder != null || b.displayOrder != null) {
		if (a.displayOrder == null) return 1;
		if (b.displayOrder == null) return -1;
		if (a.displayOrder !== b.displayOrder) return a.displayOrder - b.displayOrder;
	} else {
		const byTime = (Date.parse(b.updatedAt || "") || 0) - (Date.parse(a.updatedAt || "") || 0);
		if (byTime) return byTime;
	}
	return String(a.id).localeCompare(String(b.id), "en", { numeric: true });
}

export function filterScreenList(
	screens: ScreenListItem[],
	{
		selectedDomain,
		selectedDomainIds,
		domainMap,
	}: Pick<Controls, "selectedDomain" | "selectedDomainIds" | "domainMap">,
	search: string,
	publishFilter: "all" | "published" | "draft",
) {
	const keyword = search.trim().toLowerCase();
	return screens
		.filter((screen) => {
			const id = screen.domainId?.trim();
			if (selectedDomain === UNASSIGNED_DOMAIN_KEY) {
				if (id && (domainMap.size === 0 || domainMap.has(id))) return false;
			} else if (
				selectedDomain &&
				!(id && (selectedDomainIds.length ? selectedDomainIds.includes(id) : id === selectedDomain))
			) {
				return false;
			}
			const published = Number(screen.publishedVersionNo ?? 0) > 0;
			if ((publishFilter === "published" && !published) || (publishFilter === "draft" && published)) return false;
			return !keyword || [screen.name, screen.description].some((value) => value?.toLowerCase().includes(keyword));
		})
		.sort(compareScreensByDisplayOrder);
}
