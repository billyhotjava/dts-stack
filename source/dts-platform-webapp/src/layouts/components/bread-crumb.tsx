import { ChevronDown } from "lucide-react";
import * as React from "react";
import { useCallback, useMemo } from "react";
import { Link, useLocation, useMatches } from "react-router";
import type { NavItemDataProps } from "@/components/nav";
import { useFilteredNavData } from "@/layouts/dashboard/nav";
import useLocale from "@/locales/use-locale";
import { dataArchitecturePath, resolveDataArchitectureView } from "@/pages/data-architecture/navigation";
import { workbenchPath } from "@/pages/workbench/windNavigation";
import {
	Breadcrumb,
	BreadcrumbEllipsis,
	BreadcrumbItem,
	BreadcrumbLink,
	BreadcrumbList,
	BreadcrumbPage,
	BreadcrumbSeparator,
} from "@/ui/breadcrumb";
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger } from "@/ui/dropdown-menu";
import { EQUIVALENT_MENU_ROUTES, OPS_MENUS } from "@/utils/menuRouteAccess";

interface BreadCrumbProps {
	maxItems?: number;
}

type NavItem = Pick<NavItemDataProps, "path" | "title"> & {
	children?: NavItem[];
};

const firstPage = (item: NavItem): string => (item.children?.length ? firstPage(item.children[0]) : item.path);

interface BreadcrumbItemData {
	key: string;
	label: string;
	items: Array<{
		key: string;
		label: string;
	}>;
}

const INTERNAL_BREADCRUMB_PARENTS: Record<string, { hosts: string[]; label: string }> = {
	"/ops/logs": {
		hosts: ["/ops/instances", ...OPS_MENUS.filter((path) => path !== "/ops/instances")],
		label: "日志查看",
	},
	"/ops/events": {
		hosts: OPS_MENUS,
		label: "事件观测",
	},
	"/ops/audit-evidence": {
		hosts: OPS_MENUS,
		label: "审计证据链",
	},
	"/ops/release-governance": {
		hosts: OPS_MENUS,
		label: "发布治理",
	},
	"/governance/standards/elements": {
		hosts: ["/governance"],
		label: "字段标准",
	},
	"/governance/standards/glossary": {
		hosts: ["/governance"],
		label: "业务术语",
	},
	"/governance/standards/reference": {
		hosts: ["/governance"],
		label: "公共码表",
	},
	"/governance/standards/units": {
		hosts: ["/governance"],
		label: "计量单位",
	},
};

