/* Existing pure model-output, return-path and standards navigation rules. */
window.DTS_SHARED_RULES={model:(function(){const RETURN_TO_PREFIXES = [
    "/data-modeling",
    "/modeling",
    "/governance",
    "/studio",
    "/ops",
    "/workbench",
    "/foundation",
    "/catalog",
    "/services",
    "/bi"
];
const sanitizeModelingReturnTo = (input)=>{
    const candidate = input?.trim();
    if (!candidate || !candidate.startsWith("/") || candidate.startsWith("//") || candidate.includes("\\")) {
        return undefined;
    }
    try {
        const url = new URL(candidate, "http://dts.local");
        if (url.origin !== "http://dts.local") return undefined;
        if (!RETURN_TO_PREFIXES.some((prefix)=>url.pathname === prefix || url.pathname.startsWith(`${prefix}/`))) {
            return undefined;
        }
        return `${url.pathname}${url.search}${url.hash}`;
    } catch  {
        return undefined;
    }
};

const MODELING_RETURN_PREFIX = "/data-modeling/";
const resolveModelDataManagementFocus = (value)=>value === "quality" ? "quality" : undefined;
const resolveModelingReturnTo = (value)=>{
    const safe = sanitizeModelingReturnTo(value);
    return safe?.startsWith(MODELING_RETURN_PREFIX) ? safe : undefined;
};
const buildModelWorkbenchReturnUrl = (modelSpecId, environment, step = "verification")=>{
    const params = new URLSearchParams({
        modelSpecId,
        step,
        environment
    });
    return `/data-modeling/dimensions/workbench?${params.toString()}`;
};
const buildModelDataManagementUrl = ({ modelSpecId, environment, candidateId, focus, returnTo })=>{
    const params = new URLSearchParams({
        view: "table",
        modelSpecId,
        environment
    });
    if (candidateId) params.set("candidateId", candidateId);
    if (focus) params.set("focus", focus);
    const back = resolveModelingReturnTo(returnTo);
    if (back) params.set("returnTo", back);
    return `/catalog/search?${params.toString()}`;
};
function currentCatalogOutputs(delivery) {
    const catalog = delivery?.steps.find((item)=>item.key === "catalog");
    if (!catalog?.matchesCurrentTarget) return [];
    const outputs = catalog.outputs.filter((item)=>item.matchesCurrentTarget);
    return catalog.outputs.length > 0 ? outputs : catalog.resourceId ? [
        {
            resourceId: catalog.resourceId,
            state: catalog.state,
            reasonCode: catalog.reasonCode,
            message: catalog.message,
            matchesCurrentTarget: true,
            updatedAt: catalog.updatedAt
        }
    ] : [];
}
;return {currentCatalogOutputs,resolveModelDataManagementFocus,resolveModelingReturnTo,buildModelWorkbenchReturnUrl,buildModelDataManagementUrl};}()),standard:(function(){const CANONICAL_WAREHOUSE_PLAN_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const normalizeCanonicalWarehousePlanId = (value)=>{
    const planId = value?.trim() || "";
    return CANONICAL_WAREHOUSE_PLAN_ID.test(planId) ? planId : "";
};

const STANDARD_OWNER_ORIGIN = "http://dts.local";
const OWNER_CONTEXT_KEYS = [
    "modelSpecId",
    "revision",
    "planId"
];
const PLAN_BASELINE_TABS = new Set([
    "categories",
    "layers",
    "sources"
]);
const STANDARD_PACKAGE_SOURCES = {
    elements: {
        source: "elements",
        path: "/governance/standards/elements",
        label: "返回数据元"
    },
    glossary: {
        source: "glossary",
        path: "/governance/standards/glossary",
        label: "返回业务术语"
    },
    reference: {
        source: "reference",
        path: "/governance/standards/reference",
        label: "返回公共码表"
    },
    units: {
        source: "units",
        path: "/governance/standards/units",
        label: "返回计量单位"
    }
};
const normalized = (value)=>value?.trim() || "";
const singleValue = (params, key)=>params.getAll(key).length === 1 ? normalized(params.get(key)) : "";
const parseLocalReturnTo = (rawReturnTo)=>{
    if (!rawReturnTo || !rawReturnTo.startsWith("/") || rawReturnTo.startsWith("//") || rawReturnTo.includes("\\")) {
        return null;
    }
    try {
        const target = new URL(rawReturnTo, STANDARD_OWNER_ORIGIN);
        return target.origin === STANDARD_OWNER_ORIGIN && !target.hash ? target : null;
    } catch  {
        return null;
    }
};
const hasOnlyKeys = (params, allowed)=>[
        ...params.keys()
    ].every((key)=>allowed.has(key));
const exactParam = (params, key, expected)=>params.getAll(key).length === 1 && params.get(key) === expected;
const resolveStandardOwnerReturnTo = (searchParams)=>{
    if ([
        "returnTo",
        ...OWNER_CONTEXT_KEYS
    ].some((key)=>searchParams.getAll(key).length > 1)) return null;
    const target = parseLocalReturnTo(singleValue(searchParams, "returnTo"));
    if (!target) return null;
    const modelSpecId = singleValue(searchParams, "modelSpecId");
    const revision = singleValue(searchParams, "revision");
    const rawPlanId = singleValue(searchParams, "planId");
    const planId = rawPlanId ? normalizeCanonicalWarehousePlanId(rawPlanId) : "";
    if (rawPlanId && !planId) return null;
    if (modelSpecId) {
        if (!/^[1-9]\d*$/.test(revision)) return null;
        if (target.pathname !== "/data-modeling/dimensions/workbench") return null;
        if (!exactParam(target.searchParams, "modelSpecId", modelSpecId)) return null;
        if (!exactParam(target.searchParams, "tab", "standards")) return null;
        if (!hasOnlyKeys(target.searchParams, new Set([
            "modelSpecId",
            "tab",
            "planId"
        ]))) return null;
        if (planId && !exactParam(target.searchParams, "planId", planId)) return null;
        if (!planId && target.searchParams.has("planId")) return null;
        return {
            href: `${target.pathname}?${target.searchParams.toString()}`,
            label: "返回模型字段标准"
        };
    }
    if (revision) return null;
    if (!planId) return null;
    if (target.pathname !== "/data-modeling/planning/spaces") return null;
    if (!exactParam(target.searchParams, "view", "baseline")) return null;
    if (!exactParam(target.searchParams, "planId", planId)) return null;
    if (target.searchParams.getAll("tab").length !== 1) return null;
    if (!PLAN_BASELINE_TABS.has(target.searchParams.get("tab") || "")) return null;
    if (!hasOnlyKeys(target.searchParams, new Set([
        "view",
        "tab",
        "planId"
    ]))) return null;
    return {
        href: `${target.pathname}?${target.searchParams.toString()}`,
        label: "返回建设规划"
    };
};
const copyOwnerContext = (source, target)=>{
    const returnTarget = resolveStandardOwnerReturnTo(source);
    if (!returnTarget) return;
    for (const key of OWNER_CONTEXT_KEYS){
        const value = singleValue(source, key);
        if (value) target.set(key, value);
    }
    target.set("returnTo", returnTarget.href);
};
const getStandardPackageSourceMeta = (source)=>source && source in STANDARD_PACKAGE_SOURCES ? STANDARD_PACKAGE_SOURCES[source] : null;
const buildStandardPackageImportRoute = (searchParams, source = "elements")=>{
    const params = new URLSearchParams({
        from: source
    });
    if (source === "elements") copyOwnerContext(searchParams, params);
    return `/foundation/standard-package?${params.toString()}`;
};
const buildStandardPackageReturnRoute = (searchParams, options = {})=>{
    const source = getStandardPackageSourceMeta(singleValue(searchParams, "from"));
    if (!source) return null;
    const params = new URLSearchParams({
        from: "standard-package"
    });
    if (source.source === "elements") copyOwnerContext(searchParams, params);
    if (options.applied) params.set("applied", "1");
    return `${source.path}?${params.toString()}`;
};
const buildDataElementReturnRoute = (searchParams, options = {})=>{
    const params = new URLSearchParams(searchParams);
    params.set("from", "elements");
    return buildStandardPackageReturnRoute(params, options);
};
;return {normalizeCanonicalWarehousePlanId,resolveStandardOwnerReturnTo,getStandardPackageSourceMeta,buildStandardPackageImportRoute,buildStandardPackageReturnRoute,buildDataElementReturnRoute};}()),architecture:(function(){const DATA_ARCHITECTURE_VIEWS = [
    "business-domains",
    "processes",
    "layers",
    "marts",
    "subjects"
];
const VIEW_ROUTES = {
    "business-domains": {
        title: "业务分类与数据域",
        description: "维护平台全局业务分类和数据域，供建模、资产、指标与质量统一引用。"
    },
    processes: {
        title: "业务过程",
        description: "维护已归属数据域的业务活动与分析过程。"
    },
    layers: {
        title: "数仓分层",
        description: "查看平台统一的贴源层、公共层和应用层分层规范。"
    },
    marts: {
        title: "数据集市",
        description: "维护面向消费场景的数据集市及其业务分类归属。"
    },
    subjects: {
        title: "主题域",
        description: "维护数据集市下的主题域与用途说明。"
    }
};
const LEGACY_PLANNING_VIEW = {
    "business-categories": "business-domains",
    domains: "business-domains",
    spaces: "business-domains",
    system: "business-domains",
    processes: "processes",
    layers: "layers",
    marts: "marts",
    subjects: "subjects"
};
const withLocationState = (pathname, params, hash)=>{
    const search = params.toString();
    return `${pathname}${search ? `?${search}` : ""}${hash || ""}`;
};
function resolveDataArchitectureView(value) {
    return DATA_ARCHITECTURE_VIEWS.includes(value) ? value : "business-domains";
}
function dataArchitectureRoute(view) {
    return {
        workspace: "planning",
        view,
        ...VIEW_ROUTES[view]
    };
}
function dataArchitecturePath(view, activeId) {
    const params = new URLSearchParams({
        view
    });
    if (activeId?.trim()) params.set("active", activeId.trim());
    return `/data-architecture?${params.toString()}`;
}
function legacyPlanningArchitectureTarget(pathname, search = "", hash = "") {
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
function legacySubjectAreasTarget(search = "", hash = "") {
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
;return {resolveDataArchitectureView,legacyPlanningArchitectureTarget,legacySubjectAreasTarget,dataArchitecturePath};}())};
window.DTS_SHARED_RULES_META={"source_files_sha256":{"source/dts-platform-webapp/src/features/modeling/navigation/modelingReturnPath.ts":"5e7b3e627c26c71fedde4d8b1be2a6bb4ca6639c93864226d6d41876f7daf8b1","source/dts-platform-webapp/src/pages/data-modeling/prototype/modelDataManagementLink.ts":"105e7e26f037385bc88515987acee296989d067995784b8226390ee295af1d07","source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelCatalogDeliveryPanel.tsx":"577014b7cd42348786f9c19d60ee7f9996fe2b8602a9f30dd21447465b996394","source/dts-platform-webapp/src/features/modeling/navigation/warehousePlanViewModel.ts":"dc72d8b26e8574c5aaaa6df1d6a1df36b0d7175307392aa3226bf8cdd4442a75","source/dts-platform-webapp/src/pages/governance/standardOwnerNavigation.ts":"b621d3893dd5f27708890d29392024636bceb651fb106657dca5d0b164020835","source/dts-platform-webapp/src/pages/data-architecture/navigation.ts":"974d280366fad8663b2bd175d40b6fc4f91aa7f4bf7ac76386d570809eefba86"},"scope":"Existing pure helpers only; real output registration, asset updates, analysis preparation and imported standard contents NOT_RUN"};
