import { Alert, Select, Space } from "antd";
import { useLayoutEffect, useRef, useState } from "react";
import { selectedModelingDepartment, selectModelingDepartment } from "@/api/modelingAccessApi";
import { useUserInfo } from "@/store/userStore";
import type { DataModelingRoute } from "../types";
import { ModelUnsavedChangesDialog } from "./ModelUnsavedChangesDialog";
import { ModelWorkbenchTabs, type WorkbenchGroupGuard } from "./ModelWorkbenchTabs";
import { RequestState } from "./PrototypePrimitives";
import { useModelingAuthorization } from "./useModelingAccess";

export { resolveRequestedModelSelection, shouldBlockWorkbenchNavigation } from "./modelingWorkbenchNavigation";

export function ModelingWorkbenchPage({ route }: { route: DataModelingRoute }) {
	const authorization = useModelingAuthorization();
	const userInfo = useUserInfo();
	const groupGuard = useRef<WorkbenchGroupGuard | null>(null);
	const [pendingDepartment, setPendingDepartment] = useState<string | null>(null);
	const [department, setDepartment] = useState(() => selectedModelingDepartment() || "");
	const current = authorization.data;
	const selected = current?.canSelectDepartment
		? current.departments.find((item) => item.code === department)?.code || ""
		: current?.departmentCode || "";

	useLayoutEffect(() => {
		if (current?.canModel && !authorization.isError) selectModelingDepartment(selected);
	}, [current, authorization.isError, selected]);

	function changeDepartment(value: string) {
		selectModelingDepartment(value);
		setDepartment(value);
		setPendingDepartment(null);
	}

	if (authorization.isPending)
		return <RequestState kind="loading" title="正在核验建模权限" description="正在读取当前用户和部门信息。" />;
	if (authorization.isError || !current?.canModel)
		return (
			<RequestState
				kind="permission"
				title="无法进入数据建模"
				description="请确认账号有效并具有建模角色；若刚完成权限调整，请重新登录。"
			/>
		);

	const scopeKey = String(userInfo.id || "") + ":" + selected;
	const departmentField = current.canSelectDepartment && current.departments.length ? (
		<Space wrap style={{ marginBottom: 12 }}>
			<label htmlFor="model-creation-department">模型所属部门</label>
			<Select
				id="model-creation-department"
				placeholder="请选择新模型的所属部门"
				value={selected || undefined}
				style={{ width: 240, maxWidth: "100%" }}
				options={current.departments.map((item) => ({ value: item.code, label: item.name }))}
				onChange={(value) => {
					if (groupGuard.current?.busy) return;
					if (groupGuard.current?.dirty) setPendingDepartment(value);
					else changeDepartment(value);
				}}
			/>
		</Space>
	) : selected ? (
		<p>模型所属部门 · {current.departments.find((item) => item.code === selected)?.name || selected}</p>
	) : (
		<Alert type="info" showIcon message="当前账号没有可用于新建模型的部门，请联系管理员。" />
	);

	return (
		<>
			<ModelWorkbenchTabs
				key={scopeKey}
				scopeKey={scopeKey}
				route={route}
				hasCreationDepartment={Boolean(selected)}
				departmentField={departmentField}
				onGuardChange={(guard) => { groupGuard.current = guard; }}
			/>
			{pendingDepartment && <ModelUnsavedChangesDialog
				onStay={() => setPendingDepartment(null)}
				onSave={() => groupGuard.current?.save() || Promise.resolve(false)}
				onSaved={() => changeDepartment(pendingDepartment)}
				onDiscard={() => { groupGuard.current?.discard(); changeDepartment(pendingDepartment); }}
			/>}
		</>
	);
}
