import { ModelUnsavedChangesDialog } from "./ModelUnsavedChangesDialog";
import { Alert, Button as AntButton, Select, Space } from "antd";
import { useRef, useState } from "react";
import { selectedModelingDepartment, selectModelingDepartment } from "@/api/modelingAccessApi";
import type { DataModelingRoute } from "../types";
import { ModelWorkbenchTabs, type WorkbenchGroupGuard } from "./ModelWorkbenchTabs";
import { useUserInfo } from "@/store/userStore";
import { useModelingAuthorization } from "./useModelingAccess";
import { RequestState } from "./PrototypePrimitives";
export { resolveRequestedModelSelection, shouldBlockWorkbenchNavigation } from "./modelingWorkbenchNavigation";

export function ModelingWorkbenchPage({ route }: { route: DataModelingRoute }) {
	const authorization = useModelingAuthorization();
    const userInfo=useUserInfo();
    const groupGuard=useRef<WorkbenchGroupGuard|null>(null);
    const [pendingDepartment,setPendingDepartment]=useState<string|null>(null);
    const changeDepartment=(value:string)=>{selectModelingDepartment(value);setDepartment(value);setPendingDepartment(null);};
	const [department, setDepartment] = useState(selectedModelingDepartment() || "");
	const current = authorization.data;
	const validSelection = current?.departments.some((item) => item.code === department);
	const selected = current?.canSelectDepartment ? (validSelection ? department : "") : current?.departmentCode || "";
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
	return (
		<>
			<Space wrap style={{ marginBottom: 12 }}>
				<span>部门公共层：</span>
				{current.canSelectDepartment ? (
					<Select
						aria-label="建模所属部门"
						placeholder="请选择部门"
						value={selected || undefined}
						style={{ width: 240 }}
						options={current.departments.map((item) => ({ value: item.code, label: item.name }))}
						onChange={(value) => {
                            if(groupGuard.current?.busy)return;
                            if(groupGuard.current?.dirty){setPendingDepartment(value);return;}
                            changeDepartment(value);
						}}
					/>
				) : (
					<strong>
						{current.departments.find((item) => item.code === selected)?.name || selected || "尚未分配部门"}
					</strong>
				)}
				<AntButton disabled title="跨部门引用与共享审批尚未开放">
					申请跨部门引用
				</AntButton>
			</Space>
			{selected ? (
				<ModelWorkbenchTabs key={String(userInfo.id || "")+":"+selected} route={route} scopeKey={String(userInfo.id || "")+":"+selected} onGuardChange={guard=>{groupGuard.current=guard;}} />
			) : (
				<Alert type="info" showIcon message="请选择所属部门后继续；部门公共层将在首次保存时创建。" />
			)}            {pendingDepartment?<ModelUnsavedChangesDialog onStay={()=>setPendingDepartment(null)}
                onSave={()=>groupGuard.current?.save() || Promise.resolve(false)} onSaved={()=>changeDepartment(pendingDepartment)}
                onDiscard={()=>{groupGuard.current?.discard();changeDepartment(pendingDepartment);}}/>:null}
        </>
    );
}
