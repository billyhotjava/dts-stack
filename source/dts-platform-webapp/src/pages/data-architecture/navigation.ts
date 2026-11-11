import type { DataModelingRoute } from "@/pages/data-modeling/types";

export const DATA_ARCHITECTURE_VIEWS = ["business-domains", "processes", "layers", "marts", "subjects"] as const;

export type DataArchitectureView = (typeof DATA_ARCHITECTURE_VIEWS)[number];

const VIEW_ROUTES: Record<DataArchitectureView, Pick<DataModelingRoute, "title" | "description">> = {
	"business-domains": {
		title: "业务分类与数据域",
		description: "",
	},
	processes: {
		title: "业务过程",
		description: "",
	},
	layers: {
		title: "数仓分层",
		description: "",
	},
	marts: {
		title: "数据集市",
		description: "",
	},
	subjects: {
		title: "主题域",
		description: "",
	},
};

const LEGACY_PLANNING_VIEW: Record<string, DataArchitectureView> = {
	"business-categories": "business-domains",
	domains: "business-domains",
	spaces: "business-domains",
	system: "business-domains",
	processes: "processes",
	layers: "layers",
	marts: "marts",
	subjects: "subjects",
};

const withLocationState = (pathname: string, params: URLSearchParams, hash: string) => {
	const search = params.toString();
	return `${pathname}${search ? `?${search}` : ""}${hash || ""}`;
};

export function resolveDataArchitectureView(value: string | null | undefined): DataArchitectureView {
	return DATA_ARCHITECTURE_VIEWS.includes(value as DataArchitectureView)
		? (value as DataArchitectureView)
		: "business-domains";
}

export function dataArchitectureRoute(view: DataArchitectureView): DataModelingRoute {
	return {
		workspace: "planning",
		view,
		...VIEW_ROUTES[view],
	};
}

export function dataArchitecturePath(view: DataArchitectureView, activeId?: string | null) {
	const params = new URLSearchParams({ view });
	if (activeId?.trim()) params.set("active", activeId.trim());
	return `/data-architecture?${params.toString()}`;
}

export function legacyPlanningArchitectureTarget(pathname: string, search = "", hash = ""): string | null {
	const prefix = "/data-modeling/planning/";
	if (!pathname.startsWith(prefix)) return null;
	const leaf = pathname.slice(prefix.length).split("/")[0] || "";
	const view = LEGACY_PLANNING_VIEW[leaf];
	if (!view) return null;
	const params = new URLSearchParams(search);
	params.set("view", view);
	if (leaf === "processes" && params.get("domain") && !params.get("active")) {
		params.set("active", params.get("domain") || "");
	}
	return withLocationState("/data-architecture", params, hash);
}

export function legacySubjectAreasTarget(search = "", hash = "") {
	const params = new URLSearchParams(search);
	const tab = params.get("tab") || "scope";
	const active = params.get("active") || params.get("domainId") || "";
	if (tab === "data-marts") {
		params.set("view", "marts");
		if (active) params.set("businessCategoryId", active);
		return withLocationState("/data-architecture", params, hash);
	}
	if (tab === "details") {
		params.set("view", "subjects");
		if (active) {
			params.set("businessCategoryId", active);
			params.set("filter", active);
		}
		return withLocationState("/data-architecture", params, hash);
	}
	if (tab === "governance") {
		if (active) params.set("domain", active);
		return withLocationState("/catalog/assets", params, hash);
	}
	params.set("view", "business-domains");
	return withLocationState("/data-architecture", params, hash);
}
