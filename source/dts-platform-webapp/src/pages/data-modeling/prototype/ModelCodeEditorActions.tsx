import { ModelWorkbenchPrimaryActions } from "./ModelWorkbenchHeader";
import type { AdvancedDbtWorkspaceProps } from "./AdvancedDbtWorkspace";
import { hasCurrentAuthoringValidation } from "./modelWorkflowAction";
import { Button } from "./PrototypePrimitives";
export function ModelCodeEditorActions(p: AdvancedDbtWorkspaceProps) {
	const allowed = p.context?.allowedActions || [],
		locked = Boolean(p.busy) || p.conflict || !p.canMaintain;
	const canCommit =
		!locked && !p.dirty && allowed.includes("COMMIT") && hasCurrentAuthoringValidation(p.context, p.validation);
	return (
		<ModelWorkbenchPrimaryActions><div className="dmx-editor-toolbar" aria-label="代码编辑操作" role="toolbar">
			{p.context?.publishedForkRequired ? (
				<Button
					disabled={locked || !allowed.includes("FORK_DRAFT")}
					onClick={() => p.onCreate(p.initialTargetPhysicalName || "")}
				>
					创建新草稿版本
				</Button>
			) : (
				<>
					<Button disabled={locked || !allowed.includes("SAVE")} onClick={p.onSave}>
						保存草稿
					</Button>
					<Button disabled={locked || !allowed.includes("VALIDATE")} onClick={p.onValidate}>
						校验
					</Button>
					<Button
						primary
						disabled={!canCommit}
						title={canCommit ? undefined : "请先保存并通过当前草稿的校验"}
						onClick={p.onSubmit || p.onCommit}
					>
						提交加工配置
					</Button>
				</>
			)}
		</div></ModelWorkbenchPrimaryActions>
	);
}
