import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { selectedModelingDepartment, selectModelingDepartment } from "@/api/modelingAccessApi";
import { listModelingImportContexts } from "@/api/services/modelingImportContextService";
import { useUserInfo } from "@/store/userStore";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";
import { useModelingAuthorization } from "./useModelingAccess";

const readOnlyMessage = "该部门的数仓规划为只读，无法导入模型。";

export function useReverseImportDepartment() {
	const user = useUserInfo();
	const authorization = useModelingAuthorization();
	const access = authorization.data;
	const [selected, setSelected] = useState(() => selectedModelingDepartment() || "");
	const department = access?.canSelectDepartment
		? access.departments.find((item) => item.code === selected)?.code
		: access?.departmentCode;
	const code = department || "";
	const name = access?.departments.find((item) => item.code === code)?.name || code;
	const client = useQueryClient();
	const key = ["reverse-import-department", user?.id, code, name];
	const query = useQuery({
		queryKey: key,
		queryFn: () => listModelingImportContexts(code, name),
		enabled: Boolean(access?.canModel && !authorization.isError && code),
		retry: false,
	});
	const plans = query.data?.plans ?? [];
	let message = "";
	if (authorization.isError) message = "建模部门权限读取失败，请刷新后重试。";
	else if (authorization.isPending) message = "正在读取建模部门…";
	else if (!access?.canModel) message = "当前账号没有建模权限。";
	else if (!code && !access.canSelectDepartment) message = "账号尚未关联部门，请联系管理员。";
	else if (access.canSelectDepartment && !access.departments.length) message = "当前账号没有可选的建模部门，请联系管理员。";
	else if (query.isError) message = normalizeModelingRequestFailure(query.error, "建模部门信息读取失败，请刷新后重试。").message;
	else if (query.data && !query.data.writable) message = readOnlyMessage;
	else if (code && query.isFetching) message = "正在读取建模部门…";

	return {
		access, code, name, plans, message,
		ready: Boolean(access?.canModel && code && !authorization.isError && query.isSuccess && query.data.writable && !query.isFetching),
		loading: authorization.isPending || query.isFetching,
		select(value: string) {
			setSelected(value);
			selectModelingDepartment(value);
		},
		async preparePlan() {
			if (plans.length) return plans[0].id;
			const initialized = await listModelingImportContexts(code, name, true);
			client.setQueryData(key, initialized);
			if (!initialized.writable) throw new Error(readOnlyMessage);
			return initialized.plans[0].id;
		},
	};
}
