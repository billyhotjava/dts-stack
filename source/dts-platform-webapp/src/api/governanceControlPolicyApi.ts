import api from "@/api/apiClient";

export type GovernanceControlPolicy = { relaxed: boolean };

export const getGovernanceControlPolicy = async (): Promise<GovernanceControlPolicy> => {
	const policy = await api.get<GovernanceControlPolicy>({
		url: "/governance/control-policy",
		_skipErrorToast: true,
	} as any);
	if (typeof policy?.relaxed !== "boolean") {
		throw new Error("治理管控配置无效，请刷新后重试");
	}
	return policy;
};
