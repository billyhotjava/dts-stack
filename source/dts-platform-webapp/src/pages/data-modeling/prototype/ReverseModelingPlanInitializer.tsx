import { useState } from "react";
import { selectedModelingDepartment, selectModelingDepartment } from "@/api/modelingAccessApi";
import { initializeModelSpecCreationContext } from "@/api/modelSpecApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";
import { useModelingAuthorization } from "./useModelingAccess";

export const EMPTY_PLAN_CONTEXT: ModelingImportContext = {
	domains: [],
	sources: [],
	businessProcesses: [],
	dataMarts: [],
	subjectDomains: [],
};

/**
 * Shown by reverse import when no warehouse plan is visible yet. It creates (or returns) the department public
 * layer through the same server path the workbench uses on its first save, instead of requiring that save first.
 */
export function ReverseModelingPlanInitializer({
	onInitialized,
	onOpenWorkbench,
}: {
	onInitialized: (planId: string) => void | Promise<void>;
	onOpenWorkbench: () => void;
}) {
	const authorization = useModelingAuthorization();
	const current = authorization.data;
	const [department, setDepartment] = useState(selectedModelingDepartment() || "");
	const [busy, setBusy] = useState(false);
	const [message, setMessage] = useState("");
	if (authorization.isPending) return <small>正在读取建模部门…</small>;
	if (authorization.isError || !current?.canModel)
		return <small role="alert">当前账号没有建模权限，无法创建部门公共层。请联系管理员分配建模角色后重新登录。</small>;
	const selected = current.canSelectDepartment
		? current.departments.some((item) => item.code === department)
			? department
			: ""
		: current.departmentCode;
	const departmentName = current.departments.find((item) => item.code === selected)?.name || selected;
	const initialize = async () => {
		if (!selected) return;
		setBusy(true);
		setMessage("");
		try {
			const context = await initializeModelSpecCreationContext(selected);
			if (!context?.planId) {
				setMessage("部门公共层创建未返回结果，请刷新后重试。");
				return;
			}
			if (!context.writable) {
				setMessage("部门公共层当前不可写（已归档或已锁定），请联系管理员恢复后再导入。");
				return;
			}
			if (current.canSelectDepartment) selectModelingDepartment(selected);
			await onInitialized(context.planId);
		} catch (error) {
			setMessage(normalizeModelingRequestFailure(error, "部门公共层创建失败，请稍后重试。").message);
		} finally {
			setBusy(false);
		}
	};
	return (
		<div className="dmx-reverse-plan-init" data-testid="reverse-plan-initializer">
			<small>
				{selected
					? `「${departmentName}」尚未建立部门公共层（数仓规划），逆向导入需要先有部门公共层。`
					: "请选择建模部门；逆向导入需要该部门已建立部门公共层（数仓规划）。"}
				可在此直接创建，与模型工作台首次保存草稿时自动创建的是同一个部门公共层；创建本身不会导入任何模型。
			</small>
			{current.canSelectDepartment ? (
				<select
					aria-label="逆向导入所属部门"
					disabled={busy}
					onChange={(event) => setDepartment(event.target.value)}
					value={selected}
				>
					<option value="">请选择部门</option>
					{current.departments.map((item) => (
						<option key={item.code} value={item.code}>
							{item.name}
						</option>
					))}
				</select>
			) : null}
			<div className="dmx-reverse-plan-init-actions">
				<Button disabled={!selected || busy} onClick={() => void initialize()} primary>
					{busy ? "正在创建…" : "创建部门公共层"}
				</Button>
				<Button onClick={onOpenWorkbench} type="link">
					前往模型工作台
				</Button>
			</div>
			{message ? <small role="alert">{message}</small> : null}
		</div>
	);
}
