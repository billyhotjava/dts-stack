import { Tree } from "antd";
import { useMemo, useState } from "react";
import type { ScreenListItem } from "../../api/analyticsApi";
import { ClassificationTag } from "./components/ClassificationTag";
import {
	compareScreensByDisplayOrder,
	UNASSIGNED_DOMAIN_KEY,
	type DomainTreeItem,
	type useScreenDomainCatalog,
} from "./screenDomains";

type Catalog = ReturnType<typeof useScreenDomainCatalog>;
type Item = { key: string; title: string; screen?: ScreenListItem; children?: Item[] };

export function PortalScreenTree({
	catalog,
	screens,
	keyword,
	selectedId,
	onSelect,
}: {
	catalog: Catalog;
	screens: ScreenListItem[];
	keyword: string;
	selectedId?: string;
	onSelect: (id: string) => void;
}) {
	const [collapsed, setCollapsed] = useState<string[]>([]);
	const { screenDomainTreeData, domainMap } = catalog;
	const { nodes, branches } = useMemo(() => {
		const byDomain = new Map<string, ScreenListItem[]>();
		const query = keyword.trim().toLowerCase();
		for (const screen of [...screens].sort(compareScreensByDisplayOrder)) {
			if (query && ![screen.name, screen.description].some((text) => text?.toLowerCase().includes(query))) continue;
			const id = screen.domainId?.trim();
			const key = id && domainMap.has(id) ? id : UNASSIGNED_DOMAIN_KEY;
			const bucket = byDomain.get(key);
			if (bucket) bucket.push(screen);
			else byDomain.set(key, [screen]);
		}
		const branches: string[] = [];
		function makeDomain(domain: DomainTreeItem): Item[] {
			const children = (domain.children ?? []).flatMap(makeDomain);
			for (const screen of byDomain.get(domain.key) ?? []) {
				children.push({ key: `screen:${screen.id}`, title: screen.name || "未命名大屏", screen });
			}
			if (query && !children.length) return [];
			const key = `domain:${domain.key}`;
			if (children.length) branches.push(key);
			return [{ key, title: domain.title, children }];
		}
		return { nodes: screenDomainTreeData.flatMap(makeDomain), branches };
	}, [screens, keyword, domainMap, screenDomainTreeData]);

	const toggle = (key: string) =>
		setCollapsed((keys) => (keys.includes(key) ? keys.filter((item) => item !== key) : [...keys, key]));
	if (!nodes.length) return <p className="text-sm text-text-secondary">未找到匹配的大屏</p>;
	return (
		<Tree<Item>
			blockNode
			treeData={nodes}
			selectedKeys={selectedId ? [`screen:${selectedId}`] : []}
			expandedKeys={branches.filter((key) => !collapsed.includes(key))}
			onExpand={(_, { node }) => toggle(node.key)}
			onSelect={(_, { node }) => {
				if (node.screen) onSelect(String(node.screen.id));
				else if (node.children?.length) toggle(node.key);
			}}
			titleRender={(node) =>
				node.screen ? (
					<span className="flex min-w-0 items-center gap-2 py-0.5">
						<span title={node.title} className="min-w-0 break-words">
							{node.title}
						</span>
						<ClassificationTag value={node.screen.classification} size="small" />
					</span>
				) : (
					node.title
				)
			}
		/>
	);
}
