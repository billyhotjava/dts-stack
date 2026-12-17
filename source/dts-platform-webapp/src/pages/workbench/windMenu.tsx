import {
	Activity,
	Blocks,
	ChartNoAxesCombined,
	Database,
	FlaskConical,
	House,
	PanelsTopLeft,
	Wind,
	Wrench,
} from "lucide-react";
import type { MenuTree } from "#/entity";
import type { NavItemDataProps, NavProps } from "@/components/nav/types";
import { parseMenuMetadata, resolveMenuPath } from "@/utils/menuTree";
import { windLayout, windPath } from "./windNavigation";

const icons = {
	workbench: House,
	design: Wind,
	test: FlaskConical,
	operation: Activity,
	models: Blocks,
	consumption: ChartNoAxesCombined,
	data: Database,
	studio: Wrench,
};
type Item = NavItemDataProps;
// Only regroup the role-filtered tree. Missing or custom roots must never be synthesized or discarded.
export function windMenu(menus: MenuTree[], groups: NavProps["data"]): NavProps["data"] {
	const layout = windLayout(menus);
	const remaining = new Set(groups.flatMap((group) => group.items));
	if (!layout.length || ![...remaining].some((root) => root.children?.some((page) => page.path === "/workbench")))
		return groups;
	const roots = new Map<string, Item>();
	for (const node of menus) {
		const meta = parseMenuMetadata(node.metadata);
		const item = [...remaining].find((root) => root.path === resolveMenuPath(node, meta));
		if (item && meta?.key) roots.set(meta.key, item);
	}
	const result: Item[] = [];
	for (const group of layout) {
		const Icon = icons[group.key as keyof typeof icons] ?? PanelsTopLeft;
		const icon = <Icon size={20} aria-hidden />;
		if ("views" in group) {
			const children = Object.entries(group.views).map(([view, title]) => ({ title, path: windPath(group.key, view) }));
			result.push({ title: group.title, path: windPath(group.key), icon, children });
			continue;
		}
		const items = group.sections.flatMap((key) => {
			const root = roots.get(key);
			return root && remaining.delete(root) ? [root] : [];
		});
		if (!items.length) continue;
		if (group.key === "data") {
			result.push({ title: group.title ?? items[0].title, path: "/wind-data", icon, children: items });
		} else if (group.key === "consumption") {
			result.push({
				title: group.title ?? items[0].title,
				path: "/wind-services",
				icon,
				children: items.flatMap((item) => item.children ?? [item]),
			});
		} else {
			const root = items[0];
			result.push({
				...root,
				icon,
				title: group.key === "studio" && root.title === "数据开发与运维" ? (group.title ?? items[0].title) : root.title,
			});
		}
	}
	return [...result, ...remaining].map((item) => ({ items: [item] }));
}
