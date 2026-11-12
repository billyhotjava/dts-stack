/* Extracted existing pure navigation, output matching and delivery status rules. */
window.DTS_DELIVERY_RULES=(function(){const RETURN_TO_PREFIXES = [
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
function resolveModelDeliveryCell(model, status, key) {
    if (!status || !status.candidate || status.modelRevision !== model.revision || !status.candidate.matchesCurrentModel) {
        return {
            label: "暂无当前记录",
            tone: "default",
            assetId: null
        };
    }
    const step = status.steps.find((item)=>item.key === key);
    if (!step || !step.matchesCurrentTarget) return {
        label: "暂无当前记录",
        tone: "default",
        assetId: null
    };
    const assetId = key === "catalog" ? step.resourceId : null;
    const labels = {
        materialization: {
            NOT_STARTED: "尚未构建",
            WAITING_INPUT: "等待构建",
            RUNNING: "构建中",
            SUCCEEDED: "已构建",
            FAILED: "构建失败",
            UNKNOWN: "暂无当前记录"
        },
        catalog: {
            NOT_STARTED: "尚未登记",
            WAITING_INPUT: "等待登记",
            RUNNING: "登记中",
            SUCCEEDED: "资产已登记",
            FAILED: "目录登记失败",
            UNKNOWN: "暂无当前记录"
        },
        analysis: {
            NOT_STARTED: "尚未开始",
            WAITING_INPUT: "等待分析准备",
            RUNNING: "分析准备中",
            SUCCEEDED: "分析准备完成",
            FAILED: "分析准备失败",
            UNKNOWN: "暂无当前记录"
        }
    };
    const tones = {
        SUCCEEDED: "success",
        FAILED: "danger",
        RUNNING: "info",
        WAITING_INPUT: "warning",
        NOT_STARTED: "default",
        UNKNOWN: "default"
    };
    return {
        label: labels[key][step.state] || "暂无当前记录",
        tone: tones[step.state] || "default",
        assetId
    };
}
;return {currentCatalogOutputs,resolveModelDeliveryCell,resolveModelDataManagementFocus,resolveModelingReturnTo,buildModelWorkbenchReturnUrl,buildModelDataManagementUrl};}());
window.DTS_DELIVERY_RULES_META={"source_files_sha256":{"source/dts-platform-webapp/src/features/modeling/navigation/modelingReturnPath.ts":"5e7b3e627c26c71fedde4d8b1be2a6bb4ca6639c93864226d6d41876f7daf8b1","source/dts-platform-webapp/src/pages/data-modeling/prototype/modelDataManagementLink.ts":"105e7e26f037385bc88515987acee296989d067995784b8226390ee295af1d07","source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelCatalogDeliveryPanel.tsx":"577014b7cd42348786f9c19d60ee7f9996fe2b8602a9f30dd21447465b996394","source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelDeliveryStatusCell.tsx":"e999fad210e157bc085b22cc4ec96449691e78b6b1ca07de11f3528007975b83"}};
