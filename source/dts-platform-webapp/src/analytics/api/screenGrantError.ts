import type { HttpError } from "./analyticsApi";
import { resolveAnalyticsErrorCodeMessage } from "./errorCodeMessages";

const managerGrantMessage = "只有这张大屏的创建者或超级管理员可以授予「管理者」权限。请联系其中一位完成授权。";
const invalidPermissionMessage = "请选择「查看者」或「管理者」权限。";

const grantMessages = new Map<string, string>([
	["granteeType, granteeId, and permission are required", "请选择要授权的用户或角色，并选择权限。"],
	["granteeType must be USER or ROLE", "授权对象只能是用户或角色，请重新选择。"],
	["permission must be VIEWER or MANAGER", invalidPermissionMessage],
	["permission must be VIEWER or MANAGER (READ/EDIT accepted for backward compatibility)", invalidPermissionMessage],
	["cannot modify your own screen permission", "无法修改自己的大屏权限，请选择其他授权对象。"],
	["levelOverride is only allowed on VIEWER grants", "只有「查看者」权限支持越级访问。"],
	["levelOverride requires screen owner or institute admin", "当前账号无权授予越级访问权限，请联系大屏拥有者或所级管理员。"],
	["only screen owner or superuser may grant MANAGER permission", managerGrantMessage],
	["department leader/data-owner may only grant their own department data scope", "你只能授权查看本部门数据，请在「此屏可看数据」中选择本部门。"],
	["non-owner department leader/data-owner must include their own department scope when sharing", "授权时须包含本部门，请在「此屏可看数据」中选择本部门。"],
	["cross-department data grant requires institute or department leader/data-owner role", "当前账号只能授予大屏访问权限。若需授权查看部门数据，请联系相应部门的领导、数据负责人或所级管理员。"],
	["request body is required", "缺少批量授权信息，请重新选择大屏和授权对象。"],
	["batch grants only support VIEWER permission", "批量授权仅支持「查看者」权限。要授予「管理者」权限，请打开相应大屏的权限设置。"],
	["screenIds must contain 1..100 screen IDs", "每次批量授权请选择 1 至 100 块大屏。"],
	["targets must contain 1..200 grantees", "每次批量授权请选择 1 至 200 个用户或角色。"],
]);

export function getScreenGrantErrorMessage(error: HttpError): string {
	if (error.status === 403 && error.code === "SCREEN_MANAGER_GRANT_FORBIDDEN") return managerGrantMessage;
	const securityMessage = resolveAnalyticsErrorCodeMessage(error.code);
	if (securityMessage) return securityMessage;
	if (error.status === 401) return "请重新登录后再授权。";
	if (error.status >= 500) return "授权服务暂时无法完成请求，请刷新权限列表确认结果后再试。";

	let detail = error.bodyText.trim();
	if (detail.startsWith("{")) {
		try {
			const payload = JSON.parse(detail);
			detail = typeof payload.error === "string" ? payload.error : "";
		} catch {
			// 响应内容不完整时按状态码提示。
		}
	}
	const message = grantMessages.get(detail);
	if (message) return message;
	if (detail.startsWith("invalid department code: ")) return "所选部门的编码无效，请重新选择部门。";
	const missingScreen = /^screen not found: (\d+)$/.exec(detail);
	if (missingScreen) return `找不到编号为 ${missingScreen[1]} 的大屏，请刷新大屏列表后重新选择。`;
	const forbiddenScreen = /^no permission to manage grants on screen (\d+)$/.exec(detail);
	if (forbiddenScreen) return `你无权管理编号为 ${forbiddenScreen[1]} 的大屏权限，请从本次批量授权中移除该大屏，或联系其创建者。`;
	if (error.status === 403) return "当前账号无权执行这项授权操作，请联系大屏创建者或管理员。";
	if (error.status === 404) return "找不到这张大屏，请刷新大屏列表后重新选择。";
	if (error.status === 400) return "授权信息无效，请核对授权对象、权限和部门后再提交。";
	return "授权请求失败，请刷新权限列表确认结果后再试。";
}
