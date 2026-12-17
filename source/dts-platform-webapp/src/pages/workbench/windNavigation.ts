import type { MenuTree } from "#/entity";
import { isMenuDeleted, isMenuDisabled, isMenuHidden, parseMenuMetadata, resolveMenuPath } from "@/utils/menuTree";

export type WindCenter = { key: string; title: string; views: Record<string, string> };
type WindGroup = { key: string; title?: string; sections: string[] };
export type WindLayout = (WindCenter | WindGroup)[];

export function windLayout(menus: MenuTree[]): WindLayout {
	for (const root of menus) {
		const meta = parseMenuMetadata(root.metadata);
		if (isMenuHidden(root, meta) || isMenuDisabled(root, meta) || isMenuDeleted(root)) continue;
		for (const page of root.children ?? []) {
			const entry = parseMenuMetadata(page.metadata);
			if (
				resolveMenuPath(page, entry) !== "/workbench" ||
				isMenuDeleted(page) ||
				isMenuHidden(page, entry) ||
				isMenuDisabled(page, entry)
			)
				continue;
			if (Array.isArray(entry?.windLayout)) return entry.windLayout;
		}
	}
	return [];
}

export const windPath = (center: string, view?: string) => {
	const params = new URLSearchParams({ center });
	if (view) params.set("view", view);
	return `/workbench?${params.toString()}`;
};
export function workbenchPath(search: string) {
	const params = new URLSearchParams(search);
	const center = params.get("center");
	return center ? windPath(center, params.get("view") || undefined) : "/workbench";
}