export default function BreadCrumb({ maxItems = 3 }: BreadCrumbProps) {
	const { t } = useLocale();
	const matches = useMatches();
	const location = useLocation();
	const navData = useFilteredNavData();

	const findPathInNavData = useCallback((path: string, items: NavItem[]): NavItem[] => {
		for (const item of items) {
			if (item.path === path) {
				return [item];
			}
			if (item.children) {
				const found = findPathInNavData(path, item.children);
				if (found.length > 0) {
					return [item, ...found];
				}
			}
		}
		return [];
	}, []);

	const breadCrumbs = useMemo(() => {
		const paths = matches.filter((item) => item.pathname !== "/").map((item) => item.pathname);

		// Use the deepest matched path and show its full nav tree path
		const deepestPath =
			location.pathname === "/workbench" && new URLSearchParams(location.search).has("center")
				? workbenchPath(location.search)
				: location.pathname.replace(/\/$/, "") === "/data-architecture"
					? dataArchitecturePath(resolveDataArchitectureView(new URLSearchParams(location.search).get("view")))
					: paths[paths.length - 1];
		if (!deepestPath) return [];

		const navItems = navData.flatMap((section) => section.items);
		const normalizedDeepestPath = deepestPath.replace(/\/$/, "") || "/";
		let pathItems = findPathInNavData(deepestPath, navItems);
		// 兼容重定向的等效菜单路径（如 /governance/standards/elements -> /data-modeling/standards/fields），还原真实菜单轨迹
		if (pathItems.length === 0) {
			const equivalentPath = EQUIVALENT_MENU_ROUTES[normalizedDeepestPath];
			if (equivalentPath) {
				pathItems = findPathInNavData(equivalentPath, navItems);
			}
		}
		// 无独立菜单的站内下钻页（如 /ops/logs）按托管父菜单补齐面包屑归属，避免顶部空白
		let detailLeaf: BreadcrumbItemData | null = null;
		if (pathItems.length === 0) {
			const internalParent = INTERNAL_BREADCRUMB_PARENTS[normalizedDeepestPath];
			if (internalParent) {
				for (const hostPath of internalParent.hosts) {
					pathItems = findPathInNavData(hostPath, navItems);
					if (pathItems.length > 0) {
						detailLeaf = { key: normalizedDeepestPath, label: internalParent.label, items: [] };
						break;
					}
				}
			}
		}
		// 详情页（如 /foundation/connections/:id）不在菜单中：回退到最近的菜单祖先，再追加"详情"，避免面包屑空白
		if (pathItems.length === 0) {
			const segments = deepestPath.split("/").filter(Boolean);
			for (let length = segments.length - 1; length > 0 && pathItems.length === 0; length--) {
				pathItems = findPathInNavData(`/${segments.slice(0, length).join("/")}`, navItems);
			}
			if (pathItems.length > 0) detailLeaf = { key: deepestPath, label: "详情", items: [] };
		}

		if (pathItems.length === 0) return [];

		const crumbs: BreadcrumbItemData[] = pathItems.map((item) => {
			const children =
				item.children?.map((child) => ({
					key: firstPage(child),
					label: t(child.title),
				})) ?? [];

			return {
				key: item.path,
				label: t(item.title),
				items: children,
			};
		});
		return detailLeaf ? [...crumbs, detailLeaf] : crumbs;
	}, [matches, location.pathname, location.search, t, findPathInNavData, navData]);

	const renderBreadcrumbItem = (item: BreadcrumbItemData, isLast: boolean) => {
		const hasItems = item.items && item.items.length > 0;

		if (hasItems) {
			return (
				<BreadcrumbItem>
					<DropdownMenu>
						<DropdownMenuTrigger className="flex items-center gap-1">
							{item.label}
							<ChevronDown className="h-4 w-4" />
						</DropdownMenuTrigger>
						<DropdownMenuContent align="start">
							{item.items.map((subItem) => (
								<DropdownMenuItem key={subItem.key} asChild>
									<Link to={subItem.key}>{subItem.label}</Link>
								</DropdownMenuItem>
							))}
						</DropdownMenuContent>
					</DropdownMenu>
				</BreadcrumbItem>
			);
		}

		return (
			<BreadcrumbItem>
				{isLast ? (
					<BreadcrumbPage>{item.label}</BreadcrumbPage>
				) : (
					<BreadcrumbLink asChild>
						<Link to={item.key}>{item.label}</Link>
					</BreadcrumbLink>
				)}
			</BreadcrumbItem>
		);
	};

	const renderBreadcrumbs = () => {
		if (breadCrumbs.length <= maxItems) {
			return breadCrumbs.map((item, index) => (
				<React.Fragment key={item.key}>
					{renderBreadcrumbItem(item, index === breadCrumbs.length - 1)}
					{index < breadCrumbs.length - 1 && <BreadcrumbSeparator />}
				</React.Fragment>
			));
		}

		// Show first item, ellipsis, and last maxItems-1 items
		const firstItem = breadCrumbs[0];
		const lastItems = breadCrumbs.slice(-(maxItems - 1));
		const hiddenItems = breadCrumbs.slice(1, -(maxItems - 1));

		return (
			<>
				{renderBreadcrumbItem(firstItem, false)}
				<BreadcrumbSeparator />
				<BreadcrumbItem>
					<DropdownMenu>
						<DropdownMenuTrigger className="flex items-center gap-1">
							<BreadcrumbEllipsis />
						</DropdownMenuTrigger>
						<DropdownMenuContent align="start">
							{hiddenItems.map((item) => (
								<DropdownMenuItem key={item.key} asChild>
									<Link to={item.key}>{item.label}</Link>
								</DropdownMenuItem>
							))}
						</DropdownMenuContent>
					</DropdownMenu>
				</BreadcrumbItem>
				<BreadcrumbSeparator />
				{lastItems.map((item, index) => (
					<React.Fragment key={item.key}>
						{renderBreadcrumbItem(item, index === lastItems.length - 1)}
						{index < lastItems.length - 1 && <BreadcrumbSeparator />}
					</React.Fragment>
				))}
			</>
		);
	};

	return (
		<Breadcrumb>
			<BreadcrumbList>{renderBreadcrumbs()}</BreadcrumbList>
		</Breadcrumb>
	);
}
