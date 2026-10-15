/**
 * S10DC-169: 资产合同 / 字段契约接口失败时给出明确原因，避免详情页一直停留在“读取中”。
 *
 * 后端口径：
 * - 404 "资产不存在"：资产 ID 不存在；
 * - 403 "ASSET_CONTRACT_PENDING_CLASSIFICATION: ..."：治理视图可见但尚未定级，合同暂不开放；
 * - 404 "资产不存在或无权访问"：当前账号不可见（不确认资产是否存在）；
 * - 其他：服务异常或网络失败。
 */
export type AssetContractErrorKind = "NOT_FOUND" | "PENDING_CLASSIFICATION" | "FORBIDDEN" | "FAILED";

export type AssetContractError = {
	kind: AssetContractErrorKind;
	message: string;
};

export const ASSET_CONTRACT_PENDING_CLASSIFICATION = "ASSET_CONTRACT_PENDING_CLASSIFICATION";

const errorDetail = (error: unknown): { status?: number; detail: string } => {
	const response = (error as { response?: { status?: number; data?: unknown } } | null)?.response;
	const data = response?.data as Record<string, unknown> | string | undefined;
	const detail =
		typeof data === "string"
			? data
			: [data?.detail, data?.message, data?.title].find((value) => typeof value === "string" && value.trim()) || "";
	return { status: response?.status, detail: String(detail) };
};

export const describeAssetContractError = (error: unknown): AssetContractError => {
	const { status, detail } = errorDetail(error);
	if (detail.includes(ASSET_CONTRACT_PENDING_CLASSIFICATION)) {
		return {
			kind: "PENDING_CLASSIFICATION",
			message: "资产尚未完成定级：请先在“密级与生命周期”中确认密级并设置归属部门，完成后即可查看资产合同和字段契约。",
		};
	}
	if (status === 403) {
		return { kind: "FORBIDDEN", message: "当前账号无权查看该资产的合同和字段契约，请通过“权限申请”申请访问。" };
	}
	if (status === 404) {
		if (detail.includes("无权访问")) {
			return {
				kind: "FORBIDDEN",
				message: "资产合同不可读取：资产不存在，或当前账号的密级/部门范围不满足访问条件。",
			};
		}
		return { kind: "NOT_FOUND", message: "资产不存在或已被删除，请返回数据资产目录重新选择。" };
	}
	return { kind: "FAILED", message: "资产合同读取失败，请稍后重试；如持续失败请联系平台管理员。" };
};
